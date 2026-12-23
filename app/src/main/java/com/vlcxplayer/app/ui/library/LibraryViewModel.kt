package com.vlcxplayer.app.ui.library

import android.app.Application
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
import com.vlcxplayer.app.data.media.Formatters
import com.vlcxplayer.app.data.media.MediaStoreRepository
import com.vlcxplayer.app.data.media.VideoFolder
import com.vlcxplayer.app.data.media.VideoItem
import com.vlcxplayer.app.data.media.VideoRowUiModel
import kotlinx.coroutines.CancellationException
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
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

sealed interface LibraryOneShotEvent {
    data class RequestOsDelete(val videos: List<VideoItem>) : LibraryOneShotEvent
    data class ShareVideos(val uris: List<Uri>) : LibraryOneShotEvent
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
    val isSearchFiltering: Boolean = false,
    val recentlyWatched: List<PlaybackStateEntity> = emptyList(),
    val continueWatching: List<PlaybackStateEntity> = emptyList(),
    val canUndoWatchHistoryHide: Boolean = false,
    val streamHistory: List<StreamHistoryEntity> = emptyList(),
    val settings: AppSettings = AppSettings(),
    val autoRefreshBanner: String? = null,
    val selectedVideoIds: Set<Long> = emptySet(),
    val usingSeparatePublicStorage: Boolean = false,
)

@OptIn(FlowPreview::class, ExperimentalCoroutinesApi::class)
class LibraryViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as XPlayerApplication
    private val mediaRepo = MediaStoreRepository(application)
    private val dao = app.database.playbackStateDao()
    private val prefs = app.preferences
    private val preferencesFlow = app.monitorStorageReads(prefs.settings, StorageArea.SETTINGS)
    private fun <T> watchedStorage(flow: Flow<T>): Flow<T> = app.monitorStorageReads(flow, StorageArea.DATABASE)
    private val rawVideos = MutableStateFlow<List<VideoItem>>(emptyList())
    private val refreshController = LibraryRefreshController(viewModelScope)
    internal val backupHolder = PortableBackupHolder(app, viewModelScope)
    private val isInitialLoading get() = refreshController.isInitialLoading
    private val isRefreshing get() = refreshController.isRefreshing
    private val selectedFolderId = MutableStateFlow<String?>(null)
    private val activeTab = MutableStateFlow(LibraryTab.FOLDERS)
    private val searchQuery = MutableStateFlow("")
    private val isSearchActive = MutableStateFlow(false)
    private val autoRefreshBanner = MutableStateFlow<String?>(null)

    private val selectedVideoIds = MutableStateFlow<Set<Long>>(emptySet())
    private val _events = MutableSharedFlow<LibraryOneShotEvent>(extraBufferCapacity = 4)
    val events: SharedFlow<LibraryOneShotEvent> = _events.asSharedFlow()

    private var observerStarted = false
    private var bannerJob: Job? = null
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
    }.flowOn(Dispatchers.Default)

    val uiState: StateFlow<LibraryUiState> = combine(
        combine(mediaProjection, isInitialLoading, isRefreshing, activeTab) { projection, initLoad, refreshing, tab ->
            Quad(projection, initLoad, refreshing, tab)
        },
        combine(searchQuery, isSearchActive, autoRefreshBanner, selectedVideoIds, historyUndo) { q, open, banner, selIds, undo ->
            Quint(q, open, banner, selIds, undo)
        },
        combine(watchedStorage(dao.observeRecentlyWatched()), watchedStorage(dao.observeStreams()), preferencesFlow, watchedStorage(dao.observeResumable())) { recent, streams, settings, resume ->
            Quad(recent, streams, settings, resume)
        }
    ) { core, flags, persisted ->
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
            usingSeparatePublicStorage = app.usingSeparatePublicStorage,
        )
    }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), LibraryUiState())

    fun startAutoRefreshObserver() {
        if (observerStarted) return
        observerStarted = true
        viewModelScope.launch {
            try {
                mediaRepo.observeVideoChanges()
                    .debounce(650L)
                    .collect {
                        refreshLibrary(silent = true, fromObserver = true)
                    }
            } finally {
                observerStarted = false
            }
        }
    }

    fun onVideoPermissionRevoked() {
        libraryAccess = false
        refreshController.cancelAndReset()
        rawVideos.value = emptyList()
        selectedFolderId.value = null
        selectedVideoIds.value = emptySet()
    }

    fun refreshLibrary(silent: Boolean = false, fromObserver: Boolean = false) {
        if (fromObserver && !libraryAccess) return
        if (!fromObserver) libraryAccess = true
        val notifyOnError = !silent || isRefreshing.value
        refreshController.refresh(
            silent = silent,
            work = {
                val oldIds = rawVideos.value.map { it.id }.toSet()
                val updated = mediaRepo.loadAllVideos()
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                val validIds = updated.map { it.id }.toSet()
                rawVideos.value = updated
                val currentFolder = selectedFolderId.value
                if (currentFolder != null && updated.none { it.bucketId == currentFolder }) {
                    selectedFolderId.value = null
                }
                selectedVideoIds.value = selectedVideoIds.value.intersect(validIds)
                val added = if (oldIds.isEmpty()) 0 else validIds.count { it !in oldIds }
                if (fromObserver && added > 0) {
                    showBanner(if (added == 1) "1 new video found" else "$added new videos found")
                }
            },
            onError = {
                if (notifyOnError) showBanner("Could not refresh videos. Try again.")
            }
        )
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
            prefs.toggleGridView()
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
            listOf(app.playbackHistory.hideWatchHistory(deleted.map(Uri::toString)))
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
