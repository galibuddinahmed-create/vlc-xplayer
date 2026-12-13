package com.vlcxplayer.app

import android.Manifest
import android.app.Activity
import android.app.RecoverableSecurityException
import android.content.Intent
import android.content.IntentSender
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.MediaStore
import android.provider.Settings
import android.view.WindowManager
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.flow.filterNotNull
import com.vlcxplayer.app.data.local.LibraryTab
import com.vlcxplayer.app.data.media.StreamAddress
import com.vlcxplayer.app.data.media.VideoItem
import com.vlcxplayer.app.data.media.Formatters
import com.vlcxplayer.app.ui.library.LibraryOneShotEvent
import com.vlcxplayer.app.ui.library.LibraryScreen
import com.vlcxplayer.app.ui.library.LibraryViewModel
import com.vlcxplayer.app.ui.theme.VlcXPlayerTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {

    private val viewModel: LibraryViewModel by viewModels()
    private val storageGate = StartupStorageGate(this)
    private enum class VideoAccess { NONE, SELECTED, FULL }
    private val videoAccess = mutableStateOf(VideoAccess.NONE)
    private var lastRequestedRefreshAt = 0L
    private var returningFromPermissionSettings = false

    private enum class DeleteStep { CONFIRM, WRITE_PERMISSION, LEGACY_DELETE, LEGACY_CONSENT, ANDROID_11_PREPARE, ANDROID_11_CONSENT }
    private data class DeleteBatch(
        val uris: List<Uri>,
        val step: DeleteStep,
        val nextIndex: Int = 0,
        val deleted: List<Uri> = emptyList(),
        val names: List<String> = emptyList(),
        val totalBytes: Long = 0L,
        val hasUnknownSize: Boolean = false,
        val trash: Boolean = false
    )
    private data class LegacyDeleteAttempt(val removed: Boolean = false, val consent: IntentSender? = null)
    private val pendingDelete = mutableStateOf<DeleteBatch?>(null)
    private var openingVaultPlayer: Boolean = false

    private var recoveredVaultSummary: Pair<Int, Int>? = null

    private fun reloadRecoveredVault(restored: Int, unreadable: Int) {
        recoveredVaultSummary = restored to unreadable
        viewModelStore.clear()
        recreate()
    }

    internal fun pickingVaultFolder() {
        openingVaultPlayer = true
    }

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
                launchPlayer(uri, null, listOf(uri.toString()), emptyList(), 0, isVaultVideo = false)
            }
        }
    }

    private val openSubtitleFolderLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { treeUri: Uri? ->
        storageGate.whenReady {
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
    }

    private val importToVaultLauncher = registerForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris: List<Uri> ->
        storageGate.whenReady {
            if (uris.isNotEmpty()) {
                viewModel.handleSharedMediaToVault(uris)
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
        val initialIntent = intent
        storageGate.start { openLibrary(savedInstanceState, initialIntent) }
    }

    private fun openLibrary(savedInstanceState: Bundle?, initialIntent: Intent) {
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
        if (savedInstanceState == null) handleIncomingShareIntent(initialIntent)
        val recoveredCount = savedInstanceState?.getInt("velo.recoveredCount") ?: 0
        if (recoveredCount > 0) {
            viewModel.openRecoveredVault(recoveredCount, savedInstanceState?.getInt("velo.recoveredUnreadable") ?: 0)
        }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                val app = application as XPlayerApplication
                app.vaultRecoveryReceipt.filterNotNull().collect { result ->
                    if (app.consumeVaultRecoveryReceipt(result)) {
                        reloadRecoveredVault(result.restored, result.unreadable)
                    }
                }
            }
        }

        lifecycleScope.launch {
            viewModel.events.collect { event ->
                when (event) {
                    is LibraryOneShotEvent.RequestOsDelete -> requestPublicDelete(event.videos)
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

            // Visible Vault file work should not be interrupted by ordinary screen timeout.
            LaunchedEffect(state.vaultBusyMessage != null) {
                if (state.vaultBusyMessage != null) {
                    window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                } else {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
            }

            // Protect Vault screen against screenshots & Recent Apps thumbnails
            val shouldBeSecure = state.activeTab == LibraryTab.VAULT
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
                    hasStoragePermission = videoAccess.value != VideoAccess.NONE,
                    hasPartialMediaAccess = videoAccess.value == VideoAccess.SELECTED,
                    onRequestPermission = { requestVideoPermission() },
                    onOpenPermissionSettings = ::openPermissionSettings,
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
                        val stream = StreamAddress.parse(item.uriString)
                        val uri = Uri.parse(item.uriString)
                        if (stream == null) {
                            launchPlayer(uri, item.title, listOf(item.uriString), listOf(item.title), 0, isVaultVideo = false)
                        } else {
                            lifecycleScope.launch {
                                val remembered = try {
                                    (application as XPlayerApplication).playbackHistory.isRemembered(stream.url).await()
                                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                                    throw cancelled
                                } catch (_: Exception) {
                                    false
                                }
                                launchPlayer(uri, stream.label, listOf(stream.url), listOf(stream.label),
                                    0, isVaultVideo = false, saveNetworkStream = remembered, resumeExistingHistory = true)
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
                    onRestoreVault = viewModel::restoreVaultVideos,
                    onAcknowledgeImportResult = viewModel::acknowledgeImportResult,
                    onCancelVaultImport = viewModel::cancelVaultImport,
                    onDeleteVaultSingle = { item -> viewModel.deleteVaultVideos(listOf(item)) },
                    onDeleteVaultSelected = viewModel::deleteSelectedVaultVideos,
                    onLoadVaultThumb = { item -> viewModel.loadVaultThumb(item) },
                    onLoadVaultFullPhoto = { item -> viewModel.loadVaultFullPhoto(item) },
                    onImportToVault = {
                        openingVaultPlayer = true
                        importToVaultLauncher.launch(arrayOf("image/*", "video/*"))
                    },
                    onPlayStream = { url, title, remember ->
                        val address = StreamAddress.parse(url)
                        if (address == null) {
                            viewModel.showBanner("Enter a supported stream URL with a host")
                        } else {
                            val cleanTitle = title.trim().ifBlank { address.label }
                            launchPlayer(Uri.parse(address.url), cleanTitle, listOf(address.url), listOf(cleanTitle),
                                0, isVaultVideo = false, saveNetworkStream = remember)
                        }
                    },
                    onDeleteStream = viewModel::deleteStream,
                    onSaveSettings = viewModel::updateSettings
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
                                    else "This permanently deletes these videos. A Vault copy, if any, is untouched.")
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

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        storageGate.whenReady { handleIncomingShareIntent(intent) }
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
        if (storageGate.ready) checkAndRefreshPermission()
    }

    override fun onStop() {
        super.onStop()
        // Auto-lock Private Vault when app moves to background (unless launching Vault Player!)
        if (storageGate.ready && !isChangingConfigurations && !openingVaultPlayer) {
            viewModel.lockVault()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        recoveredVaultSummary?.let { (restored, unreadable) ->
            outState.putInt("velo.recoveredCount", restored)
            outState.putInt("velo.recoveredUnreadable", unreadable)
        }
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
            saved.getBoolean("unknownSize"), trash)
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
            val sender = withContext(Dispatchers.IO) {
                try {
                    MediaStore.createTrashRequest(contentResolver, batch.uris, true).intentSender
                } catch (_: RuntimeException) {
                    null
                }
            }
            if (pendingDelete.value != preparing) return@launch
            if (sender == null) finishDelete(preparing, "Unable to request Android trash; no files changed")
            else launchDeleteConsent(preparing.copy(step = DeleteStep.ANDROID_11_CONSENT), sender)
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
        viewModel.showBanner(if (detail != null && deleted != 0) "$base. $detail." else base)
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
            if (lostFullAccess || (access == VideoAccess.SELECTED && (force || settingsReturn))) {
                viewModel.onVideoPermissionRevoked()
            }
            viewModel.startAutoRefreshObserver()
            val now = SystemClock.elapsedRealtime()
            // The MediaStore observer handles ordinary updates. Refresh after permission actions and
            // downgrade immediately, but do not rescan the whole library on every quick return.
            if (force || changed || settingsReturn || lastRequestedRefreshAt == 0L || now - lastRequestedRefreshAt >= 30_000L) {
                lastRequestedRefreshAt = now
                viewModel.refreshLibrary(silent = true)
            }
        }
    }

    private fun openPermissionSettings() {
        returningFromPermissionSettings = true
        try {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
        } catch (_: android.content.ActivityNotFoundException) {
            returningFromPermissionSettings = false
            viewModel.showBanner("Open Android Settings → Apps → Velo → Permissions.")
        }
    }

    private fun requestVideoPermission() {
        storagePermissionLauncher.launch(if (Build.VERSION.SDK_INT >= 34)
            arrayOf(requiredVideoPermission(), Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
        else arrayOf(requiredVideoPermission()))
    }

    private fun launchPlayer(
        uri: Uri,
        title: String?,
        playlistUris: List<String>,
        playlistTitles: List<String>,
        startIndex: Int,
        isVaultVideo: Boolean,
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
            putExtra(PlayerActivity.EXTRA_IS_VAULT_VIDEO, isVaultVideo)
            putExtra(PlayerActivity.EXTRA_SAVE_NETWORK_STREAM, saveNetworkStream)
            putExtra(PlayerActivity.EXTRA_RESUME_EXISTING_HISTORY, resumeExistingHistory)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(intent)
    }
}
