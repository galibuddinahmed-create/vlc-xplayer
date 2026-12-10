package com.vlcxplayer.app.ui.library

import android.app.Application
import androidx.compose.runtime.Immutable
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.vlcxplayer.app.XPlayerApplication
import com.vlcxplayer.app.data.local.AppSettings
import com.vlcxplayer.app.data.local.LibraryTab
import com.vlcxplayer.app.data.local.PlaybackStateEntity
import com.vlcxplayer.app.data.local.SortOrder
import com.vlcxplayer.app.data.local.StreamHistoryEntity
import com.vlcxplayer.app.data.media.Formatters
import com.vlcxplayer.app.data.media.MediaStoreRepository
import com.vlcxplayer.app.data.media.VideoFolder
import com.vlcxplayer.app.data.media.VideoItem
import com.vlcxplayer.app.data.media.VideoRowUiModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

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
    val autoRefreshBanner: String? = null
)

@OptIn(FlowPreview::class)
class LibraryViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as XPlayerApplication
    private val mediaRepo = MediaStoreRepository(application)
    private val dao = app.database.playbackStateDao()
    private val prefs = app.preferences

    private val rawVideos = MutableStateFlow<List<VideoItem>>(emptyList())
    private val isInitialLoading = MutableStateFlow(true)
    private val isRefreshing = MutableStateFlow(false)
    private val selectedFolderId = MutableStateFlow<String?>(null)
    private val activeTab = MutableStateFlow(LibraryTab.FOLDERS)
    private val searchQuery = MutableStateFlow("")
    private val isSearchActive = MutableStateFlow(false)
    private val autoRefreshBanner = MutableStateFlow<String?>(null)

    private var observerStarted = false
    private var bannerJob: Job? = null

    val uiState: StateFlow<LibraryUiState> = combine(
        combine(rawVideos, isInitialLoading, isRefreshing, selectedFolderId, activeTab) { vids, initLoad, refreshing, folderId, tab ->
            Quint(vids, initLoad, refreshing, folderId, tab)
        },
        combine(searchQuery, isSearchActive, autoRefreshBanner) { q, open, banner ->
            Triple(q, open, banner)
        },
        combine(dao.observeAllStates(), dao.observeRecentlyWatched(), dao.observeStreams(), prefs.settings) { statesList, recent, streams, settings ->
            Quad(statesList, recent, streams, settings)
        }
    ) { core, uiFlags, persisted ->
        val vids = core.first
        val initLoad = core.second
        val refreshing = core.third
        val folderId = core.fourth
        val tab = core.fifth

        val query = uiFlags.first
        val searchOpen = uiFlags.second
        val banner = uiFlags.third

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
                hasSubtitle = st?.externalSubtitlePath != null,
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
            autoRefreshBanner = banner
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

            if (fromObserver && addedCount > 0) {
                showAutoRefreshBanner(
                    if (addedCount == 1) "1 new video found" else "$addedCount new videos found"
                )
            }
        }
    }

    private fun showAutoRefreshBanner(text: String) {
        bannerJob?.cancel()
        autoRefreshBanner.value = text
        bannerJob = viewModelScope.launch {
            delay(3_000L)
            autoRefreshBanner.value = null
        }
    }

    fun selectTab(tab: LibraryTab) {
        activeTab.value = tab
        if (tab != LibraryTab.FOLDERS) {
            selectedFolderId.value = null
        }
    }

    fun openFolder(folder: VideoFolder) {
        selectedFolderId.value = folder.bucketId
    }

    fun closeFolder() {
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

    fun removeHistoryItem(uriString: String) {
        viewModelScope.launch {
            dao.deleteState(uriString)
        }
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
        autoMatchLocalSubs: Boolean,
        language: String,
        openSubtitlesKey: String,
        subDlKey: String,
        autoSync: Boolean,
        hwAccel: Boolean
    ) {
        viewModelScope.launch {
            prefs.setOledDarkMode(oledDarkMode)
            prefs.setAutoMatchLocalSubtitles(autoMatchLocalSubs)
            prefs.setSubtitleLanguage(language)
            prefs.setOpenSubtitlesApiKey(openSubtitlesKey)
            prefs.setSubDlApiKey(subDlKey)
            prefs.setAutoSyncOnDownload(autoSync)
            prefs.setHardwareAcceleration(hwAccel)
        }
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
