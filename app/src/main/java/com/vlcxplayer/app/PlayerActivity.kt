package com.vlcxplayer.app

import android.app.PictureInPictureParams
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.util.Rational
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import com.vlcxplayer.app.data.local.AppSettings
import com.vlcxplayer.app.data.local.PlaybackStateEntity
import com.vlcxplayer.app.data.subtitle.LocalSubtitleCandidate
import com.vlcxplayer.app.data.subtitle.LocalSubtitleMatcher
import com.vlcxplayer.app.data.subtitle.MediaFilenameParser
import com.vlcxplayer.app.data.subtitle.OnlineSubtitleCandidate
import com.vlcxplayer.app.data.subtitle.OnlineSubtitleRepository
import com.vlcxplayer.app.data.subtitle.SrtParser
import com.vlcxplayer.app.data.subtitle.SubtitleAutoCalibrator
import com.vlcxplayer.app.data.subtitle.SubtitleCue
import com.vlcxplayer.app.data.subtitle.TitleMatch
import com.vlcxplayer.app.player.ActiveSheet
import com.vlcxplayer.app.player.AspectMode
import com.vlcxplayer.app.player.PlayerUiState
import com.vlcxplayer.app.player.SubtitleToolState
import com.vlcxplayer.app.player.VlcPlayerController
import com.vlcxplayer.app.ui.player.PlayerScreen
import com.vlcxplayer.app.ui.theme.VlcXPlayerTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class PlayerActivity : ComponentActivity() {

    companion object {
        const val EXTRA_TITLE = "extra_title"
        const val EXTRA_PLAYLIST_URIS = "extra_playlist_uris"
        const val EXTRA_PLAYLIST_TITLES = "extra_playlist_titles"
        const val EXTRA_START_INDEX = "extra_start_index"
        const val EXTRA_IS_VAULT_VIDEO = "extra_is_vault_video"
    }

    private lateinit var app: XPlayerApplication
    private lateinit var subtitleRepo: OnlineSubtitleRepository
    private lateinit var vlcController: VlcPlayerController
    private lateinit var audioManager: AudioManager

    private val uiState = MutableStateFlow(PlayerUiState())
    private var appSettings = AppSettings()

    private var playlistUris: List<String> = emptyList()
    private var playlistTitles: List<String> = emptyList()
    private var currentIndex: Int = 0
    private var isVaultSession: Boolean = false
    private var pickingSubtitle = false
    private var currentBrightness: Float = 0.6f
    private var virtualVolumePercent: Int = 100

    private var hideControlsJob: Job? = null
    private var toastJob: Job? = null
    private var sleepTimerJob: Job? = null
    private var saveProgressJob: Job? = null
    private var trackChoice: String? = null
    private var searchJob: Job? = null
    private var subtitleJob: Job? = null
    private var mediaRevision = 0L
    private var subtitleRevision = 0L
    private var searchRevision = 0L

    private fun beginSubtitleChange(): Long {
        subtitleJob?.cancel()
        subtitleRevision++
        uiState.update { it.copy(subtitleTool = it.subtitleTool.copy(
            isDownloading = false, isCalibrating = false, errorMessage = null, statusMessage = null
        )) }
        return subtitleRevision
    }

    private fun attachChecked(file: File): Boolean {
        if (vlcController.attachExternalSubtitle(file)) {
            trackChoice = null
            return true
        }
        uiState.update { it.copy(subtitleTool = it.subtitleTool.copy(
            isDownloading = false, isCalibrating = false, statusMessage = null,
            errorMessage = "VLC could not attach this subtitle."
        )) }
        showToast("VLC could not attach this subtitle")
        return false
    }

    private var localSubScanJob: Job? = null

    private val pickSubtitleLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        pickingSubtitle = false
        if (uri != null) {
            importLocalSubtitleUri(uri)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        hideSystemBars()

        app = application as XPlayerApplication
        subtitleRepo = OnlineSubtitleRepository(this)
        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        syncInitialVolume()

        vlcController = VlcPlayerController(
            context = this,
            onPositionUpdated = { pos, dur ->
                uiState.update {
                    it.copy(
                        positionMs = pos,
                        durationMs = if (dur > 0L) dur else it.durationMs
                    )
                }
            },
            onPlaybackStateChanged = { playing, buffering ->
                uiState.update {
                    it.copy(
                        isPlaying = playing,
                        isBuffering = buffering,
                        errorMessage = if (playing) null else it.errorMessage,
                        // Always keep controls visible when paused or buffering so user never gets stuck!
                        controlsVisible = if (!playing || buffering) true else it.controlsVisible
                    )
                }
                if (playing && !buffering) {
                    scheduleAutoHideControls()
                } else {
                    hideControlsJob?.cancel()
                }
            },
            onTracksOrMetadataChanged = { refreshTracksAndMetadata() },
            onPlaybackEnded = { handlePlaybackEnded() },
            onError = { msg ->
                hideControlsJob?.cancel()
                uiState.update {
                    it.copy(
                        isPlaying = false,
                        isBuffering = false,
                        controlsVisible = true,
                        errorMessage = msg
                    )
                }
            }
        )

        parseIntentPlaylist(intent)

        lifecycleScope.launch {
            appSettings = app.preferences.settings.first()
            uiState.update {
                it.copy(
                    oledDarkMode = appSettings.oledDarkMode,
                    paletteId = appSettings.paletteId,
                    hwDecodingEnabled = appSettings.hardwareAcceleration,
                    subtitleTool = it.subtitleTool.copy(languageIso3 = appSettings.subtitleLanguage)
                )
            }
            loadCurrentPlaylistItem()
        }

        startPeriodicProgressSaver()

        setContent {
            val state by uiState.collectAsState()
            VlcXPlayerTheme(oledDarkMode = state.oledDarkMode, paletteId = state.paletteId) {
                PlayerScreen(
                    state = state,
                    onAttachVlcLayout = { layout -> vlcController.attachVideoLayout(layout) },
                    onBack = { finish() },
                    onRetry = { reloadWithCurrentPosition(uiState.value.hwDecodingEnabled) },
                    onToggleControls = { toggleControlsVisibility() },
                    onTogglePlayPause = {
                        vlcController.togglePlayPause()
                        if (vlcController.isPlaying) scheduleAutoHideControls() else hideControlsJob?.cancel()
                    },
                    onSeekTo = { ms ->
                        vlcController.seekTo(ms)
                        scheduleAutoHideControls()
                    },
                    onSeekBy = { delta ->
                        vlcController.seekBy(delta)
                    },
                    onPrevious = { playIndex(currentIndex - 1) },
                    onNext = { playIndex(currentIndex + 1) },
                    onToggleLock = {
                        val nextLocked = !uiState.value.isLocked
                        uiState.update { it.copy(isLocked = nextLocked, controlsVisible = true) }
                        showToast(if (nextLocked) "Screen Locked" else "Screen Unlocked")
                        scheduleAutoHideControls()
                    },
                    onCycleAspectMode = {
                        val modes = AspectMode.entries
                        val next = modes[(modes.indexOf(uiState.value.aspectMode) + 1) % modes.size]
                        applyAspectMode(next)
                    },
                    onToggleOrientation = { toggleScreenOrientation() },
                    onEnterPip = { enterPipIfSupported() },
                    onOpenSheet = { sheet -> openSheet(sheet) },
                    onBrightnessDrag = { delta -> adjustBrightness(delta) },
                    onVolumeDrag = { delta -> adjustVolume(delta) },
                    onSelectSubtitleTrack = { id ->
                        beginSubtitleChange()
                        vlcController.setSubtitleTrack(id)
                        trackChoice = "track:$id"
                        uiState.update { it.copy(currentSubtitleTrackId = id, subtitleTool = it.subtitleTool.copy(
                            activeLocalUri = null, activeExternalSrtPath = null, activeExternalSrtName = null, activeSrtCues = emptyList(),
                            activeSubtitleFpsHint = null
                        )) }
                        savePlaybackStateNow()
                    },
                    onSelectLocalSubtitle = { candidate -> attachLocalSubtitleCandidate(candidate, autoMatched = false) },
                    onPickLocalSubtitleFile = {
                        pickingSubtitle = true
                        pickSubtitleLauncher.launch(arrayOf("*/*"))
                    },
                    onSubQueryChange = { q ->
                        searchRevision++
                        searchJob?.cancel()
                        uiState.update { it.copy(subtitleTool = it.subtitleTool.copy(query = q, candidates = emptyList(), titleMatches = emptyList(), isSearching = false, statusMessage = null)) }
                    },
                    onSubSeasonChange = { s ->
                        searchRevision++
                        searchJob?.cancel()
                        uiState.update { it.copy(subtitleTool = it.subtitleTool.copy(seasonInput = s, candidates = emptyList(), titleMatches = emptyList(), isSearching = false, statusMessage = null)) }
                    },
                    onSubEpisodeChange = { e ->
                        searchRevision++
                        searchJob?.cancel()
                        uiState.update { it.copy(subtitleTool = it.subtitleTool.copy(episodeInput = e, candidates = emptyList(), titleMatches = emptyList(), isSearching = false, statusMessage = null)) }
                    },
                    onSubLanguageChange = { lang ->
                        searchRevision++
                        searchJob?.cancel()
                        uiState.update { it.copy(subtitleTool = it.subtitleTool.copy(languageIso3 = lang, candidates = emptyList(), titleMatches = emptyList(), isSearching = false, statusMessage = null)) }
                        lifecycleScope.launch { app.preferences.setSubtitleLanguage(lang) }
                    },
                    onSearchSubtitlesOnline = { forcedTitle -> runOnlineSubtitleSearch(forcedTitle) },
                    onDownloadAndAttachSubtitle = { cand -> downloadAndApplySubtitle(cand) },
                    onRunAutoCalibration = { runAutoCalibrationNow() },
                    onAdjustSubDelayBy = { delta -> adjustSubtitleDelay(delta) },
                    onResetSubDelay = { setSubtitleDelay(0L) },
                    onHearAndSyncCue = { cue -> applyHearAndSync(cue) },
                    onBakeDelayIntoSrt = { bakeCurrentDelayIntoSrt() },
                    onSelectAudioTrack = { id ->
                        vlcController.setAudioTrack(id)
                        uiState.update { it.copy(currentAudioTrackId = id) }
                    },
                    onAdjustAudioDelayBy = { delta ->
                        val next = uiState.value.audioDelayMs + delta
                        vlcController.setAudioDelayMs(next)
                        uiState.update { it.copy(audioDelayMs = next) }
                    },
                    onSelectSpeed = { spd ->
                        vlcController.setPlaybackSpeed(spd)
                        uiState.update { it.copy(playbackSpeed = spd, activeSheet = ActiveSheet.NONE) }
                        showToast("Speed ${spd}x")
                    },
                    onSelectAspectMode = { mode -> applyAspectMode(mode) },
                    onSetSleepTimerMinutes = { mins -> setSleepTimer(mins) },
                    onToggleHwDecoding = { enabled ->
                        uiState.update { it.copy(hwDecodingEnabled = enabled, errorMessage = null) }
                        lifecycleScope.launch { app.preferences.setHardwareAcceleration(enabled) }
                        reloadWithCurrentPosition(enabled)
                    }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        parseIntentPlaylist(intent)
        lifecycleScope.launch { loadCurrentPlaylistItem() }
    }

    override fun onStart() {
        super.onStart()
        vlcController.startVideoOutput()
    }

    override fun onResume() {
        super.onResume()
        hideSystemBars()
        vlcController.refreshVideoOutput()
    }

    override fun onPause() {
        super.onPause()
        savePlaybackStateNow()
        if (!isInPictureInPictureMode) {
            vlcController.pause()
        }
    }

    override fun onStop() {
        vlcController.pause()
        vlcController.stopVideoOutput()
        super.onStop()
        if (isVaultSession && !isChangingConfigurations && !isFinishing && !pickingSubtitle) {
            app.vaultRepository.lock()
            finish()
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (!isVaultSession && !isFinishing && !isDestroyed && vlcController.isPlaying) {
            enterPipIfSupported()
        }
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        uiState.update { it.copy(isInPipMode = isInPictureInPictureMode) }
        if (::vlcController.isInitialized) vlcController.refreshVideoOutput()
    }

    override fun onDestroy() {
        savePlaybackStateNow()
        saveProgressJob?.cancel()
        sleepTimerJob?.cancel()
        localSubScanJob?.cancel()
        hideControlsJob?.cancel()
        vlcController.release()
        super.onDestroy()
    }

    private fun parseIntentPlaylist(intent: Intent) {
        val nextVaultSession = intent.getBooleanExtra(EXTRA_IS_VAULT_VIDEO, false)
        if (isVaultSession && !nextVaultSession) {
            app.vaultRepository.lock()
            // Do not persist the previous private URI during the asynchronous media switch.
            uiState.update { it.copy(uriString = "", title = "", subtitleTool = SubtitleToolState()) }
        }
        isVaultSession = nextVaultSession
        if (isVaultSession) {
            window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
        val playlist = intent.getStringExtra("velo.playlist")?.let(app::playlist)
        val uris = playlist?.first ?: intent.getStringArrayListExtra(EXTRA_PLAYLIST_URIS)
        val titles = playlist?.second ?: intent.getStringArrayListExtra(EXTRA_PLAYLIST_TITLES)
        if (!uris.isNullOrEmpty()) {
            playlistUris = uris
            playlistTitles = titles ?: uris.map { Uri.parse(it).lastPathSegment ?: "Video" }
            currentIndex = intent.getIntExtra(EXTRA_START_INDEX, 0).coerceIn(0, uris.lastIndex)
        } else {
            val dataUri = intent.data
            if (dataUri != null) {
                val title = intent.getStringExtra(EXTRA_TITLE) ?: queryDisplayName(dataUri) ?: dataUri.lastPathSegment ?: "Video"
                playlistUris = listOf(dataUri.toString())
                playlistTitles = listOf(title)
                currentIndex = 0
            }
        }
    }

    private suspend fun loadCurrentPlaylistItem() {
        if (playlistUris.isEmpty()) return
        localSubScanJob?.cancel()

        searchJob?.cancel()
        subtitleJob?.cancel()
        val revision = ++mediaRevision
        subtitleRevision++
        searchRevision++
        val uriStr = playlistUris[currentIndex]
        val uri = Uri.parse(uriStr)
        val title = playlistTitles.getOrElse(currentIndex) { "Video" }
        val saved = withContext(Dispatchers.IO) {
            runCatching { app.database.playbackStateDao().getState(uriStr) }.getOrNull()
        }
        val parsed = MediaFilenameParser.parse(title)

        val validSubPath = saved?.externalSubtitlePath?.takeIf { File(it).exists() }
        val existingCues = if (validSubPath != null) {
            withContext(Dispatchers.IO) { SrtParser.parse(File(validSubPath)) }
        } else emptyList()
        if (revision != mediaRevision) return
        trackChoice = saved?.externalSubtitlePath?.takeIf { it.startsWith("track:") }

        uiState.update {
            it.copy(
                title = title,
                uriString = uriStr,
                positionMs = saved?.positionMs ?: 0L,
                durationMs = saved?.durationMs ?: 0L,
                subtitleDelayMs = saved?.subtitleDelayMs ?: 0L,
                audioDelayMs = saved?.audioDelayMs ?: 0L,
                playbackSpeed = saved?.playbackSpeed ?: 1.0f,
                hasPrevious = currentIndex > 0,
                hasNext = currentIndex < playlistUris.lastIndex,
                controlsVisible = true,
                errorMessage = null,
                subtitleTool = SubtitleToolState(
                    query = parsed.cleanTitle,
                    seasonInput = parsed.season?.toString().orEmpty(),
                    episodeInput = parsed.episode?.toString().orEmpty(),
                    languageIso3 = it.subtitleTool.languageIso3.ifBlank { appSettings.subtitleLanguage },
                    activeExternalSrtPath = validSubPath,
                    activeExternalSrtName = validSubPath?.let { p -> File(p).name },
                    activeSrtCues = existingCues
                )
            )
        }

        vlcController.playUri(
            uri = uri,
            hwAccel = uiState.value.hwDecodingEnabled,
            resumePositionMs = saved?.positionMs ?: 0L,
            externalSubtitlePath = trackChoice ?: validSubPath,
            subtitleDelayMs = saved?.subtitleDelayMs ?: 0L,
            audioDelayMs = saved?.audioDelayMs ?: 0L,
            playbackSpeed = saved?.playbackSpeed ?: 1.0f
        )

        scanAndAutoMatchLocalSubtitles(
            videoUri = uri,
            videoFilename = title,
            alreadyHasExternalSub = trackChoice != null || validSubPath != null
        )
    }

    private fun scanAndAutoMatchLocalSubtitles(
        videoUri: Uri,
        videoFilename: String,
        alreadyHasExternalSub: Boolean
    ) {
        val initialChoice = subtitleRevision
        localSubScanJob = lifecycleScope.launch {
            val matches = runCatching {
                LocalSubtitleMatcher.findMatchingSubtitles(
                    context = this@PlayerActivity,
                    videoUri = videoUri,
                    videoFilename = videoFilename,
                    preferredLanguageIso3 = appSettings.subtitleLanguage,
                    safFolderTreeUri = appSettings.localSubtitleFolderUri
                )
            }.getOrDefault(emptyList())

            if (uiState.value.uriString != videoUri.toString()) return@launch

            uiState.update {
                it.copy(subtitleTool = it.subtitleTool.copy(localMatches = matches))
            }

            val topMatch = LocalSubtitleMatcher.singleAutoMatch(matches) { it.score }
            if (initialChoice == subtitleRevision && !alreadyHasExternalSub &&
                appSettings.autoMatchLocalSubtitles &&
                topMatch != null
            ) {
                attachLocalSubtitleCandidate(topMatch, autoMatched = true)
            }
        }
    }

    private fun attachLocalSubtitleCandidate(candidate: LocalSubtitleCandidate, autoMatched: Boolean) {
        val revision = beginSubtitleChange()
        val currentUriStr = uiState.value.uriString
        subtitleJob = lifecycleScope.launch {
            val cachedFile = LocalSubtitleMatcher.materializeToLocalCache(
                context = this@PlayerActivity,
                candidate = candidate,
                language = uiState.value.subtitleTool.languageIso3
            ) ?: run {
                if (!autoMatched) showToast("Could not read local subtitle file")
                return@launch
            }

            if (uiState.value.uriString != currentUriStr) return@launch

            val cues = withContext(Dispatchers.IO) { SrtParser.parse(cachedFile) }
            if (revision != subtitleRevision || !attachChecked(cachedFile)) return@launch
            vlcController.setSubtitleDelayMs(0L)

            uiState.update {
                it.copy(
                    subtitleDelayMs = 0L,
                    subtitleTool = it.subtitleTool.copy(
                        activeSubtitleFpsHint = null,
                        activeLocalUri = candidate.uri.toString(),
                        activeExternalSrtPath = cachedFile.absolutePath,
                        activeExternalSrtName = candidate.fileName,
                        activeSrtCues = cues,
                        statusMessage = if (autoMatched) {
                            "Auto-matched on phone: ${candidate.fileName} (${candidate.matchReason})"
                        } else {
                            "Loaded local subtitle: ${candidate.fileName}"
                        }
                    )
                )
            }
            savePlaybackStateNow()
            showToast(
                if (autoMatched) "Auto-matched subtitle: ${candidate.fileName}"
                else "Subtitle applied: ${candidate.fileName}"
            )
        }
    }

    private fun playIndex(index: Int) {
        if (index !in playlistUris.indices) return
        savePlaybackStateNow()
        currentIndex = index
        lifecycleScope.launch { loadCurrentPlaylistItem() }
    }

    private fun reloadWithCurrentPosition(hwAccel: Boolean) {
        val state = uiState.value
        if (state.uriString.isBlank()) return
        uiState.update { it.copy(errorMessage = null, isBuffering = true) }
        vlcController.playUri(
            uri = Uri.parse(state.uriString),
            hwAccel = hwAccel,
            resumePositionMs = state.positionMs,
            externalSubtitlePath = trackChoice ?: state.subtitleTool.activeExternalSrtPath,
            subtitleDelayMs = state.subtitleDelayMs,
            audioDelayMs = state.audioDelayMs,
            playbackSpeed = state.playbackSpeed
        )
        showToast(if (hwAccel) "Hardware Decoding" else "Software Decoding")
    }

    private fun refreshTracksAndMetadata() {
        val (w, h, fps) = vlcController.getVideoMetadata()
        uiState.update {
            it.copy(
                audioTracks = vlcController.getAudioTracks(),
                currentAudioTrackId = vlcController.getCurrentAudioTrackId(),
                subtitleTracks = vlcController.getSubtitleTracks(),
                currentSubtitleTrackId = vlcController.getCurrentSubtitleTrackId(),
                videoWidth = if (w > 0) w else it.videoWidth,
                videoHeight = if (h > 0) h else it.videoHeight,
                videoFps = fps ?: it.videoFps
            )
        }
    }

    private fun handlePlaybackEnded() {
        savePlaybackStateNow(resetPosition = true)
        if (currentIndex < playlistUris.lastIndex) {
            playIndex(currentIndex + 1)
        } else {
            uiState.update { it.copy(isPlaying = false, controlsVisible = true) }
        }
    }

    private fun openSheet(sheet: ActiveSheet) {
        hideControlsJob?.cancel()
        uiState.update { it.copy(activeSheet = sheet) }
        if (!isVaultSession && sheet == ActiveSheet.SUBTITLES && uiState.value.subtitleTool.candidates.isEmpty() && !uiState.value.subtitleTool.isSearching) {
            runOnlineSubtitleSearch(null)
        }
        if (sheet == ActiveSheet.NONE && uiState.value.isPlaying) {
            scheduleAutoHideControls()
        }
    }

    private fun runOnlineSubtitleSearch(forcedTitle: TitleMatch?) {
        val state = uiState.value
        searchJob?.cancel()
        val revision = ++searchRevision
        val subTool = state.subtitleTool
        searchJob = lifecycleScope.launch {
            uiState.update {
                it.copy(
                    subtitleTool = it.subtitleTool.copy(
                        isSearching = true,
                        errorMessage = null,
                        statusMessage = "Computing hash & searching subtitle providers..."
                    )
                )
            }

            val bundle = runCatching {
                subtitleRepo.searchSubtitles(
                    videoUri = state.uriString.takeIf { it.isNotBlank() }?.let { Uri.parse(it) },
                    rawFilename = state.title,
                    manualQuery = subTool.query,
                    seasonOverride = subTool.seasonInput.toIntOrNull(),
                    episodeOverride = subTool.episodeInput.toIntOrNull(),
                    languageIso3 = subTool.languageIso3,
                    videoFps = state.videoFps,
                    settings = appSettings,
                    forcedTitleMatch = forcedTitle
                )
            }.getOrNull()

            if (revision != searchRevision) return@launch
            if (bundle == null) {
                uiState.update {
                    it.copy(
                        subtitleTool = it.subtitleTool.copy(
                            isSearching = false,
                            errorMessage = "Subtitle search failed. Check your internet connection."
                        )
                    )
                }
                return@launch
            }

            uiState.update {
                it.copy(
                    subtitleTool = it.subtitleTool.copy(
                        isSearching = false,
                        titleMatches = if (forcedTitle == null) bundle.titleMatches else it.subtitleTool.titleMatches,
                        selectedTitle = bundle.selectedTitle,
                        candidates = bundle.candidates,
                        hashComputed = bundle.hashComputed,
                        errorMessage = bundle.errorMessage,
                        statusMessage = if (bundle.candidates.isNotEmpty()) {
                            "Found ${bundle.candidates.size} subtitles${bundle.hashComputed?.let { " • Hash ready" } ?: ""}"
                        } else null
                    )
                )
            }
        }
    }

    private fun downloadAndApplySubtitle(candidate: OnlineSubtitleCandidate) {
        val revision = beginSubtitleChange()
        val state = uiState.value
        subtitleJob = lifecycleScope.launch {
            uiState.update {
                it.copy(
                    subtitleTool = it.subtitleTool.copy(
                        isDownloading = true,
                        errorMessage = null,
                        statusMessage = "Downloading ${candidate.fileName}..."
                    )
                )
            }

            val result = subtitleRepo.downloadSubtitle(candidate, state.title, appSettings)
            if (revision != subtitleRevision) return@launch
            result.onSuccess { srtFile ->
                val cues = withContext(Dispatchers.IO) { SrtParser.parse(srtFile) }
                if (revision != subtitleRevision || !attachChecked(srtFile)) return@launch
                vlcController.setSubtitleDelayMs(0L)

                uiState.update {
                    it.copy(
                        subtitleDelayMs = 0L,
                        subtitleTool = it.subtitleTool.copy(
                            isDownloading = false,
                            activeLocalUri = null,
                            activeExternalSrtPath = srtFile.absolutePath,
                            activeExternalSrtName = candidate.fileName,
                            activeSrtCues = cues,
                            activeSubtitleFpsHint = candidate.fps,
                            statusMessage = "Subtitle loaded (${cues.size} cues)."
                        )
                    )
                }
                savePlaybackStateNow()
                showToast("Subtitle applied!")

                if (appSettings.autoSyncOnDownload && !candidate.isHashMatch) {
                    runAutoCalibrationNow()
                }
            }.onFailure { err ->
                uiState.update {
                    it.copy(
                        subtitleTool = it.subtitleTool.copy(
                            isDownloading = false,
                            errorMessage = err.message ?: "Failed to download subtitle."
                        )
                    )
                }
            }
        }
    }

    private fun runAutoCalibrationNow() {
        val state = uiState.value
        val srtPath = state.subtitleTool.activeExternalSrtPath ?: return
        val srtFile = File(srtPath)
        if (!srtFile.exists() || state.uriString.isBlank()) return
        val revision = beginSubtitleChange()

        subtitleJob = lifecycleScope.launch {
            uiState.update {
                it.copy(
                    subtitleTool = it.subtitleTool.copy(
                        isCalibrating = true,
                        errorMessage = null,
                        statusMessage = "Analyzing audio track & dialogue cues..."
                    )
                )
            }

            val cal = runCatching {
                SubtitleAutoCalibrator.autoCalibrate(
                    context = this@PlayerActivity,
                    videoUri = Uri.parse(state.uriString),
                    srtFile = srtFile,
                    videoFps = state.videoFps,
                    subtitleFpsHint = state.subtitleTool.activeSubtitleFpsHint,
                    currentPositionMs = state.positionMs,
                    durationMs = state.durationMs,
                    onProgress = { msg ->
                        if (revision == subtitleRevision) uiState.update { it.copy(subtitleTool = it.subtitleTool.copy(statusMessage = msg)) }
                    }
                )
            }.getOrNull()

            if (revision != subtitleRevision) return@launch
            if (cal == null) {
                uiState.update {
                    it.copy(
                        subtitleTool = it.subtitleTool.copy(
                            isCalibrating = false,
                            errorMessage = "Auto-calibration could not scan this audio track. Use 1-Tap Hear & Sync below."
                        )
                    )
                }
                return@launch
            }

            if (cal.confidencePercent == 0) {
                uiState.update { it.copy(subtitleTool = it.subtitleTool.copy(
                    isCalibrating = false, lastCalibration = cal, statusMessage = cal.summary
                )) }
                return@launch
            }
            if (cal.calibratedFile != null && cal.calibratedFile.exists()) {
                val updatedCues = withContext(Dispatchers.IO) { SrtParser.parse(cal.calibratedFile) }
                if (revision != subtitleRevision || !attachChecked(cal.calibratedFile)) return@launch
                vlcController.setSubtitleDelayMs(0L)
                uiState.update {
                    it.copy(
                        subtitleDelayMs = 0L,
                        subtitleTool = it.subtitleTool.copy(
                            isCalibrating = false,
                            activeSubtitleFpsHint = null,
                            activeExternalSrtPath = cal.calibratedFile.absolutePath,
                            activeSrtCues = updatedCues,
                            lastCalibration = cal,
                            statusMessage = cal.summary
                        )
                    )
                }
            } else {
                vlcController.setSubtitleDelayMs(cal.offsetMs)
                uiState.update {
                    it.copy(
                        subtitleDelayMs = cal.offsetMs,
                        subtitleTool = it.subtitleTool.copy(
                            isCalibrating = false,
                            lastCalibration = cal,
                            statusMessage = cal.summary
                        )
                    )
                }
            }
            savePlaybackStateNow()
            showToast(cal.summary)
        }
    }

    private fun applyHearAndSync(cue: SubtitleCue) {
        val offset = SubtitleAutoCalibrator.computeManualSyncOffset(uiState.value.positionMs, cue)
        setSubtitleDelay(offset)
        val sign = if (offset >= 0) "+" else ""
        showToast("Synced! Delay ${sign}${offset} ms")
    }

    private fun adjustSubtitleDelay(deltaMs: Long) {
        setSubtitleDelay(uiState.value.subtitleDelayMs + deltaMs)
    }

    private fun setSubtitleDelay(delayMs: Long) {
        beginSubtitleChange()
        vlcController.setSubtitleDelayMs(delayMs)
        uiState.update { it.copy(subtitleDelayMs = delayMs) }
        savePlaybackStateNow()
    }

    private fun bakeCurrentDelayIntoSrt() {
        val state = uiState.value
        val path = state.subtitleTool.activeExternalSrtPath ?: return
        val delayMs = state.subtitleDelayMs
        if (delayMs == 0L) return
        val revision = beginSubtitleChange()

        subtitleJob = lifecycleScope.launch {
            runCatching {
                val file = File(path)
                val cues = withContext(Dispatchers.IO) { SrtParser.parse(file) }
                if (cues.isEmpty()) return@runCatching
                val baked = withContext(Dispatchers.IO) {
                    SrtParser.writeCalibratedSrt(cues, delayMs, 1.0, File.createTempFile("shift_", ".srt", file.parentFile))
                }
                val newCues = withContext(Dispatchers.IO) { SrtParser.parse(baked) }
                if (revision != subtitleRevision || !attachChecked(baked)) return@launch
                vlcController.setSubtitleDelayMs(0L)
                uiState.update {
                    it.copy(
                        subtitleDelayMs = 0L,
                        subtitleTool = it.subtitleTool.copy(
                            activeExternalSrtPath = baked.absolutePath,
                            activeSrtCues = newCues,
                            statusMessage = "Saved ${delayMs}ms shift permanently into SRT."
                        )
                    )
                }
                savePlaybackStateNow()
                showToast("Timing saved into SRT!")
            }.onFailure { if (revision == subtitleRevision) showToast("Could not save subtitle timing") }
        }
    }

    private fun importLocalSubtitleUri(uri: Uri) {
        val revision = beginSubtitleChange()
        lifecycleScope.launch {
            val name = withContext(Dispatchers.IO) { runCatching { queryDisplayName(uri) }.getOrNull() }
                ?: "subtitle.srt"
            if (revision != subtitleRevision) return@launch
            if (name.substringAfterLast('.').lowercase() !in setOf("srt", "vtt", "ass", "ssa")) {
                showToast("Choose an SRT, VTT, ASS or SSA subtitle")
                return@launch
            }
            attachLocalSubtitleCandidate(LocalSubtitleCandidate(uri, name, "", 0, ""), autoMatched = false)
        }
    }

    private fun applyAspectMode(mode: AspectMode) {
        vlcController.setAspectMode(mode)
        uiState.update { it.copy(aspectMode = mode) }
        showToast("Aspect: ${mode.label}")
    }

    private fun toggleScreenOrientation() {
        requestedOrientation = if (resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
        } else {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        }
    }

    private fun enterPipIfSupported() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !isFinishing && !isDestroyed) {
            val w = uiState.value.videoWidth.takeIf { it > 0 } ?: 16
            val h = uiState.value.videoHeight.takeIf { it > 0 } ?: 9
            val ratio = Rational(w, h)
            val clampedRatio = when {
                ratio.toFloat() < 0.5f -> Rational(1, 2)
                ratio.toFloat() > 2.3f -> Rational(23, 10)
                else -> ratio
            }
            val params = PictureInPictureParams.Builder()
                .setAspectRatio(clampedRatio)
                .build()
            runCatching { enterPictureInPictureMode(params) }
        }
    }

    private fun adjustBrightness(delta: Float): Float {
        currentBrightness = (currentBrightness + delta).coerceIn(0.02f, 1.0f)
        val lp = window.attributes
        lp.screenBrightness = currentBrightness
        window.attributes = lp
        return currentBrightness
    }

    private fun syncInitialVolume() {
        val max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val cur = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
        virtualVolumePercent = ((cur.toFloat() / max.toFloat()) * 100f).toInt().coerceIn(0, 100)
    }

    private fun adjustVolume(delta: Float): Int {
        virtualVolumePercent = (virtualVolumePercent + (delta * 160f).toInt()).coerceIn(0, 200)
        val max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        if (virtualVolumePercent <= 100) {
            val sysVol = ((virtualVolumePercent / 100f) * max).toInt().coerceIn(0, max)
            audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, sysVol, 0)
            vlcController.setVlcVolume(100)
        } else {
            audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, max, 0)
            vlcController.setVlcVolume(virtualVolumePercent)
        }
        uiState.update { it.copy(volumeBoostPercent = virtualVolumePercent) }
        return virtualVolumePercent
    }

    private fun setSleepTimer(minutes: Int?) {
        sleepTimerJob?.cancel()
        if (minutes == null) {
            uiState.update { it.copy(sleepTimerRemainingSec = null) }
            showToast("Sleep timer off")
            return
        }
        showToast("Sleep timer: ${minutes}m")
        sleepTimerJob = lifecycleScope.launch {
            var remaining = minutes * 60
            while (remaining > 0) {
                uiState.update { it.copy(sleepTimerRemainingSec = remaining) }
                delay(1000L)
                remaining--
            }
            uiState.update { it.copy(sleepTimerRemainingSec = null) }
            vlcController.pause()
            showToast("Sleep timer paused playback")
        }
    }

    private fun toggleControlsVisibility() {
        val next = !uiState.value.controlsVisible
        uiState.update { it.copy(controlsVisible = next) }
        if (next) scheduleAutoHideControls() else hideControlsJob?.cancel()
    }

    private fun scheduleAutoHideControls() {
        hideControlsJob?.cancel()
        hideControlsJob = lifecycleScope.launch {
            delay(3_800L)
            val s = uiState.value
            if (s.isPlaying && !s.isBuffering && s.errorMessage == null && s.activeSheet == ActiveSheet.NONE) {
                uiState.update { it.copy(controlsVisible = false) }
            }
        }
    }

    private fun showToast(message: String) {
        toastJob?.cancel()
        uiState.update { it.copy(toastMessage = message) }
        toastJob = lifecycleScope.launch {
            delay(2_400L)
            uiState.update { it.copy(toastMessage = null) }
        }
    }

    private fun startPeriodicProgressSaver() {
        saveProgressJob = lifecycleScope.launch {
            while (true) {
                delay(5_000L)
                if (uiState.value.isPlaying) {
                    savePlaybackStateNow()
                }
            }
        }
    }

    private fun savePlaybackStateNow(resetPosition: Boolean = false) {
        if (isVaultSession) return // Never leak encrypted Vault videos into public Continue Watching history!
        val state = uiState.value
        if (state.uriString.isBlank()) return
        val pos = if (resetPosition) 0L else state.positionMs
        val selection = trackChoice ?: state.subtitleTool.activeExternalSrtPath
        app.enqueuePlaybackSave {
            runCatching {
                app.database.playbackStateDao().upsert(
                    PlaybackStateEntity(
                        uriString = state.uriString,
                        title = state.title,
                        positionMs = pos,
                        durationMs = state.durationMs,
                        externalSubtitlePath = selection,
                        subtitleDelayMs = state.subtitleDelayMs,
                        audioDelayMs = state.audioDelayMs,
                        playbackSpeed = state.playbackSpeed,
                        lastPlayedAt = System.currentTimeMillis()
                    )
                )
            }
        }
    }

    private fun hideSystemBars() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.hide(WindowInsetsCompat.Type.systemBars())
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    }

    private fun queryDisplayName(uri: Uri): String? {
        return runCatching {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull()
    }
}
