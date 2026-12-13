package com.vlcxplayer.app.ui.library

import kotlinx.coroutines.flow.asStateFlow
import com.vlcxplayer.app.data.vault.VaultArchive
import com.vlcxplayer.app.data.vault.VaultFolderProbe
import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.runtime.Immutable
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.vlcxplayer.app.XPlayerApplication
import com.vlcxplayer.app.data.local.AppSettings
import com.vlcxplayer.app.data.local.LibraryTab
import com.vlcxplayer.app.data.local.PlaybackStateEntity
import com.vlcxplayer.app.data.local.PlaybackBadge
import com.vlcxplayer.app.data.local.SortOrder
import com.vlcxplayer.app.data.local.StorageArea
import com.vlcxplayer.app.data.local.StreamHistoryEntity
import com.vlcxplayer.app.data.local.VaultVideoEntity
import com.vlcxplayer.app.data.media.Formatters
import com.vlcxplayer.app.data.media.MediaStoreRepository
import com.vlcxplayer.app.data.media.VideoFolder
import com.vlcxplayer.app.data.media.VideoItem
import com.vlcxplayer.app.data.media.VideoRowUiModel
import com.vlcxplayer.app.data.vault.SharedEncryptOutcome
import com.vlcxplayer.app.data.vault.VaultOrphanInventory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID

sealed interface LibraryOneShotEvent {
    data class RequestOsDelete(val videos: List<VideoItem>) : LibraryOneShotEvent
    data class ShareVideos(val uris: List<Uri>) : LibraryOneShotEvent
    data class PlayVaultVideo(val streamUrl: String, val title: String) : LibraryOneShotEvent
}

@Immutable
data class VaultImportNotice(val id: String, val message: String)

@Immutable
data class LibraryUiState(
    val isInitialLoading: Boolean = true,
    val isRefreshing: Boolean = false,
    val videos: List<VideoRowUiModel> = emptyList(),
    val folders: List<VideoFolder> = emptyList(),
    val selectedFolder: VideoFolder? = null,
    val activeTab: LibraryTab = LibraryTab.FOLDERS,
    val searchQuery: String = "",
    val isSearchActive: Boolean = false,
    val isSearchFiltering: Boolean = false,
    val recentlyWatched: List<PlaybackStateEntity> = emptyList(),
    val continueWatching: List<PlaybackStateEntity> = emptyList(),
    val canUndoWatchHistoryHide: Boolean = false,
    val streamHistory: List<StreamHistoryEntity> = emptyList(),
    val settings: AppSettings = AppSettings(),
    val autoRefreshBanner: String? = null,
    val selectedVideoIds: Set<Long> = emptySet(),
    val vaultVideos: List<VaultVideoEntity> = emptyList(),
    val selectedVaultIds: Set<String> = emptySet(),
    val isVaultUnlocked: Boolean = false,
    val isVaultPinConfigured: Boolean = false,
    val vaultRecoveryRequired: Boolean = false,
    val usingSeparatePublicStorage: Boolean = false,
    val vaultBusyMessage: String? = null,
    val showPinSetupModal: Boolean = false,
    val importNotice: VaultImportNotice? = null
)

@OptIn(FlowPreview::class, ExperimentalCoroutinesApi::class)
class LibraryViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as XPlayerApplication
    private val mediaRepo = MediaStoreRepository(application)
    private val dao = app.database.playbackStateDao()
    private val vaultDao = app.vaultDao
    private val vaultRepo = app.vaultRepository
    private val prefs = app.preferences
    private val preferencesFlow = app.monitorStorageReads(prefs.settings, StorageArea.SETTINGS)
    private fun <T> watchedStorage(flow: Flow<T>): Flow<T> = app.monitorStorageReads(flow, StorageArea.DATABASE)
    internal val backups = vaultRepo.backups
    private val vaultRows = app.monitorStorageReads(vaultDao.observeAll(), StorageArea.VAULT).onStart { emit(emptyList()) }
    private val vaultPinState = app.monitorStorageReads(vaultRepo.pinState, StorageArea.VAULT).onStart { emit(false) }
    private val bin = application.getSharedPreferences(app.vaultTrashPreferencesName, 0)
    private val removed = MutableStateFlow(bin.getStringSet("ids", emptySet()).orEmpty().toSet())
    internal val trash = combine(vaultRows, removed, vaultRepo.unlockState) { items, ids, open ->
        if (open) items.filter { it.id in ids } else emptyList()
    }

    internal class PendingVaultBackupSetup(
        val folder: Uri,
        val probe: VaultFolderProbe? = null,
        val code: String? = null
    )

    private val setupCandidate = MutableStateFlow<PendingVaultBackupSetup?>(null)
    internal val pendingVaultBackupSetup = setupCandidate.asStateFlow()
    private var folderProbeJob: Job? = null

    internal fun prepareBackupSetup(folder: Uri) {
        // Keep the exact code for a reopened folder even after auto-lock. A probe
        // never generates secrets, and the code never enters SavedState or prefs.
        val existing = setupCandidate.value
        if (existing != null && backups.sameFolder(existing.folder, folder) && existing.probe?.readable != false) return
        folderProbeJob?.cancel()
        val candidate = PendingVaultBackupSetup(folder)
        setupCandidate.value = candidate
        folderProbeJob = viewModelScope.launch {
            val probe = backups.probeFolder(folder)
            if (setupCandidate.value === candidate) setupCandidate.value = PendingVaultBackupSetup(folder, probe)
        }
    }

    internal fun generateBackupSetupCode() {
        val active = setupCandidate.value ?: return
        if (active.code != null || active.probe?.readable != true || active.probe.containsBackups) return
        setupCandidate.value = PendingVaultBackupSetup(active.folder, active.probe, VaultArchive.newCode())
    }

    internal fun clearPendingBackupSetup() {
        folderProbeJob?.cancel()
        setupCandidate.value = null
    }

    private val orphanInventory = MutableStateFlow<VaultOrphanInventory?>(null)
    internal val vaultOrphanInventory = orphanInventory.asStateFlow()

    internal fun auditVaultOnOpen() {
        orphanInventory.value = null
        viewModelScope.launch { orphanInventory.value = vaultRepo.auditUnreferencedVaultMedia() }
    }

    internal fun checkBackupFolderHealth() {
        viewModelScope.launch { backups.refreshHealth() }
    }

    fun disconnectBackup() {
        if (vaultRepo.isUnlocked()) viewModelScope.launch { vaultRepo.disconnectBackups() }
    }

    fun manageBackups(folder: Uri?, code: String?, recover: Boolean) {
        if (!vaultRepo.isUnlocked() || backups.progress.value != null) return
        viewModelScope.launch {
            try {
                vaultRepo.manageBackups(folder, code, recover, trashedIds = removed.value)
            } finally {
                val candidate = setupCandidate.value
                if (!recover && folder != null && candidate != null && backups.sameFolder(folder, candidate.folder) &&
                    backups.configuredFolderMatches(folder)) clearPendingBackupSetup()
            }
        }
    }

    private val trashWrite = Mutex()

    private suspend fun updateTrash(change: (Set<String>) -> Set<String>): Boolean = trashWrite.withLock {
        withContext(Dispatchers.IO) {
            val ids = change(removed.value)
            if (!bin.edit().putStringSet("ids", ids).commit()) return@withContext false
            removed.value = ids
            selectedVaultIds.value = emptySet()
            true
        }
    }

    fun undoRemoval(item: VaultVideoEntity) {
        if (!vaultRepo.isUnlocked()) return
        viewModelScope.launch {
            if (vaultRepo.isUnlocked() && !updateTrash { it - item.id }) {
                showBanner("Could not update Vault trash. The encrypted file was kept.")
            }
        }
    }

    fun eraseRemoved(item: VaultVideoEntity) {
        if (item.id !in removed.value || !vaultRepo.isUnlocked()) return
        viewModelScope.launch {
            val outcome = vaultRepo.deleteVaultItemsPermanently(listOf(item))
            if (outcome.erasedIds.isNotEmpty()) updateTrash { it - outcome.erasedIds.toSet() }
            backups.message.value = if (outcome.failedCount > 0) {
                "Could not erase the local copy. Retry from Vault trash."
            } else {
                "Local Vault copy erased. Backups kept."
            }
        }
    }

    private val rawVideos = MutableStateFlow<List<VideoItem>>(emptyList())
    private val isInitialLoading = MutableStateFlow(true)
    private val isRefreshing = MutableStateFlow(false)
    private val selectedFolderId = MutableStateFlow<String?>(null)
    private val activeTab = MutableStateFlow(LibraryTab.FOLDERS)
    private val searchQuery = MutableStateFlow("")
    private val isSearchActive = MutableStateFlow(false)
    private val autoRefreshBanner = MutableStateFlow<String?>(null)

    private val selectedVideoIds = MutableStateFlow<Set<Long>>(emptySet())
    private val selectedVaultIds = MutableStateFlow<Set<String>>(emptySet())
    private val isVaultUnlocked = vaultRepo.unlockState
    private val vaultBusyMessage = MutableStateFlow<String?>(null)
    private val showPinSetupModal = MutableStateFlow(false)
    private data class VaultImportBatch(val uris: List<Uri>, val mime: String?)
    private val imports = VaultImportQueue<VaultImportBatch>()
    private var importJob: Job? = null
    private var runningImport = false
    private var cancelRequested = false

    fun cancelVaultImport() {
        if (runningImport) {
            cancelRequested = true
            importJob?.cancel()
        }
    }
    private val vaultOperation = Mutex()
    private val noticePrefs = application.getSharedPreferences("vault_import_notices", 0)
    private val importNotices = MutableStateFlow(
        noticePrefs.getString("records", null).orEmpty().lineSequence().mapNotNull { record ->
            val id = record.substringBefore('|')
            val message = record.substringAfter('|', "")
            if (id.isNotBlank() && message.isNotBlank()) VaultImportNotice(id, message) else null
        }.toList()
    )

    private val _events = MutableSharedFlow<LibraryOneShotEvent>(extraBufferCapacity = 4)
    val events: SharedFlow<LibraryOneShotEvent> = _events.asSharedFlow()

    private var observerStarted = false
    private var bannerJob: Job? = null
    private var refreshJob: Job? = null
    private var libraryAccess = true

    private val historyUndo = MutableStateFlow<Set<String>>(emptySet())
    private var historyUndoJob: Job? = null

    private data class IndexedVideo(val item: VideoItem, val searchText: String)
    private data class MediaProjection(
        val rows: List<VideoRowUiModel>,
        val folders: List<VideoFolder>,
        val selectedFolder: VideoFolder?,
        val query: String
    )

    // Rebuild the text index and sort only when the MediaStore snapshot or sort order changes.
    // Churn from playback progress, selection, spinner/banner state and settings does not re-index.
    private val orderedVideos = combine(
        rawVideos.map { videos ->
            videos.map { video ->
                IndexedVideo(video, normalizeLibrarySearch("${video.displayName} ${video.title} ${video.folderName}"))
            }
        },
        preferencesFlow.map { it.sortOrder }.distinctUntilChanged()
    ) { indexed, order ->
        when (order) {
            SortOrder.DATE_DESC -> indexed.sortedByDescending { it.item.dateAddedSec }
            SortOrder.NAME_ASC -> indexed.sortedWith { a, b -> compareEpisodeNames(a.item.displayName, b.item.displayName) }
            SortOrder.SIZE_DESC -> indexed.sortedByDescending { it.item.sizeBytes }
            SortOrder.DURATION_DESC -> indexed.sortedByDescending { it.item.durationMs }
        }
    }

    private val playbackBadges = rawVideos
        .map { videos -> videos.map { it.uri.toString() }.distinct().sorted() }
        .distinctUntilChanged()
        .flatMapLatest { uris ->
            if (uris.isEmpty()) flowOf(emptyMap<String, PlaybackBadge>())
            else combine(uris.chunked(500).map { watchedStorage(dao.observeBadges(it)) }) { chunks ->
                chunks.asSequence().flatten().associateBy { it.uriString }
            }
        }

    private val mediaProjection = combine(
        orderedVideos,
        playbackBadges,
        searchQuery.debounce { if (it.isBlank()) 0L else 180L },
        selectedFolderId
    ) { indexed, statesMap, query, folderId ->
        val words = librarySearchWords(query)
        val rowModels = indexed.map { entry ->
            val video = entry.item
            val st = statesMap[video.uri.toString()]
            val total = if (video.durationMs > 0L) video.durationMs else (st?.durationMs ?: 0L)
            val progress = if (st?.completed == true) 1f else if (st != null && total > 0L) {
                (st.positionMs.toFloat() / total.toFloat()).coerceIn(0f, 1f)
            } else 0f

            VideoRowUiModel(
                video = video,
                durationText = Formatters.formatDuration(video.durationMs),
                sizeText = Formatters.formatFileSize(video.sizeBytes),
                dimensionsText = if (video.width > 0 && video.height > 0) "${video.width}×${video.height}" else "",
                resolutionBadge = video.resolutionBadge,
                progress = progress,
                hasSubtitle = st?.hasSubtitle == true,
                hasResume = st != null && !st.completed && st.positionMs > 5_000L
            )
        }

        val folders = rowModels.groupBy { it.video.bucketId }
            .map { (bucketId, rows) ->
                val totalBytes = rows.sumOf { it.video.sizeBytes }
                val unwatched = rows.count { !it.hasResume && statesMap[it.video.uri.toString()]?.completed != true }
                VideoFolder(
                    bucketId = bucketId,
                    name = rows.firstOrNull()?.video?.folderName ?: "Folder",
                    videos = rows,
                    videoCount = rows.size,
                    totalSizeText = Formatters.formatFileSize(totalBytes),
                    unwatchedCount = unwatched,
                    coverUri = rows.firstOrNull()?.video?.uri
                )
            }
            .sortedByDescending { it.videoCount }

        val selectedFolder = folderId?.let { id -> folders.firstOrNull { it.bucketId == id } }
        val visibleRows = rowModels.filterIndexed { index, row ->
            (selectedFolder == null || row.video.bucketId == selectedFolder.bucketId) &&
                librarySearchMatches(indexed[index].searchText, words)
        }
        MediaProjection(visibleRows, folders, selectedFolder, query)
    }

    val uiState: StateFlow<LibraryUiState> = combine(
        combine(mediaProjection, isInitialLoading, isRefreshing, activeTab) { projection, initLoad, refreshing, tab ->
            Quad(projection, initLoad, refreshing, tab)
        },
        combine(searchQuery, isSearchActive, autoRefreshBanner, selectedVideoIds, historyUndo) { q, open, banner, selIds, undo ->
            Quint(q, open, banner, selIds, undo)
        },
        combine(watchedStorage(dao.observeRecentlyWatched()), watchedStorage(dao.observeStreams()), preferencesFlow, watchedStorage(dao.observeResumable())) { recent, streams, settings, resume ->
            Quad(recent, streams, settings, resume)
        },
        combine(combine(vaultRows, removed) { all, ids -> all.filterNot { it.id in ids } }, selectedVaultIds, isVaultUnlocked, vaultBusyMessage, showPinSetupModal) { vList, vSel, unlocked, busy, pinModal ->
            Quint(vList, vSel, unlocked, busy, pinModal)
        },
        combine(importNotices, app.vaultRecoveryRequired, vaultPinState) { notices, recovery, configured ->
            Triple(notices, recovery, configured)
        }
    ) { core, flags, persisted, vaultState, vaultStatus ->
        LibraryUiState(
            isInitialLoading = core.second,
            isRefreshing = core.third,
            videos = core.first.rows,
            folders = core.first.folders,
            selectedFolder = core.first.selectedFolder,
            activeTab = core.fourth,
            searchQuery = flags.first,
            isSearchActive = flags.second,
            isSearchFiltering = flags.first != core.first.query,
            recentlyWatched = persisted.first,
            continueWatching = persisted.fourth,
            canUndoWatchHistoryHide = flags.fifth.isNotEmpty(),
            streamHistory = persisted.second,
            settings = persisted.third,
            autoRefreshBanner = flags.third,
            selectedVideoIds = flags.fourth,
            vaultVideos = if (vaultState.third) vaultState.first else emptyList(),
            selectedVaultIds = if (vaultState.third) vaultState.second else emptySet(),
            isVaultUnlocked = vaultState.third && !vaultStatus.second,
            vaultRecoveryRequired = vaultStatus.second,
            isVaultPinConfigured = vaultStatus.third,
            usingSeparatePublicStorage = app.usingSeparatePublicStorage,
            vaultBusyMessage = vaultState.fourth,
            showPinSetupModal = vaultState.fifth && !vaultStatus.second,
            importNotice = vaultStatus.first.firstOrNull()
        )
    }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), LibraryUiState())

    init {
        if (noticePrefs.getInt("pending_import_batches", 0) > 0) {
            // A share's temporary URI permission may have expired when the process stopped.
            // Persist only that the work was interrupted, not the private URIs or expired grants.
            addImportNotice("Vault imports were interrupted when Velo closed. Original files were kept. Select or share any missing files again.")
        }
        viewModelScope.launch {
            isVaultUnlocked.collect { open ->
                if (open) drainImports() else importJob?.cancel()
            }
        }
    }

    fun startAutoRefreshObserver() {
        if (observerStarted) return
        observerStarted = true
        viewModelScope.launch {
            mediaRepo.observeVideoChanges()
                .debounce(650L)
                .collect {
                    refreshLibrary(silent = true, fromObserver = true)
                }
        }
    }

    fun onVideoPermissionRevoked() {
        libraryAccess = false
        refreshJob?.cancel()
        rawVideos.value = emptyList()
        selectedVideoIds.value = emptySet()
        isInitialLoading.value = false
        isRefreshing.value = false
    }

    fun refreshLibrary(silent: Boolean = false, fromObserver: Boolean = false) {
        if (fromObserver && !libraryAccess) return
        if (!fromObserver) libraryAccess = true
        refreshJob?.cancel()
        refreshJob = viewModelScope.launch {
            if (!silent && !isInitialLoading.value) isRefreshing.value = true
            try {
                val oldIds = rawVideos.value.map { it.id }.toSet()
                val updated = mediaRepo.loadAllVideos()
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                val validIds = updated.map { it.id }.toSet()
                rawVideos.value = updated
                selectedVideoIds.value = selectedVideoIds.value.intersect(validIds)
                val added = if (oldIds.isEmpty()) 0 else validIds.count { it !in oldIds }
                if (fromObserver && added > 0) {
                    showBanner(if (added == 1) "1 new video found" else "$added new videos found")
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (!silent) showBanner("Could not refresh videos. Try again.")
            } finally {
                if (kotlinx.coroutines.currentCoroutineContext().isActive) {
                    isInitialLoading.value = false
                    isRefreshing.value = false
                }
            }
        }
    }

    fun showBanner(text: String) {
        bannerJob?.cancel()
        autoRefreshBanner.value = text
        bannerJob = viewModelScope.launch {
            delay(3_200L)
            autoRefreshBanner.value = null
        }
    }

    fun selectTab(tab: LibraryTab) {
        activeTab.value = tab
        setSearchActive(false)
        clearSelection()
        if (tab != LibraryTab.FOLDERS) {
            selectedFolderId.value = null
        }
    }

    fun openFolder(folder: VideoFolder) {
        clearSelection()
        selectedFolderId.value = folder.bucketId
    }

    fun closeFolder() {
        clearSelection()
        selectedFolderId.value = null
        setSearchActive(false)
    }

    fun setSearchActive(active: Boolean) {
        isSearchActive.value = active
        if (!active) searchQuery.value = ""
    }

    fun setSearchQuery(query: String) {
        clearSelection()
        searchQuery.value = query
    }

    fun toggleGridView() {
        viewModelScope.launch {
            prefs.setGridView(!uiState.value.settings.isGridView)
        }
    }

    fun setSortOrder(order: SortOrder) {
        viewModelScope.launch { prefs.setSortOrder(order) }
    }

    // ---- Multi-select, Share, Delete & Bulk Delete ----

    fun toggleVideoSelection(videoId: Long) {
        val current = selectedVideoIds.value
        selectedVideoIds.value = if (videoId in current) current - videoId else current + videoId
    }

    fun selectAllVisibleVideos() {
        if (uiState.value.isSearchFiltering) return
        val allIds = uiState.value.videos.map { it.video.id }.toSet()
        selectedVideoIds.value = if (selectedVideoIds.value.size == allIds.size && allIds.isNotEmpty()) {
            emptySet()
        } else {
            allIds
        }
    }

    fun clearSelection() {
        selectedVideoIds.value = emptySet()
        selectedVaultIds.value = emptySet()
    }

    fun shareVideos(videos: List<VideoItem>) {
        if (videos.isEmpty()) return
        _events.tryEmit(LibraryOneShotEvent.ShareVideos(videos.map { it.uri }))
        clearSelection()
    }

    fun shareSelectedVideos() {
        val selected = resolveSelectedPublicVideos()
        shareVideos(selected)
    }

    fun requestDeleteVideos(videos: List<VideoItem>) {
        if (videos.isEmpty()) return
        _events.tryEmit(LibraryOneShotEvent.RequestOsDelete(videos))
    }

    fun requestDeleteSelectedVideos() {
        val selected = resolveSelectedPublicVideos()
        requestDeleteVideos(selected)
    }

    fun onOsDeleteCompleted(deletedUris: List<Uri>, movedToTrash: Boolean = false) {
        val deleted = deletedUris.toSet()
        if (deleted.isEmpty()) return
        val deletedIds = rawVideos.value.filter { it.uri in deleted }.map { it.id }.toSet()
        selectedVideoIds.value = selectedVideoIds.value - deletedIds
        val removal = if (movedToTrash) {
            // Android trash may be undone in Gallery. Hide the history while keeping its resume state.
            deleted.map { app.playbackHistory.hideWatchHistory(it.toString()) }
        } else listOf(app.playbackHistory.removeHistory(deleted.map(Uri::toString)))
        viewModelScope.launch {
            try {
                removal.forEach { it.await() }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                showBanner("Files removed, but playback history could not be cleared.")
            }
        }
        refreshLibrary(silent = true)
    }

    // Media shares and library selections use one FIFO. Do not persist borrowed URI grants or replay them after process death.
    fun requestEncryptVideos(videos: List<VideoItem>) = enqueueImport(videos.map { it.uri }, "video/*")

    fun requestEncryptSelectedVideos() = requestEncryptVideos(resolveSelectedPublicVideos())

    fun dismissPinSetupModal() {
        if (!imports.isEmpty) {
            imports.clear()
            addImportNotice("Queued imports cancelled. Original files kept.")
        }
        showPinSetupModal.value = false
    }

    fun setupVaultPin(pin: String, onDone: (Boolean) -> Unit) {
        viewModelScope.launch {
            val ok = vaultRepo.setupNewPin(pin)
            if (ok) showPinSetupModal.value = false
            onDone(ok)
            if (ok) {
                if (imports.isEmpty) showBanner("Vault PIN set & unlocked")
                drainImports()
            }
        }
    }

    fun handleSharedMediaToVault(uris: List<Uri>, hintMimeType: String? = null) = enqueueImport(uris, hintMimeType)

    private fun enqueueImport(uris: List<Uri>, mime: String?) {
        val files = uris.distinct()
        if (files.isEmpty()) return
        if (app.vaultRecoveryRequired.value) {
            activeTab.value = LibraryTab.VAULT
            showBanner("Recover the Vault before importing. Original files were not changed.")
            return
        }
        if (!imports.offer(VaultImportBatch(files, mime), files.size, importNotices.value.size)) {
            showBanner("Import not queued. Try a smaller batch or finish pending imports first. Originals kept.")
            return
        }
        persistImportStatus()
        activeTab.value = LibraryTab.VAULT
        clearSelection()
        viewModelScope.launch {
            val configured = try {
                vaultRepo.hasConfiguredPin()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                showBanner("Could not read Vault settings. Unlock or set up Vault to import queued files.")
                return@launch
            }
            when {
                vaultRepo.isUnlocked() -> drainImports()
                configured -> showBanner("Unlock Vault to import queued files.")
                else -> showPinSetupModal.value = true
            }
        }
    }

    private fun drainImports() {
        if (importJob != null || !vaultRepo.isUnlocked() || imports.isEmpty) return
        // Assign before starting so fast lock/unlock cannot mistake a cancelling job for an idle queue.
        importJob = viewModelScope.launch(start = CoroutineStart.LAZY) {
            try {
                while (!imports.isEmpty && vaultRepo.isUnlocked()) {
                    vaultOperation.withLock {
                        if (!vaultRepo.isUnlocked()) return@withLock
                        val batch = imports.next() ?: return@withLock
                        runningImport = true
                        cancelRequested = false
                        val total = batch.uris.size
                        vaultBusyMessage.value = "Copying $total file(s)…"
                        try {
                            val outcome = vaultRepo.encryptSharedUrisToVault(batch.uris, batch.mime,
                                onByteProgress = { index, count, bytes, expected ->
                                    val copied = Formatters.formatFileSize(bytes)
                                    val progress = if (expected > 0L) "$copied / ${Formatters.formatFileSize(expected)}" else copied
                                    vaultBusyMessage.value = "Copying $index of $count • $progress"
                                }
                            ) { index, count, phase ->
                                vaultBusyMessage.value = if (phase == "Verifying backup") {
                                    "Verifying backup for $index of $count…"
                                } else "Copying $index of $count…"
                            }
                            runningImport = false
                            finishImport(outcome, total)
                        } catch (cancelled: CancellationException) {
                            runningImport = false
                            val reason = if (cancelRequested) "Copy cancelled." else "Copy interrupted."
                            addImportNotice("$reason Originals were kept. Completed copies remain in Vault.")
                            throw cancelled
                        } catch (_: Exception) {
                            runningImport = false
                            addImportNotice("Copy interrupted. Originals were kept. Check Vault before copying missing files again.")
                        } finally {
                            cancelRequested = false
                            vaultBusyMessage.value = null
                        }
                    }
                }
            } finally {
                importJob = null
                if (kotlinx.coroutines.currentCoroutineContext().isActive || viewModelScope.coroutineContext.isActive) {
                    drainImports()
                }
            }
        }
        importJob?.start()
    }

    private fun finishImport(outcome: SharedEncryptOutcome, total: Int) {
        val imported = outcome.encryptedCount
        val detail = when {
            imported == 0 -> "Could not copy the files. If access expired, pick or share the files again."
            imported < total -> "Copied $imported of $total files. If access expired, pick or share failed files again."
            imported == 1 -> "Copied 1 file to Vault."
            else -> "Copied $imported files to Vault."
        }
        val backup = if (outcome.unprotected > 0) " Check Backup & recovery before removing any originals." else ""
        addImportNotice("$detail Original files kept.$backup")
    }

    private fun addImportNotice(message: String) {
        storeNotices(importNotices.value + VaultImportNotice(UUID.randomUUID().toString(), message))
    }

    fun acknowledgeImportResult(id: String) = storeNotices(importNotices.value.filterNot { it.id == id })

    private fun storeNotices(notices: List<VaultImportNotice>) {
        importNotices.value = notices
        persistImportStatus()
    }

    private fun persistImportStatus() {
        val pending = imports.size + if (runningImport) 1 else 0
        noticePrefs.edit()
            .putString("records", importNotices.value.joinToString("\n") { "${it.id}|${it.message}" })
            .putInt("pending_import_batches", pending)
            .apply()
    }

    fun unlockVault(pin: String, onResult: (Boolean) -> Unit) {
        viewModelScope.launch {
            val ok = vaultRepo.verifyAndUnlock(pin)
            onResult(ok)
            if (ok) drainImports()
        }
    }

    fun changeVaultPin(currentPin: String, newPin: String, confirmedPin: String, onResult: (Boolean) -> Unit) {
        viewModelScope.launch {
            val ok = try {
                vaultRepo.changePin(currentPin, newPin, confirmedPin)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                false
            }
            if (ok) showBanner("Vault PIN updated")
            onResult(ok)
        }
    }

    private var sameDeviceRecoveryJob: Job? = null
    internal fun recoverVaultOnDevice(folder: Uri, pin: String, code: String, onDone: (Int, Int) -> Unit) {
        if (sameDeviceRecoveryJob?.isActive == true) return
        sameDeviceRecoveryJob = viewModelScope.launch {
            try {
                val result = app.recoverVaultOnDevice(folder, pin, code)
                onDone(result?.restored ?: 0, result?.unreadable ?: 0)
            } catch (cancelled: CancellationException) {
                onDone(0, 0)
                throw cancelled
            }
        }
    }

    internal fun openRecoveredVault(restored: Int, unreadable: Int) {
        activeTab.value = LibraryTab.VAULT
        val skipped = if (unreadable > 0) " $unreadable unreadable." else ""
        showBanner("$restored files restored.$skipped Unlock with your new PIN, then re-enable automatic backup.")
    }

    fun lockVault() {
        sameDeviceRecoveryJob?.cancel()
        vaultRepo.lock()
        importJob?.cancel()
        selectedVaultIds.value = emptySet()
    }

    fun toggleVaultSelection(id: String) {
        val current = selectedVaultIds.value
        selectedVaultIds.value = if (id in current) current - id else current + id
    }

    fun selectAllVaultVideos(all: Set<String>) {
        selectedVaultIds.value = if (selectedVaultIds.value == all) emptySet() else all
    }

    fun playVaultVideo(item: VaultVideoEntity) {
        if (!vaultRepo.isUnlocked()) {
            showBanner("Unlock Vault to play encrypted videos")
            return
        }
        val url = vaultRepo.getPlayableStreamUrl(item)
        if (url != null) _events.tryEmit(LibraryOneShotEvent.PlayVaultVideo(url, item.displayName))
        else showBanner("This encrypted video is missing or unreadable on this phone.")
    }

    fun restoreVaultVideos(items: List<VaultVideoEntity>) {
        if (items.isEmpty() || !vaultRepo.isUnlocked() || vaultBusyMessage.value != null) return
        viewModelScope.launch {
            vaultOperation.withLock {
                if (!vaultRepo.isUnlocked()) return@withLock
                val active = items.filterNot { it.id in removed.value }
                if (active.isEmpty()) return@withLock
                vaultBusyMessage.value = "Exporting to Gallery…"
                try {
                    val outcome = vaultRepo.restoreItemsToGallery(active) { index, total, _ ->
                        vaultBusyMessage.value = "Exporting $index of $total…"
                    }
                    val movedToTrash = if (outcome.restoredIds.isNotEmpty()) {
                        updateTrash { it + outcome.restoredIds }.also { refreshLibrary(silent = true) }
                    } else false
                    val count = outcome.restoredIds.size
                    val failed = outcome.failures.size
                    val reasons = outcome.failures.values.distinct().joinToString(" ") { it.message }
                    val message = when {
                        count == 0 -> "No files exported. $reasons"
                        !movedToTrash -> "Exported $count. The encrypted copies were kept in Vault because trash could not be saved."
                        failed > 0 -> "Exported $count. $failed failed. $reasons"
                        else -> "Exported $count file(s) to Gallery. Encrypted copies kept in Vault trash."
                    }
                    addImportNotice(message.trim())
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    addImportNotice("Gallery export interrupted. Encrypted copies kept. Check Gallery before retrying.")
                } finally {
                    vaultBusyMessage.value = null
                }
            }
        }
    }

    fun deleteVaultVideos(items: List<VaultVideoEntity>) {
        if (items.isEmpty() || !vaultRepo.isUnlocked()) return
        viewModelScope.launch {
            if (!vaultRepo.isUnlocked()) return@launch
            val success = updateTrash { current -> current + items.map { it.id } }
            showBanner(if (success) "Moved to Vault trash" else "Could not update Vault trash. Encrypted files were kept.")
        }
    }

    fun deleteSelectedVaultVideos() {
        val ids = selectedVaultIds.value
        val items = uiState.value.vaultVideos.filter { it.id in ids }
        deleteVaultVideos(items)
    }

    suspend fun loadVaultThumb(item: VaultVideoEntity): Bitmap? = vaultRepo.loadDecryptedThumbnail(item)

    suspend fun loadVaultFullPhoto(item: VaultVideoEntity): Bitmap? = vaultRepo.loadDecryptedFullPhoto(item)

    fun removeHistoryItem(uriString: String) {
        val hide = app.playbackHistory.hideWatchHistory(uriString)
        viewModelScope.launch {
            try {
                hide.await()
                historyUndo.value = historyUndo.value + uriString
                historyUndoJob?.cancel()
                historyUndoJob = viewModelScope.launch {
                    delay(8_000)
                    historyUndo.value = emptySet()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                showBanner("Could not hide the history entry. Try again.")
            }
        }
    }

    fun undoHistoryHide() {
        val uris = historyUndo.value
        if (uris.isEmpty()) return
        historyUndoJob?.cancel()
        historyUndo.value = emptySet()
        val restore = app.playbackHistory.unhideWatchHistory(uris)
        viewModelScope.launch {
            try {
                restore.await()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                showBanner("Could not undo the history hide.")
            }
        }
    }

    fun deleteStream(url: String) {
        val removal = app.playbackHistory.forgetStream(url)
        viewModelScope.launch {
            try {
                removal.await()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                showBanner("Could not forget the stream. Try again.")
            }
        }
    }

    fun setLocalSubtitleFolderUri(uri: String) {
        viewModelScope.launch { prefs.setLocalSubtitleFolderUri(uri) }
    }

    fun updateSettings(settings: AppSettings, onResult: (Boolean) -> Unit) {
        viewModelScope.launch {
            val saved = try {
                prefs.saveSettings(settings)
                true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                false
            }
            onResult(saved)
        }
    }

    private fun resolveSelectedPublicVideos(): List<VideoItem> {
        val ids = selectedVideoIds.value
        return rawVideos.value.filter { it.id in ids }
    }

    private data class Quad<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)
    private data class Quint<A, B, C, D, E>(val first: A, val second: B, val third: C, val fourth: D, val fifth: E)
}
