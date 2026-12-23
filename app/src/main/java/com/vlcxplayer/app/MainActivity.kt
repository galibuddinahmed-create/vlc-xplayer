package com.vlcxplayer.app

import android.Manifest
import android.app.Activity
import android.app.RecoverableSecurityException
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Intent
import android.content.IntentSender
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.os.TransactionTooLargeException
import android.provider.MediaStore
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.material3.AlertDialog
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.vlcxplayer.app.data.media.StreamAddress
import com.vlcxplayer.app.data.media.VideoItem
import com.vlcxplayer.app.data.media.Formatters
import com.vlcxplayer.app.ui.library.LibraryOneShotEvent
import com.vlcxplayer.app.ui.library.LibraryScreen
import com.vlcxplayer.app.ui.library.LibraryViewModel
import com.vlcxplayer.app.ui.library.PortableBackupActions
import com.vlcxplayer.app.ui.theme.VlcXPlayerTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {

    private val viewModel: LibraryViewModel by viewModels()
    private val storageGate = StartupStorageGate(this)
    private enum class VideoAccess { NONE, SELECTED, FULL }
    private val videoAccess = mutableStateOf(VideoAccess.NONE)
    private var lastRequestedRefreshAt = 0L
    private var returningFromPermissionSettings = false
    private var lastResumeLaunchAt = 0L
    private var resumeWatchedJob: Job? = null

    private enum class DeleteStep { CONFIRM, WRITE_PERMISSION, LEGACY_DELETE, LEGACY_CONSENT, ANDROID_11_PREPARE, ANDROID_11_CONSENT }
    private data class DeleteBatch(
        val uris: List<Uri>,
        val step: DeleteStep,
        val nextIndex: Int = 0,
        val deleted: List<Uri> = emptyList(),
        val names: List<String> = emptyList(),
        val totalBytes: Long = 0L,
        val hasUnknownSize: Boolean = false,
        val trash: Boolean = false,
        val skippedMissing: Int = 0
    )
    private data class LegacyDeleteAttempt(val removed: Boolean = false, val consent: IntentSender? = null)
    private val pendingDelete = mutableStateOf<DeleteBatch?>(null)

    private val storagePermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { storageGate.whenReady { checkAndRefreshPermission(force = true) } }

    private val openDocumentLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        storageGate.whenReady {
            if (uri != null) {
                lifecycleScope.launch(Dispatchers.IO) {
                    runCatching {
                        contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                }
                // Show the player immediately. It looks up the provider name on cancellable I/O.
                launchPlayer(uri, null, listOf(uri.toString()), emptyList(), 0)
            }
        }
    }

    private val openSubtitleFolderLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { treeUri: Uri? ->
        storageGate.whenReady {
            if (treeUri != null) {
                val persisted = runCatching {
                    contentResolver.takePersistableUriPermission(
                        treeUri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                }.isSuccess
                if (persisted) {
                    viewModel.setLocalSubtitleFolderUri(treeUri.toString())
                } else {
                    viewModel.showBanner("Could not persist access to that subtitle folder")
                }
            }
        }
    }

    private val legacyWritePermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { allowed ->
        storageGate.whenReady {
            val batch = pendingDelete.value
            if (batch?.step == DeleteStep.WRITE_PERMISSION) {
                if (allowed) continueLegacyDelete(batch)
                else finishDelete(batch, "Storage permission denied")
            }
        }
    }

    private val deleteIntentSenderLauncher = registerForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        storageGate.whenReady {
            val batch = pendingDelete.value
            if (batch != null) {
                when (batch.step) {
                    DeleteStep.ANDROID_11_CONSENT -> {
                        // createDeleteRequest performs the requested operation before returning RESULT_OK.
                        if (result.resultCode == Activity.RESULT_OK) finishDelete(batch.copy(deleted = batch.uris))
                        else finishDelete(batch, if (batch.trash) "Move to trash canceled" else "Deletion canceled")
                    }
                    DeleteStep.LEGACY_CONSENT -> {
                        // Android 10 only grants access. Retry this exact URI once; a consent result is not a deletion.
                        if (result.resultCode == Activity.RESULT_OK) continueLegacyDelete(batch, retryApprovedUri = true)
                        else finishDelete(batch, if (batch.trash) "Move to trash canceled" else "Deletion canceled")
                    }
                    else -> Unit
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        storageGate.start { openLibrary(savedInstanceState) }
    }

    private fun openLibrary(savedInstanceState: Bundle?) {
        pendingDelete.value = restoreDeleteBatch(savedInstanceState)
        pendingDelete.value?.let { batch ->
            if (batch.step == DeleteStep.LEGACY_DELETE || batch.step == DeleteStep.ANDROID_11_PREPARE) {
                // The old Activity may have been destroyed during provider I/O. Never replay that operation.
                finishDelete(batch, "Deletion interrupted; check your library")
            }
        }
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.BLACK),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.BLACK)
        )
        checkAndRefreshPermission()
        lifecycleScope.launch {
            viewModel.events.collect { event ->
                when (event) {
                    is LibraryOneShotEvent.RequestOsDelete -> requestPublicDelete(event.videos)
                    is LibraryOneShotEvent.ShareVideos -> shareVideoUris(event.uris)
                }
            }
        }

        setContent {
            val state by viewModel.uiState.collectAsState()

            VlcXPlayerTheme(oledDarkMode = state.settings.oledDarkMode, paletteId = state.settings.paletteId) {
                LibraryScreen(
                    state = state,
                    hasStoragePermission = videoAccess.value != VideoAccess.NONE,
                    hasPartialMediaAccess = videoAccess.value == VideoAccess.SELECTED,
                    onRequestPermission = { requestVideoPermission() },
                    onOpenPermissionSettings = ::openPermissionSettings,
                    onPickSingleVideo = {
                        try {
                            openDocumentLauncher.launch(arrayOf("video/*"))
                        } catch (_: ActivityNotFoundException) {
                            viewModel.showBanner("No file picker app available on this device")
                        }
                    },
                    onPickSubtitleFolder = {
                        try {
                            openSubtitleFolderLauncher.launch(null)
                        } catch (_: ActivityNotFoundException) {
                            viewModel.showBanner("No folder picker app available on this device")
                        }
                    },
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
                        val now = SystemClock.elapsedRealtime()
                        if (now - lastResumeLaunchAt >= 500L) {
                            lastResumeLaunchAt = now
                            val stream = StreamAddress.parse(item.uriString)
                            if (stream == null) {
                                val cleanUriString = item.uriString.trim()
                                launchPlayer(Uri.parse(cleanUriString), item.title, listOf(cleanUriString), listOf(item.title), 0)
                            } else {
                                resumeWatchedJob?.cancel()
                                resumeWatchedJob = lifecycleScope.launch {
                                    val remembered = try {
                                        (application as XPlayerApplication).playbackHistory.isRemembered(stream.url).await()
                                    } catch (cancelled: kotlinx.coroutines.CancellationException) {
                                        throw cancelled
                                    } catch (_: Exception) {
                                        false
                                    }
                                    launchPlayer(Uri.parse(stream.url), stream.label, listOf(stream.url), listOf(stream.label),
                                        0, saveNetworkStream = remembered, resumeExistingHistory = true)
                                }
                            }
                        }
                    },
                    onRemoveHistoryItem = viewModel::removeHistoryItem,
                    onUndoWatchHistoryHide = viewModel::undoHistoryHide,
                    onToggleVideoSelect = viewModel::toggleVideoSelection,
                    onSelectAllVideos = viewModel::selectAllVisibleVideos,
                    onClearSelection = viewModel::clearSelection,
                    onShareSingle = { v -> viewModel.shareVideos(listOf(v)) },
                    onShareSelected = viewModel::shareSelectedVideos,
                    onDeleteSingle = { v -> viewModel.requestDeleteVideos(listOf(v)) },
                    onDeleteSelected = viewModel::requestDeleteSelectedVideos,
                    onPlayStream = { url, title, remember ->
                        val address = StreamAddress.parse(url)
                        if (address == null) {
                            viewModel.showBanner("Enter a supported stream URL with a host")
                        } else {
                            val cleanTitle = title.trim().ifBlank { address.label }
                            launchPlayer(Uri.parse(address.url), cleanTitle, listOf(address.url), listOf(cleanTitle),
                                0, saveNetworkStream = remember)
                        }
                    },
                    onDeleteStream = viewModel::deleteStream,
                    onSaveSettings = viewModel::updateSettings,
                    backupActions = { enabled, onBusy, onRestored ->
                        PortableBackupActions(
                            enabled = enabled,
                            onBusy = onBusy,
                            onRestored = onRestored,
                            holder = viewModel.backupHolder
                        )
                    }
                )
                val batch = pendingDelete.value
                if (batch?.step == DeleteStep.CONFIRM) {
                    AlertDialog(
                        onDismissRequest = { if (pendingDelete.value == batch) pendingDelete.value = null },
                        title = {
                            val action = if (batch.trash) "Move to Android trash" else "Permanently delete"
                            Text("$action · ${batch.uris.size} video(s)?")
                        },
                        text = {
                            Column {
                                val known = Formatters.formatFileSize(batch.totalBytes)
                                Text(if (batch.hasUnknownSize) "$known known; some sizes unavailable" else "$known total")
                                Text(if (batch.trash) "These files can be recovered from your phone’s trash while Android retains them."
                                    else "This permanently deletes these videos.")
                                LazyColumn(Modifier.heightIn(max = 222.dp)) {
                                    items(batch.names) { name -> Text("• $name", maxLines = 2, overflow = TextOverflow.Ellipsis) }
                                }
                            }
                        },
                        confirmButton = {
                            TextButton(onClick = { confirmPublicRemoval(batch) }) {
                                Text(if (batch.trash) "Continue to Android trash" else "Delete permanently")
                            }
                        },
                        dismissButton = { TextButton(onClick = {
                            if (pendingDelete.value == batch) pendingDelete.value = null
                        }) { Text("Cancel") } }
                    )
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (storageGate.ready) checkAndRefreshPermission()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        pendingDelete.value?.let { batch ->
            outState.putBundle("public_delete", Bundle().apply {
                putStringArrayList("uris", ArrayList(batch.uris.map(Uri::toString)))
                putString("step", batch.step.name)
                putInt("next", batch.nextIndex)
                putStringArrayList("deleted", ArrayList(batch.deleted.map(Uri::toString)))
                putStringArrayList("names", ArrayList(batch.names))
                putLong("totalBytes", batch.totalBytes)
                putBoolean("unknownSize", batch.hasUnknownSize)
                putBoolean("trash", batch.trash)
                putInt("skippedMissing", batch.skippedMissing)
            })
        }
        super.onSaveInstanceState(outState)
    }

    private fun restoreDeleteBatch(state: Bundle?): DeleteBatch? {
        val saved = state?.getBundle("public_delete") ?: return null
        val name = saved.getString("step") ?: return null
        val step = DeleteStep.entries.firstOrNull { it.name == name } ?: return null
        val uris = saved.getStringArrayList("uris")?.map(Uri::parse).orEmpty()
        val next = saved.getInt("next")
        if (uris.isEmpty() || uris.size > 250 || next !in 0..uris.size || uris.any { !isPublicMediaItem(it) }) return null
        if (step == DeleteStep.LEGACY_CONSENT && next == uris.size) return null
        val deleted = saved.getStringArrayList("deleted")?.map(Uri::parse).orEmpty().filter { it in uris }
        val names = saved.getStringArrayList("names").orEmpty().take(uris.size).map { it.take(160) }
        val trash = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && saved.getBoolean("trash")
        return DeleteBatch(uris, step, next, deleted, names, saved.getLong("totalBytes").coerceAtLeast(0L),
            saved.getBoolean("unknownSize"), trash, saved.getInt("skippedMissing").coerceAtLeast(0))
    }

    private fun isPublicMediaItem(uri: Uri): Boolean =
        uri.scheme == "content" && uri.authority == MediaStore.AUTHORITY &&
            uri.pathSegments.size == 4 && uri.pathSegments[1] == "video" && uri.pathSegments[2] == "media" &&
            uri.lastPathSegment?.toLongOrNull()?.let { it >= 0 } == true

    // Only explicitly selected public-library files can enter this route. Import never auto-removes a source.
    private fun requestPublicDelete(input: List<VideoItem>) {
        val videos = input.distinctBy { it.uri }
        if (videos.isEmpty()) return
        if (pendingDelete.value != null) {
            viewModel.showBanner("Finish the current file removal first")
            return
        }
        val uris = videos.map { it.uri }
        if (uris.any { !isPublicMediaItem(it) } || uris.size > 250) {
            viewModel.showBanner("Choose up to 250 videos from your device library")
            return
        }
        val total = videos.fold(0L) { current, item ->
            val bytes = item.sizeBytes.coerceAtLeast(0)
            if (Long.MAX_VALUE - current < bytes) Long.MAX_VALUE else current + bytes
        }
        pendingDelete.value = DeleteBatch(
            uris = uris, step = DeleteStep.CONFIRM,
            names = videos.map { it.displayName.take(160).ifBlank { "Video" } },
            totalBytes = total, hasUnknownSize = videos.any { it.sizeBytes <= 0L },
            trash = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
        )
    }

    private fun confirmPublicRemoval(batch: DeleteBatch) {
        if (pendingDelete.value != batch) return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R || !batch.trash) {
            confirmLegacyDelete(batch)
            return
        }
        val preparing = batch.copy(step = DeleteStep.ANDROID_11_PREPARE)
        pendingDelete.value = preparing
        lifecycleScope.launch {
            val (existingUris, skippedCount) = withContext(Dispatchers.IO) {
                val existing = batch.uris.filter { uri ->
                    try {
                        contentResolver.query(uri, arrayOf(MediaStore.Video.Media._ID), null, null, null)?.use { c ->
                            c.moveToFirst()
                        } == true
                    } catch (_: RuntimeException) {
                        false
                    }
                }
                existing to (batch.uris.size - existing.size)
            }
            if (pendingDelete.value != preparing) return@launch
            if (existingUris.isEmpty()) {
                finishDelete(preparing, "Selected videos are no longer available in MediaStore")
                return@launch
            }
            val activeBatch = if (skippedCount > 0) {
                preparing.copy(uris = existingUris, skippedMissing = skippedCount)
            } else preparing
            val sender = withContext(Dispatchers.IO) {
                try {
                    MediaStore.createTrashRequest(contentResolver, activeBatch.uris, true).intentSender
                } catch (_: RuntimeException) {
                    null
                }
            }
            if (pendingDelete.value != preparing) return@launch
            if (sender == null) finishDelete(activeBatch, "Unable to request Android trash; no files changed")
            else launchDeleteConsent(activeBatch.copy(step = DeleteStep.ANDROID_11_CONSENT), sender)
        }
    }

    private fun confirmLegacyDelete(batch: DeleteBatch) {
        if (pendingDelete.value != batch) return
        val legacyWriteRequired = Build.VERSION.SDK_INT <= Build.VERSION_CODES.P &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED
        if (legacyWriteRequired) {
            val waiting = batch.copy(step = DeleteStep.WRITE_PERMISSION)
            pendingDelete.value = waiting
            runCatching { legacyWritePermissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE) }
                .onFailure { finishDelete(waiting, "Unable to request storage permission") }
        } else {
            continueLegacyDelete(batch)
        }
    }

    private fun continueLegacyDelete(batch: DeleteBatch, retryApprovedUri: Boolean = false) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R || pendingDelete.value != batch) return
        var progress = batch.copy(step = DeleteStep.LEGACY_DELETE)
        pendingDelete.value = progress
        lifecycleScope.launch {
            var retried = retryApprovedUri
            while (progress.nextIndex < progress.uris.size) {
                val target = progress.uris[progress.nextIndex]
                val attempt = withContext(Dispatchers.IO) {
                    try {
                        LegacyDeleteAttempt(removed = contentResolver.delete(target, null, null) > 0)
                    } catch (failure: SecurityException) {
                        val sender = if (!retried && Build.VERSION.SDK_INT == Build.VERSION_CODES.Q &&
                            failure is RecoverableSecurityException
                        ) failure.userAction.actionIntent.intentSender else null
                        LegacyDeleteAttempt(consent = sender)
                    } catch (_: RuntimeException) {
                        LegacyDeleteAttempt()
                    }
                }
                if (pendingDelete.value != progress) return@launch
                if (attempt.consent != null) {
                    launchDeleteConsent(progress.copy(step = DeleteStep.LEGACY_CONSENT), attempt.consent)
                    return@launch
                }
                progress = progress.copy(
                    nextIndex = progress.nextIndex + 1,
                    deleted = if (attempt.removed) progress.deleted + target else progress.deleted
                )
                pendingDelete.value = progress
                retried = false
            }
            finishDelete(progress)
        }
    }

    private fun launchDeleteConsent(batch: DeleteBatch, sender: IntentSender) {
        pendingDelete.value = batch
        runCatching { deleteIntentSenderLauncher.launch(IntentSenderRequest.Builder(sender).build()) }
            .onFailure { finishDelete(batch, "Unable to request deletion") }
    }

    private fun finishDelete(batch: DeleteBatch, detail: String? = null) {
        pendingDelete.value = null
        viewModel.onOsDeleteCompleted(batch.deleted, movedToTrash = batch.trash)
        val deleted = batch.deleted.size
        val unconfirmed = batch.uris.size - deleted
        val base = when {
            deleted == 0 && detail != null -> detail
            batch.trash && deleted == 0 -> "No videos were confirmed moved to Android trash"
            batch.trash && unconfirmed == 0 -> "Moved $deleted video(s) to Android trash"
            batch.trash -> "Moved $deleted of ${batch.uris.size} videos to Android trash"
            deleted == 0 -> "No videos could be confirmed deleted"
            deleted == 1 && unconfirmed == 0 -> "Deleted 1 video"
            unconfirmed == 0 -> "Deleted $deleted videos"
            else -> "Deleted $deleted of ${batch.uris.size} videos"
        }
        val skippedNote = if (batch.skippedMissing > 0) {
            "Skipped ${batch.skippedMissing} video(s) already removed outside Velo"
        } else null
        val message = when {
            deleted == 0 && detail != null -> listOfNotNull(detail, skippedNote).joinToString(". ")
            detail != null && deleted != 0 -> "$base. ${listOfNotNull(detail, skippedNote).joinToString(". ")}."
            skippedNote != null -> "$base. $skippedNote."
            else -> base
        }
        viewModel.showBanner(message)
    }

    private fun shareVideoUris(uris: List<Uri>) {
        if (uris.isEmpty()) return
        if (uris.size > 250) {
            viewModel.showBanner("Select up to 250 videos to share at once")
            return
        }
        val clip = ClipData.newRawUri(
            if (uris.size == 1) "Video" else "Videos",
            uris.first()
        ).apply {
            for (i in 1 until uris.size) {
                addItem(ClipData.Item(uris[i]))
            }
        }
        val intent = if (uris.size == 1) {
            Intent(Intent.ACTION_SEND).apply {
                type = "video/*"
                putExtra(Intent.EXTRA_STREAM, uris.first())
                clipData = clip
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        } else {
            Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                type = "video/*"
                putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
                clipData = clip
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }
        try {
            startActivity(Intent.createChooser(intent, if (uris.size == 1) "Share Video" else "Share ${uris.size} Videos"))
        } catch (_: ActivityNotFoundException) {
            viewModel.showBanner("No app available to share videos")
        } catch (_: TransactionTooLargeException) {
            viewModel.showBanner("Too many videos selected to share; try fewer items")
        } catch (_: RuntimeException) {
            viewModel.showBanner("Could not open share sheet; try selecting fewer videos")
        }
    }

    private fun requiredVideoPermission(): String {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.READ_MEDIA_VIDEO
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }
    }

    private fun checkAndRefreshPermission(force: Boolean = false) {
        val full = ContextCompat.checkSelfPermission(this, requiredVideoPermission()) == PackageManager.PERMISSION_GRANTED
        val selected = Build.VERSION.SDK_INT >= 34 && ContextCompat.checkSelfPermission(
            this, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED
        ) == PackageManager.PERMISSION_GRANTED
        val access = when {
            full -> VideoAccess.FULL
            selected -> VideoAccess.SELECTED
            else -> VideoAccess.NONE
        }
        val changed = videoAccess.value != access
        val lostFullAccess = videoAccess.value == VideoAccess.FULL && access != VideoAccess.FULL
        videoAccess.value = access
        val settingsReturn = returningFromPermissionSettings
        returningFromPermissionSettings = false
        if (access == VideoAccess.NONE) {
            viewModel.onVideoPermissionRevoked()
        } else {
            if (lostFullAccess) {
                viewModel.onVideoPermissionRevoked()
            }
            viewModel.startAutoRefreshObserver()
            val now = SystemClock.elapsedRealtime()
            // The MediaStore observer handles ordinary updates. Refresh after permission actions,
            // downgrade immediately, and when using SELECTED access (since swapping selected items
            // in Android Settings does not change VideoAccess or fire the MediaStore observer).
            if (force || changed || settingsReturn || access == VideoAccess.SELECTED ||
                lastRequestedRefreshAt == 0L || now - lastRequestedRefreshAt >= 30_000L
            ) {
                lastRequestedRefreshAt = now
                viewModel.refreshLibrary(silent = true)
            }
        }
    }

    private fun openPermissionSettings() {
        returningFromPermissionSettings = true
        try {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
        } catch (_: ActivityNotFoundException) {
            returningFromPermissionSettings = false
            viewModel.showBanner("Open Android Settings → Apps → Velo → Permissions.")
        }
    }

    private fun requestVideoPermission() {
        try {
            storagePermissionLauncher.launch(if (Build.VERSION.SDK_INT >= 34)
                arrayOf(requiredVideoPermission(), Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
            else arrayOf(requiredVideoPermission()))
        } catch (_: ActivityNotFoundException) {
            viewModel.showBanner("Could not open permission dialog. Open Android Settings → Apps → Velo → Permissions.")
        }
    }

    private fun launchPlayer(
        uri: Uri,
        title: String?,
        playlistUris: List<String>,
        playlistTitles: List<String>,
        startIndex: Int,
        saveNetworkStream: Boolean = false,
        resumeExistingHistory: Boolean = false
    ) {
        val intent = Intent(this, PlayerActivity::class.java).apply {
            data = uri
            if (title != null) putExtra(PlayerActivity.EXTRA_TITLE, title)
            if (playlistUris.size > 1) {
                val token = (application as XPlayerApplication).storePlaylist(playlistUris, playlistTitles)
                putExtra("velo.playlist", token)
            }
            putExtra(PlayerActivity.EXTRA_START_INDEX, startIndex)
            putExtra(PlayerActivity.EXTRA_SAVE_NETWORK_STREAM, saveNetworkStream)
            putExtra(PlayerActivity.EXTRA_RESUME_EXISTING_HISTORY, resumeExistingHistory)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(intent)
    }
}
