package com.vlcxplayer.app

import android.Manifest
import android.app.Activity
import android.app.RecoverableSecurityException
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.vlcxplayer.app.data.local.LibraryTab
import com.vlcxplayer.app.ui.library.LibraryOneShotEvent
import com.vlcxplayer.app.ui.library.LibraryScreen
import com.vlcxplayer.app.ui.library.LibraryViewModel
import com.vlcxplayer.app.ui.theme.VlcXPlayerTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {

    private val viewModel: LibraryViewModel by viewModels()
    private val hasStoragePermission = mutableStateOf(false)

    private var pendingDeleteUris: List<Uri> = emptyList()
    private var pendingDeleteWasAfterVault: Boolean = false
    private var openingVaultPlayer: Boolean = false

    internal fun pickingVaultFolder() {
        openingVaultPlayer = true
    }

    private val storagePermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { checkAndRefreshPermission() }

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
            launchPlayer(uri, title, listOf(uri.toString()), listOf(title), 0, isVaultVideo = false)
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

    private val importToVaultLauncher = registerForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris: List<Uri> ->
        if (uris.isNotEmpty()) {
            viewModel.handleSharedMediaToVault(uris)
        }
    }

    private val deleteIntentSenderLauncher = registerForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        val uris = pendingDeleteUris
        val afterVault = pendingDeleteWasAfterVault
        pendingDeleteUris = emptyList()
        pendingDeleteWasAfterVault = false

        if (result.resultCode == Activity.RESULT_OK) {
            viewModel.onOsDeleteCompleted(uris, afterVault)
        } else if (afterVault) {
            viewModel.showBanner("Encrypted copy saved in Vault (original kept)")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.BLACK),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.BLACK)
        )
        checkAndRefreshPermission()
        if (savedInstanceState == null) handleIncomingShareIntent(intent)

        lifecycleScope.launch {
            viewModel.events.collect { event ->
                when (event) {
                    is LibraryOneShotEvent.RequestOsDelete -> executeOsDelete(event.uris, event.reasonAfterVault)
                    is LibraryOneShotEvent.ShareVideos -> shareVideoUris(event.uris)
                    is LibraryOneShotEvent.PlayVaultVideo -> {
                        openingVaultPlayer = true
                        launchPlayer(
                            uri = Uri.parse(event.streamUrl),
                            title = event.title,
                            playlistUris = listOf(event.streamUrl),
                            playlistTitles = listOf(event.title),
                            startIndex = 0,
                            isVaultVideo = true
                        )
                    }
                }
            }
        }

        setContent {
            val state by viewModel.uiState.collectAsState()

            // Protect Vault screen against screenshots & Recent Apps thumbnails
            val shouldBeSecure = state.activeTab == LibraryTab.VAULT && state.isVaultUnlocked
            LaunchedEffect(shouldBeSecure) {
                if (shouldBeSecure) {
                    window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                } else {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                }
            }

            VlcXPlayerTheme(oledDarkMode = state.settings.oledDarkMode, paletteId = state.settings.paletteId) {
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
                        launchPlayer(video.uri, video.displayName, uris, titles, index, isVaultVideo = false)
                    },
                    onResumeWatched = { item ->
                        val uri = Uri.parse(item.uriString)
                        launchPlayer(uri, item.title, listOf(item.uriString), listOf(item.title), 0, isVaultVideo = false)
                    },
                    onRemoveHistoryItem = viewModel::removeHistoryItem,
                    onToggleVideoSelect = viewModel::toggleVideoSelection,
                    onSelectAllVideos = viewModel::selectAllVisibleVideos,
                    onClearSelection = viewModel::clearSelection,
                    onShareSingle = { v -> viewModel.shareVideos(listOf(v)) },
                    onShareSelected = viewModel::shareSelectedVideos,
                    onDeleteSingle = { v -> viewModel.requestDeleteVideos(listOf(v)) },
                    onDeleteSelected = viewModel::requestDeleteSelectedVideos,
                    onEncryptSingle = { v -> viewModel.requestEncryptVideos(listOf(v)) },
                    onEncryptSelected = viewModel::requestEncryptSelectedVideos,
                    onSetupVaultPin = viewModel::setupVaultPin,
                    onDismissPinSetupModal = viewModel::dismissPinSetupModal,
                    onUnlockVault = viewModel::unlockVault,
                    onLockVault = viewModel::lockVault,
                    onChangeVaultPin = viewModel::changeVaultPin,
                    onToggleVaultSelect = viewModel::toggleVaultSelection,
                    onSelectAllVault = viewModel::selectAllVaultVideos,
                    onPlayVaultVideo = viewModel::playVaultVideo,
                    onRestoreVaultSingle = { item -> viewModel.restoreVaultVideos(listOf(item)) },
                    onRestoreVaultSelected = viewModel::restoreSelectedVaultVideos,
                    onDeleteVaultSingle = { item -> viewModel.deleteVaultVideos(listOf(item)) },
                    onDeleteVaultSelected = viewModel::deleteSelectedVaultVideos,
                    onLoadVaultThumb = { item -> viewModel.loadVaultThumb(item) },
                    onLoadVaultFullPhoto = { item -> viewModel.loadVaultFullPhoto(item) },
                    onImportToVault = {
                        openingVaultPlayer = true
                        importToVaultLauncher.launch(arrayOf("image/*", "video/*"))
                    },
                    onPlayStream = { url, title ->
                        viewModel.saveStream(url, title)
                        val cleanTitle = title.ifBlank { url.substringAfterLast('/').ifBlank { "Network Stream" } }
                        launchPlayer(Uri.parse(url), cleanTitle, listOf(url), listOf(cleanTitle), 0, isVaultVideo = false)
                    },
                    onDeleteStream = viewModel::deleteStream,
                    onSaveSettings = viewModel::updateSettings
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingShareIntent(intent)
    }

    private fun handleIncomingShareIntent(intent: Intent?) {
        if (intent == null) return
        val action = intent.action
        val mime = intent.type
        when (action) {
            Intent.ACTION_SEND -> {
                val uri: Uri? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(Intent.EXTRA_STREAM)
                }
                if (uri != null) {
                    viewModel.handleSharedMediaToVault(listOf(uri), mime)
                    intent.action = null
                }
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                val uris: List<Uri> = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java) ?: emptyList()
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM) ?: emptyList()
                }
                if (uris.isNotEmpty()) {
                    viewModel.handleSharedMediaToVault(uris, mime)
                    intent.action = null
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        openingVaultPlayer = false
        checkAndRefreshPermission()
    }

    override fun onStop() {
        super.onStop()
        // Auto-lock Private Vault when app moves to background (unless launching Vault Player!)
        if (!isChangingConfigurations && !openingVaultPlayer) {
            viewModel.lockVault()
        }
    }

    private fun executeOsDelete(uris: List<Uri>, reasonAfterVault: Boolean) {
        if (uris.isEmpty()) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching {
                pendingDeleteUris = uris
                pendingDeleteWasAfterVault = reasonAfterVault
                openingVaultPlayer = true
                val pi = MediaStore.createDeleteRequest(contentResolver, uris)
                deleteIntentSenderLauncher.launch(IntentSenderRequest.Builder(pi.intentSender).build())
            }.onFailure {
                pendingDeleteUris = emptyList()
                pendingDeleteWasAfterVault = false
                viewModel.showBanner("Unable to request file deletion")
            }
        } else {
            lifecycleScope.launch(Dispatchers.IO) {
                val deleted = mutableListOf<Uri>()
                for (uri in uris) {
                    try {
                        if (contentResolver.delete(uri, null, null) > 0) {
                            deleted.add(uri)
                        }
                    } catch (sec: SecurityException) {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && sec is RecoverableSecurityException) {
                            withContext(Dispatchers.Main) {
                                pendingDeleteUris = listOf(uri)
                                pendingDeleteWasAfterVault = reasonAfterVault
                                val sender = sec.userAction.actionIntent.intentSender
                                deleteIntentSenderLauncher.launch(IntentSenderRequest.Builder(sender).build())
                            }
                            return@launch
                        }
                    }
                }
                withContext(Dispatchers.Main) {
                    viewModel.onOsDeleteCompleted(deleted, reasonAfterVault)
                }
            }
        }
    }

    private fun shareVideoUris(uris: List<Uri>) {
        if (uris.isEmpty()) return
        val intent = if (uris.size == 1) {
            Intent(Intent.ACTION_SEND).apply {
                type = "video/*"
                putExtra(Intent.EXTRA_STREAM, uris.first())
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        } else {
            Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                type = "video/*"
                putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }
        runCatching {
            startActivity(Intent.createChooser(intent, if (uris.size == 1) "Share Video" else "Share ${uris.size} Videos"))
        }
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
            || (Build.VERSION.SDK_INT >= 34 && ContextCompat.checkSelfPermission(
                this, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED
            ) == PackageManager.PERMISSION_GRANTED)
        hasStoragePermission.value = granted
        if (granted) {
            viewModel.startAutoRefreshObserver()
            viewModel.refreshLibrary(silent = true)
        }
    }

    private fun requestVideoPermission() {
        storagePermissionLauncher.launch(if (Build.VERSION.SDK_INT >= 34)
            arrayOf(requiredVideoPermission(), Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
        else arrayOf(requiredVideoPermission()))
    }

    private fun launchPlayer(
        uri: Uri,
        title: String,
        playlistUris: List<String>,
        playlistTitles: List<String>,
        startIndex: Int,
        isVaultVideo: Boolean
    ) {
        val intent = Intent(this, PlayerActivity::class.java).apply {
            data = uri
            putExtra(PlayerActivity.EXTRA_TITLE, title)
            if (playlistUris.size > 1) {
                val token = (application as XPlayerApplication).storePlaylist(playlistUris, playlistTitles)
                putExtra("velo.playlist", token)
            }
            putExtra(PlayerActivity.EXTRA_START_INDEX, startIndex)
            putExtra(PlayerActivity.EXTRA_IS_VAULT_VIDEO, isVaultVideo)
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
