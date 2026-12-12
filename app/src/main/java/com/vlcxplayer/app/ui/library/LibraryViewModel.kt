package com.vlcxplayer.app.ui.library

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
import com.vlcxplayer.app.data.local.SortOrder
import com.vlcxplayer.app.data.local.StreamHistoryEntity
import com.vlcxplayer.app.data.local.VaultVideoEntity
import com.vlcxplayer.app.data.media.Formatters
import com.vlcxplayer.app.data.media.MediaStoreRepository
import com.vlcxplayer.app.data.media.VideoFolder
import com.vlcxplayer.app.data.media.VideoItem
import com.vlcxplayer.app.data.media.VideoRowUiModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

sealed interface LibraryOneShotEvent {
    data class RequestOsDelete(val uris: List<Uri>, val reasonAfterVault: Boolean = false) : LibraryOneShotEvent
    data class ShareVideos(val uris: List<Uri>) : LibraryOneShotEvent
    data class PlayVaultVideo(val streamUrl: String, val title: String) : LibraryOneShotEvent
}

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
    val recentlyWatched: List<PlaybackStateEntity> = emptyList(),
    val streamHistory: List<StreamHistoryEntity> = emptyList(),
    val settings: AppSettings = AppSettings(),
    val autoRefreshBanner: String? = null,
    val selectedVideoIds: Set<Long> = emptySet(),
    val vaultVideos: List<VaultVideoEntity> = emptyList(),
    val selectedVaultIds: Set<String> = emptySet(),
    val isVaultUnlocked: Boolean = false,
    val vaultBusyMessage: String? = null,
    val showPinSetupModal: Boolean = false
)

@OptIn(FlowPreview::class)
class LibraryViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as XPlayerApplication
    private val mediaRepo = MediaStoreRepository(application)
    private val dao = app.database.playbackStateDao()
    private val vaultDao = app.database.vaultDao()
    private val vaultRepo = app.vaultRepository
    private val prefs = app.preferences
    internal val backups = vaultRepo.backups
    private val bin = application.getSharedPreferences("vault_bin", 0)
    private val removed = MutableStateFlow(bin.getStringSet("ids", emptySet()).orEmpty().toSet())
    internal val trash = combine(vaultDao.observeAll(), removed, vaultRepo.unlockState) { items, ids, open ->
        if (open) items.filter { it.id in ids } else emptyList()
    }

    fun disconnectBackup() {
        if (vaultRepo.isUnlocked()) viewModelScope.launch { backups.disconnect() }
    }

    fun manageBackups(folder: Uri?, code: String?, recover: Boolean) {
        if (!vaultRepo.isUnlocked() || backups.progress.value != null) return
        viewModelScope.launch { vaultRepo.manageBackups(folder, code, recover) }
    }

    private fun updateTrash(ids: Set<String>) {
        if (!vaultRepo.isUnlocked()) return
        bin.edit().putStringSet("ids", ids).apply()
        removed.value = ids
        selectedVaultIds.value = emptySet()
    }

    fun undoRemoval(item: VaultVideoEntity) = updateTrash(removed.value - item.id)

    fun eraseRemoved(item: VaultVideoEntity) {
        if (item.id !in removed.value || !vaultRepo.isUnlocked()) return
        viewModelScope.launch {
            vaultRepo.deleteVaultItemsPermanently(listOf(item))
            if (vaultDao.getById(item.id) == null) undoRemoval(item)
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
    private var pendingVideosToEncryptAfterPin: List<VideoItem>? = null
    private var pendingSharedUrisAfterPin: Pair<List<Uri>, String?>? = null

    private val _events = MutableSharedFlow<LibraryOneShotEvent>(extraBufferCapacity = 4)
    val events: SharedFlow<LibraryOneShotEvent> = _events.asSharedFlow()

    private var observerStarted = false
    private var bannerJob: Job? = null

    val uiState: StateFlow<LibraryUiState> = combine(
        combine(rawVideos, isInitialLoading, isRefreshing, selectedFolderId, activeTab) { vids, initLoad, refreshing, folderId, tab ->
            Quint(vids, initLoad, refreshing, folderId, tab)
        },
        combine(searchQuery, isSearchActive, autoRefreshBanner, selectedVideoIds) { q, open, banner, selIds ->
            Quad(q, open, banner, selIds)
        },
        combine(dao.observeAllStates(), dao.observeRecentlyWatched(), dao.observeStreams(), prefs.settings) { statesList, recent, streams, settings ->
            Quad(statesList, recent, streams, settings)
        },
        combine(combine(vaultDao.observeAll(), removed) { all, ids -> all.filterNot { it.id in ids } }, selectedVaultIds, isVaultUnlocked, vaultBusyMessage, showPinSetupModal) { vList, vSel, unlocked, busy, pinModal ->
            Quint(vList, vSel, unlocked, busy, pinModal)
        }
    ) { core, uiFlags, persisted, vaultState ->
        val vids = core.first
        val initLoad = core.second
        val refreshing = core.third
        val folderId = core.fourth
        val tab = core.fifth

        val query = uiFlags.first
        val searchOpen = uiFlags.second
        val banner = uiFlags.third
        val selVidIds = uiFlags.fourth

        val statesMap = persisted.first.associateBy { it.uriString }
        val recent = persisted.second
        val streams = persisted.third
        val settings = persisted.fourth

        val sorted = sortVideos(vids, settings.sortOrder)
        val filtered = if (query.isBlank()) {
            sorted
        } else {
            val q = query.trim().lowercase()
            sorted.filter {
                it.displayName.lowercase().contains(q) ||
                    it.title.lowercase().contains(q) ||
                    it.folderName.lowercase().contains(q)
            }
        }

        val rowModels = filtered.map { video ->
            val st = statesMap[video.uri.toString()]
            val total = if (video.durationMs > 0L) video.durationMs else (st?.durationMs ?: 0L)
            val progress = if (st != null && total > 0L) {
                (st.positionMs.toFloat() / total.toFloat()).coerceIn(0f, 1f)
            } else 0f

            VideoRowUiModel(
                video = video,
                durationText = Formatters.formatDuration(video.durationMs),
                sizeText = Formatters.formatFileSize(video.sizeBytes),
                dimensionsText = if (video.width > 0 && video.height > 0) "${video.width}×${video.height}" else "",
                resolutionBadge = video.resolutionBadge,
                progress = progress,
                hasSubtitle = st?.externalSubtitlePath != null && st.externalSubtitlePath != "track:-1",
                hasResume = st != null && st.positionMs > 5_000L
            )
        }

        val folders = rowModels.groupBy { it.video.bucketId }
            .map { (bucketId, rows) ->
                val totalBytes = rows.sumOf { it.video.sizeBytes }
                val unwatched = rows.count { !it.hasResume }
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

        LibraryUiState(
            isInitialLoading = initLoad,
            isRefreshing = refreshing,
            videos = rowModels,
            folders = folders,
            selectedFolder = selectedFolder,
            activeTab = tab,
            searchQuery = query,
            isSearchActive = searchOpen,
            recentlyWatched = recent,
            streamHistory = streams,
            settings = settings,
            autoRefreshBanner = banner,
            selectedVideoIds = selVidIds,
            vaultVideos = if (vaultState.third) vaultState.first else emptyList(),
            selectedVaultIds = if (vaultState.third) vaultState.second else emptySet(),
            isVaultUnlocked = vaultState.third,
            vaultBusyMessage = vaultState.fourth,
            showPinSetupModal = vaultState.fifth
        )
    }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), LibraryUiState())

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

    fun refreshLibrary(silent: Boolean = false, fromObserver: Boolean = false) {
        viewModelScope.launch {
            if (!silent && !isInitialLoading.value) {
                isRefreshing.value = true
            }
            val oldIds = rawVideos.value.map { it.id }.toSet()
            val updated = mediaRepo.loadAllVideos()
            val addedCount = if (oldIds.isNotEmpty()) updated.count { it.id !in oldIds } else 0

            rawVideos.value = updated
            isInitialLoading.value = false
            isRefreshing.value = false

            // Prune stale selections if files were deleted
            val validIds = updated.map { it.id }.toSet()
            if (selectedVideoIds.value.isNotEmpty()) {
                selectedVideoIds.value = selectedVideoIds.value.intersect(validIds)
            }

            if (fromObserver && addedCount > 0) {
                showBanner(if (addedCount == 1) "1 new video found" else "$addedCount new videos found")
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
    }

    fun setSearchActive(active: Boolean) {
        isSearchActive.value = active
        if (!active) searchQuery.value = ""
    }

    fun setSearchQuery(query: String) {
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
        val visible = uiState.value.selectedFolder?.videos ?: uiState.value.videos
        val allIds = visible.map { it.video.id }.toSet()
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
        _events.tryEmit(LibraryOneShotEvent.RequestOsDelete(videos.map { it.uri }, reasonAfterVault = false))
    }

    fun requestDeleteSelectedVideos() {
        val selected = resolveSelectedPublicVideos()
        requestDeleteVideos(selected)
    }

    fun onOsDeleteCompleted(deletedUris: List<Uri>, wasAfterVault: Boolean) {
        clearSelection()
        viewModelScope.launch(Dispatchers.IO) {
            deletedUris.forEach { uri ->
                runCatching { dao.deleteState(uri.toString()) }
            }
        }
        refreshLibrary(silent = true)
        if (wasAfterVault) {
            showBanner("Encrypted & hidden in Vault")
        } else if (deletedUris.isNotEmpty()) {
            showBanner(if (deletedUris.size == 1) "Deleted 1 video" else "Deleted ${deletedUris.size} videos")
        }
    }

    // ---- Encrypted Vault (Gallery Vault) ----

    fun requestEncryptVideos(videos: List<VideoItem>) {
        if (videos.isEmpty()) return
        if (!uiState.value.settings.isVaultPinConfigured) {
            pendingVideosToEncryptAfterPin = videos
            showPinSetupModal.value = true
            return
        }
        if (!vaultRepo.isUnlocked()) {
            pendingVideosToEncryptAfterPin = videos
            activeTab.value = LibraryTab.VAULT
            clearSelection()
            showBanner("Unlock to import selected videos")
            return
        }
        runEncryptVideos(videos)
    }

    fun requestEncryptSelectedVideos() {
        val selected = resolveSelectedPublicVideos()
        requestEncryptVideos(selected)
    }

    fun dismissPinSetupModal() {
        pendingVideosToEncryptAfterPin = null
        pendingSharedUrisAfterPin = null
        showPinSetupModal.value = false
    }

    fun setupVaultPin(pin: String, onDone: (Boolean) -> Unit) {
        viewModelScope.launch {
            val ok = vaultRepo.setupNewPin(pin)
            showPinSetupModal.value = false
            onDone(ok)
            if (ok) {
                val pendingVids = pendingVideosToEncryptAfterPin
                val pendingShared = pendingSharedUrisAfterPin
                pendingVideosToEncryptAfterPin = null
                pendingSharedUrisAfterPin = null
                when {
                    !pendingVids.isNullOrEmpty() -> runEncryptVideos(pendingVids)
                    pendingShared != null -> runEncryptSharedUris(pendingShared.first, pendingShared.second)
                    else -> showBanner("Vault PIN set & unlocked")
                }
            }
        }
    }

    /**
     * Handles pictures or videos shared from outside apps (Gallery, Google Photos, Chrome, etc.)
     * or imported directly from the Vault "+ Import" button.
     */
    fun handleSharedMediaToVault(uris: List<Uri>, hintMimeType: String? = null) {
        if (uris.isEmpty()) return
        activeTab.value = LibraryTab.VAULT
        // Shares can arrive before the first UI settings emission.
        viewModelScope.launch {
            if (prefs.settings.first().isVaultPinConfigured) {
                if (vaultRepo.isUnlocked()) runEncryptSharedUris(uris, hintMimeType)
                else {
                    pendingSharedUrisAfterPin = uris to hintMimeType
                    showBanner("Unlock to import shared files")
                }
            } else {
                pendingSharedUrisAfterPin = uris to hintMimeType
                showPinSetupModal.value = true
            }
        }
    }

    private fun runEncryptSharedUris(uris: List<Uri>, hintMimeType: String?) {
        viewModelScope.launch {
            vaultBusyMessage.value = "Encrypting 1 of ${uris.size}..."
            val outcome = vaultRepo.encryptSharedUrisToVault(uris, hintMimeType) { idx, total, name ->
                vaultBusyMessage.value = "Encrypting $idx/$total: $name"
            }
            vaultBusyMessage.value = null

            finishImport(outcome, uris.size)
        }
    }

    private fun finishImport(outcome: com.vlcxplayer.app.data.vault.SharedEncryptOutcome, total: Int) {
        val failed = total - outcome.encryptedCount
        when {
            outcome.encryptedCount == 0 -> showBanner("Import failed. Originals kept.")
            outcome.unprotected > 0 || failed > 0 -> {
                activeTab.value = LibraryTab.VAULT
                backups.message.value = "Imported ${outcome.encryptedCount} of $total. Originals kept. " +
                    "Open Backup & recovery to protect the vault before removing originals."
                showBanner("Originals kept. Check Vault backup.")
            }
            outcome.deletableMediaStoreUris.isNotEmpty() ->
                _events.tryEmit(LibraryOneShotEvent.RequestOsDelete(outcome.deletableMediaStoreUris, reasonAfterVault = true))
            else -> showBanner("Backup verified. Original files kept.")
        }
    }

    fun unlockVault(pin: String, onResult: (Boolean) -> Unit) {
        viewModelScope.launch {
            val ok = vaultRepo.verifyAndUnlock(pin)
            onResult(ok)
            if (ok) {
                val pending = pendingSharedUrisAfterPin
                val videos = pendingVideosToEncryptAfterPin
                pendingSharedUrisAfterPin = null
                pendingVideosToEncryptAfterPin = null
                if (pending != null) runEncryptSharedUris(pending.first, pending.second)
                else if (videos != null) runEncryptVideos(videos)
            }
        }
    }

    fun changeVaultPin(currentPin: String, newPin: String, onResult: (Boolean) -> Unit) {
        viewModelScope.launch {
            val ok = vaultRepo.changePin(currentPin, newPin)
            if (ok) showBanner("Vault PIN updated")
            onResult(ok)
        }
    }

    fun lockVault() {
        vaultRepo.lock()
        selectedVaultIds.value = emptySet()
    }

    private fun runEncryptVideos(videos: List<VideoItem>) {
        viewModelScope.launch {
            vaultBusyMessage.value = "Encrypting 1 of ${videos.size}..."
            val outcome = vaultRepo.encryptVideosToVault(videos) { idx, total, name ->
                vaultBusyMessage.value = "Encrypting $idx/$total: $name"
            }
            vaultBusyMessage.value = null
            clearSelection()

            finishImport(outcome, videos.size)
        }
    }

    fun toggleVaultSelection(id: String) {
        val current = selectedVaultIds.value
        selectedVaultIds.value = if (id in current) current - id else current + id
    }

    fun selectAllVaultVideos(all: Set<String>) {
        selectedVaultIds.value = if (selectedVaultIds.value == all) emptySet() else all
    }

    fun playVaultVideo(item: VaultVideoEntity) {
        val url = vaultRepo.getPlayableStreamUrl(item)
        if (url != null) {
            _events.tryEmit(LibraryOneShotEvent.PlayVaultVideo(url, item.displayName))
        } else {
            showBanner("Unlock Vault to play encrypted videos")
        }
    }

    fun restoreVaultVideos(items: List<VaultVideoEntity>) {
        if (items.isEmpty()) return
        viewModelScope.launch {
            vaultBusyMessage.value = "Unhiding 1 of ${items.size}..."
            val restored = vaultRepo.restoreItemsToGallery(items) { idx, total, name ->
                vaultBusyMessage.value = "Unhiding $idx/$total: $name"
            }
            val count = restored.size
            updateTrash(removed.value + restored)
            vaultBusyMessage.value = null
            selectedVaultIds.value = emptySet()
            refreshLibrary(silent = true)
            showBanner(if (count == 1) "Restored 1 file back to your Gallery" else "Restored $count files back to your Gallery")
        }
    }

    fun restoreSelectedVaultVideos() {
        val ids = selectedVaultIds.value
        val items = uiState.value.vaultVideos.filter { it.id in ids }
        restoreVaultVideos(items)
    }

    fun deleteVaultVideos(items: List<VaultVideoEntity>) {
        if (items.isEmpty() || !vaultRepo.isUnlocked()) return
        updateTrash(removed.value + items.map { it.id })
        showBanner("Moved to vault trash")
    }

    fun deleteSelectedVaultVideos() {
        val ids = selectedVaultIds.value
        val items = uiState.value.vaultVideos.filter { it.id in ids }
        deleteVaultVideos(items)
    }

    suspend fun loadVaultThumb(item: VaultVideoEntity): Bitmap? = vaultRepo.loadDecryptedThumbnail(item)

    suspend fun loadVaultFullPhoto(item: VaultVideoEntity): Bitmap? = vaultRepo.loadDecryptedFullPhoto(item)

    fun removeHistoryItem(uriString: String) {
        viewModelScope.launch { dao.deleteState(uriString) }
    }

    fun saveStream(url: String, title: String) {
        val cleanUrl = url.trim()
        if (cleanUrl.isBlank()) return
        viewModelScope.launch {
            dao.upsertStream(
                StreamHistoryEntity(
                    url = cleanUrl,
                    title = title.trim().ifBlank { cleanUrl.substringAfterLast('/').ifBlank { cleanUrl } },
                    addedAt = System.currentTimeMillis()
                )
            )
        }
    }

    fun deleteStream(url: String) {
        viewModelScope.launch { dao.deleteStream(url) }
    }

    fun setLocalSubtitleFolderUri(uri: String) {
        viewModelScope.launch { prefs.setLocalSubtitleFolderUri(uri) }
    }

    fun updateSettings(
        oledDarkMode: Boolean,
        paletteId: String,
        autoMatchLocalSubs: Boolean,
        language: String,
        openSubtitlesKey: String,
        subDlKey: String,
        autoSync: Boolean,
        hwAccel: Boolean
    ) {
        viewModelScope.launch {
            prefs.setAppearance(oledDarkMode, paletteId)
            prefs.setAutoMatchLocalSubtitles(autoMatchLocalSubs)
            prefs.setSubtitleLanguage(language)
            prefs.setOpenSubtitlesApiKey(openSubtitlesKey)
            prefs.setSubDlApiKey(subDlKey)
            prefs.setAutoSyncOnDownload(autoSync)
            prefs.setHardwareAcceleration(hwAccel)
        }
    }

    private fun resolveSelectedPublicVideos(): List<VideoItem> {
        val ids = selectedVideoIds.value
        return rawVideos.value.filter { it.id in ids }
    }

    private fun sortVideos(list: List<VideoItem>, order: SortOrder): List<VideoItem> = when (order) {
        SortOrder.DATE_DESC -> list.sortedByDescending { it.dateAddedSec }
        SortOrder.NAME_ASC -> list.sortedBy { it.displayName.lowercase() }
        SortOrder.SIZE_DESC -> list.sortedByDescending { it.sizeBytes }
        SortOrder.DURATION_DESC -> list.sortedByDescending { it.durationMs }
    }

    private data class Quad<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)
    private data class Quint<A, B, C, D, E>(val first: A, val second: B, val third: C, val fourth: D, val fifth: E)
}
