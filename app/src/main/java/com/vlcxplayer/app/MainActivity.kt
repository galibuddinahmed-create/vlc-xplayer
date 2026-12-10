package com.vlcxplayer.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.core.content.ContextCompat
import com.vlcxplayer.app.ui.library.LibraryScreen
import com.vlcxplayer.app.ui.library.LibraryViewModel
import com.vlcxplayer.app.ui.theme.VlcXPlayerTheme

class MainActivity : ComponentActivity() {

    private val viewModel: LibraryViewModel by viewModels()
    private val hasStoragePermission = mutableStateOf(false)

    private val storagePermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasStoragePermission.value = granted
        if (granted) {
            viewModel.startAutoRefreshObserver()
            viewModel.refreshLibrary(silent = true)
        }
    }

    private val openDocumentLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            runCatching {
                contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
            val title = queryDisplayName(uri) ?: "Video"
            launchPlayer(uri, title, listOf(uri.toString()), listOf(title), 0)
        }
    }

    private val openSubtitleFolderLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { treeUri: Uri? ->
        if (treeUri != null) {
            runCatching {
                contentResolver.takePersistableUriPermission(
                    treeUri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
            viewModel.setLocalSubtitleFolderUri(treeUri.toString())
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.BLACK),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.BLACK)
        )
        checkAndRefreshPermission()

        setContent {
            val state by viewModel.uiState.collectAsState()
            VlcXPlayerTheme(oledDarkMode = state.settings.oledDarkMode) {
                LibraryScreen(
                    state = state,
                    hasStoragePermission = hasStoragePermission.value,
                    onRequestPermission = { requestVideoPermission() },
                    onPickSingleVideo = { openDocumentLauncher.launch(arrayOf("video/*")) },
                    onPickSubtitleFolder = { openSubtitleFolderLauncher.launch(null) },
                    onRefresh = { viewModel.refreshLibrary(silent = false) },
                    onSelectTab = viewModel::selectTab,
                    onOpenFolder = viewModel::openFolder,
                    onCloseFolder = viewModel::closeFolder,
                    onToggleSearch = viewModel::setSearchActive,
                    onSearchQueryChange = viewModel::setSearchQuery,
                    onToggleGridView = viewModel::toggleGridView,
                    onSelectSortOrder = viewModel::setSortOrder,
                    onPlayVideo = { video, playlist ->
                        val uris = playlist.map { it.uri.toString() }
                        val titles = playlist.map { it.displayName }
                        val index = playlist.indexOfFirst { it.id == video.id }.coerceAtLeast(0)
                        launchPlayer(video.uri, video.displayName, uris, titles, index)
                    },
                    onResumeWatched = { item ->
                        val uri = Uri.parse(item.uriString)
                        launchPlayer(uri, item.title, listOf(item.uriString), listOf(item.title), 0)
                    },
                    onRemoveHistoryItem = viewModel::removeHistoryItem,
                    onPlayStream = { url, title ->
                        viewModel.saveStream(url, title)
                        val cleanTitle = title.ifBlank { url.substringAfterLast('/').ifBlank { "Network Stream" } }
                        launchPlayer(Uri.parse(url), cleanTitle, listOf(url), listOf(cleanTitle), 0)
                    },
                    onDeleteStream = viewModel::deleteStream,
                    onSaveSettings = viewModel::updateSettings
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        checkAndRefreshPermission()
    }

    private fun requiredVideoPermission(): String {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.READ_MEDIA_VIDEO
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }
    }

    private fun checkAndRefreshPermission() {
        val granted = ContextCompat.checkSelfPermission(
            this,
            requiredVideoPermission()
        ) == PackageManager.PERMISSION_GRANTED
        hasStoragePermission.value = granted
        if (granted) {
            viewModel.startAutoRefreshObserver()
            viewModel.refreshLibrary(silent = true)
        }
    }

    private fun requestVideoPermission() {
        storagePermissionLauncher.launch(requiredVideoPermission())
    }

    private fun launchPlayer(
        uri: Uri,
        title: String,
        playlistUris: List<String>,
        playlistTitles: List<String>,
        startIndex: Int
    ) {
        val intent = Intent(this, PlayerActivity::class.java).apply {
            data = uri
            putExtra(PlayerActivity.EXTRA_TITLE, title)
            putStringArrayListExtra(PlayerActivity.EXTRA_PLAYLIST_URIS, ArrayList(playlistUris))
            putStringArrayListExtra(PlayerActivity.EXTRA_PLAYLIST_TITLES, ArrayList(playlistTitles))
            putExtra(PlayerActivity.EXTRA_START_INDEX, startIndex)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(intent)
    }

    private fun queryDisplayName(uri: Uri): String? {
        return runCatching {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull()
    }
}
