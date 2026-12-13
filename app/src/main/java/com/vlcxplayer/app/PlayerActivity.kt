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
import android.os.CancellationSignal
import android.provider.OpenableColumns
import android.provider.Settings
import android.util.Rational
import android.view.WindowManager
import android.widget.Toast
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
import com.vlcxplayer.app.data.local.PlaybackHistoryToken
import com.vlcxplayer.app.data.local.StreamHistoryEntity
import com.vlcxplayer.app.data.media.StreamAddress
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
import com.vlcxplayer.app.player.ManualSubtitleDelayEdits
import com.vlcxplayer.app.player.PlayerUiState
import com.vlcxplayer.app.player.SubtitleToolState
import com.vlcxplayer.app.player.VlcPlayerController
import com.vlcxplayer.app.player.VolumeGesture
import com.vlcxplayer.app.ui.player.PlayerScreen
import com.vlcxplayer.app.ui.theme.VlcXPlayerTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import java.io.File

class PlayerActivity : ComponentActivity() {

    companion object {
        const val EXTRA_TITLE = "extra_title"
        const val EXTRA_PLAYLIST_URIS = "extra_playlist_uris"
        const val EXTRA_PLAYLIST_TITLES = "extra_playlist_titles"
        const val EXTRA_START_INDEX = "extra_start_index"
        const val EXTRA_RESUME_EXISTING_HISTORY = "extra_resume_existing_history"
        const val EXTRA_SAVE_NETWORK_STREAM = "extra_save_network_stream"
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
    private var pickerMediaRevision: Long? = null
    private var resumeAfterPicker = false
    private var switchingMedia = false
    private var finishedPlayback = false
    private var currentBrightness: Float? = null
    private var brightnessStaging = 0f
    private var brightnessSeed = 0.5f
    private var automaticBrightness = false
    private val volumeGesture = VolumeGesture()
    private var foregroundResumed = false
    private var requestingPip = false
    private var openedForHistory = false
    private var saveNetworkStream = false
    private var resumeExistingHistory = false
    private var frameworkRestore = false
    private var historyToken: PlaybackHistoryToken? = null
    private var currentStream: StreamAddress? = null
    private var streamRecordedForInput = false
    private var loadMediaJob: Job? = null

    private var hideControlsJob: Job? = null
    private var toastJob: Job? = null
    private var sleepTimerJob: Job? = null
    private var saveProgressJob: Job? = null
    private var trackChoice: String? = null
    private var searchJob: Job? = null
    private var subtitleJob: Job? = null
    private var mediaRevision = 0L
    private var subtitleRevision = 0L
    private val manualDelayEdits = ManualSubtitleDelayEdits()
    private var calibrationInFlight = false
    private var pendingRestoredTrack: Int? = null
    private var searchRevision = 0L

    private fun beginSubtitleChange(): Long {
        subtitleJob?.cancel()
        calibrationInFlight = false
        subtitleRevision++
        uiState.update { it.copy(subtitleTool = it.subtitleTool.copy(
            isDownloading = false, isCalibrating = false, errorMessage = null, statusMessage = null
        )) }
        return subtitleRevision
    }

    private fun attachChecked(file: File): Boolean {
        if (vlcController.attachExternalSubtitle(file)) {
            pendingRestoredTrack = null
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
        val sameMedia = pickerMediaRevision == mediaRevision && !switchingMedia
        pickerMediaRevision = null
        if (sameMedia && uri != null) importLocalSubtitleUri(uri)
        if (!sameMedia) resumeAfterPicker = false
        if (lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) {
            resumeAfterSubtitlePicker()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // An OS recreation can replay an old intent after its history was
        // explicitly removed. Do not mint fresh permissions for that intent.
        frameworkRestore = savedInstanceState != null
        hideSystemBars()

        app = application as XPlayerApplication
        subtitleRepo = OnlineSubtitleRepository(this)
        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        volumeControlStream = AudioManager.STREAM_MUSIC
        beginVolumeGesture()

        vlcController = VlcPlayerController(
            context = this,
            onPositionUpdated = { pos, dur ->
                if (!switchingMedia) uiState.update {
                    it.copy(
                        positionMs = pos,
                        durationMs = if (dur > 0L) dur else it.durationMs
                    )
                }
            },
            onSeekabilityChanged = { seekable ->
                if (!switchingMedia) uiState.update { it.copy(isSeekable = seekable) }
            },
            onPlaybackStateChanged = { playing, buffering ->
                updateScreenAwake(!switchingMedia && playing && !buffering)
                if (!switchingMedia && playing && !openedForHistory) {
                    openedForHistory = true
                    finishedPlayback = false
                    savePlaybackStateNow(includeStream = true)
                }
                if (!switchingMedia) uiState.update {
                    it.copy(
                        isPlaying = playing,
                        isBuffering = buffering,
                        errorMessage = if (playing) null else it.errorMessage,
                        // Always keep controls visible when paused or buffering so user never gets stuck!
                        controlsVisible = if (!playing || buffering) true else it.controlsVisible
                    )
                }
                if (!switchingMedia && playing && !buffering) {
                    finishedPlayback = false
                    scheduleAutoHideControls()
                } else {
                    hideControlsJob?.cancel()
                }
            },
            onTracksOrMetadataChanged = { refreshTracksAndMetadata() },
            onPlaybackEnded = { handlePlaybackEnded() },
            onQueuedSubtitleFailed = { path ->
                if (!switchingMedia && uiState.value.subtitleTool.activeExternalSrtPath == path) {
                    vlcController.setSubtitleDelayMs(0L)
                    uiState.update { it.copy(subtitleDelayMs = 0L, subtitleTool = it.subtitleTool.copy(
                        activeLocalUri = null, activeExternalSrtPath = null,
                        activeExternalSrtName = null, activeSrtCues = emptyList(),
                        activeSubtitleFpsHint = null, lastCalibration = null, statusMessage = null,
                        errorMessage = "VLC could not attach this subtitle."
                    )) }
                    savePlaybackStateNow()
                    showToast("VLC could not attach this subtitle")
                }
            },
            onError = { msg ->
                updateScreenAwake(false)
                hideControlsJob?.cancel()
                if (!switchingMedia) uiState.update {
                    it.copy(
                        isPlaying = false,
                        isBuffering = false,
                        controlsVisible = true,
                        errorMessage = msg
                    )
                }
            }
        )

        if (rejectPinnedVaultIntent(intent)) {
            finish()
            return
        }
        parseIntentPlaylist(intent)

        loadMediaJob = lifecycleScope.launch {
            appSettings = app.preferences.settings.catch { emit(AppSettings()) }.first()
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
                    onRetry = { reloadWithCurrentPosition(uiState.value.hwDecodingEnabled, retry = true) },
                    onToggleControls = { toggleControlsVisibility() },
                    onTogglePlayPause = {
                        if (!switchingMedia) {
                            vlcController.togglePlayPause()
                            if (vlcController.isPlaying) scheduleAutoHideControls() else hideControlsJob?.cancel()
                        }
                    },
                    onSeekTo = { ms, token ->
                        if (!switchingMedia && token == uiState.value.mediaToken && vlcController.seekTo(ms)) {
                            finishedPlayback = false
                            scheduleAutoHideControls()
                        }
                    },
                    onSeekBy = { delta, token ->
                        if (!switchingMedia && token == uiState.value.mediaToken && vlcController.seekBy(delta)) {
                            finishedPlayback = false
                        }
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
                    onBrightnessGestureStart = ::beginBrightnessGesture,
                    onBrightnessDrag = { delta -> adjustBrightness(delta) },
                    onResetBrightness = ::resetBrightness,
                    onVolumeGestureStart = ::beginVolumeGesture,
                    onVolumeDrag = { delta -> adjustVolume(delta) },
                    onSelectSubtitleTrack = { id -> selectSubtitleTrack(id) },
                    onSelectLocalSubtitle = { candidate ->
                        if (!switchingMedia && candidate in uiState.value.subtitleTool.localMatches) {
                            attachLocalSubtitleCandidate(candidate, autoMatched = false)
                        }
                    },
                    onPickLocalSubtitleFile = {
                        if (!switchingMedia && !pickingSubtitle) {
                            pickingSubtitle = true
                            pickerMediaRevision = mediaRevision
                            resumeAfterPicker = vlcController.isPlaying
                            if (runCatching { pickSubtitleLauncher.launch(arrayOf("*/*")) }.isFailure) {
                                pickingSubtitle = false
                                pickerMediaRevision = null
                                resumeAfterPicker = false
                                showToast("Could not open the subtitle file picker")
                            }
                        }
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
                        appSettings = appSettings.copy(subtitleLanguage = lang)
                        lifecycleScope.launch { app.preferences.setSubtitleLanguage(lang) }
                        val updated = uiState.value
                        if (!switchingMedia && updated.uriString.isNotBlank()) {
                            scanAndAutoMatchLocalSubtitles(
                                Uri.parse(updated.uriString), updated.title,
                                trackChoice != null || updated.subtitleTool.activeExternalSrtPath != null
                            )
                        }
                    },
                    onSearchSubtitlesOnline = { forcedTitle -> runOnlineSubtitleSearch(forcedTitle) },
                    onDownloadAndAttachSubtitle = { cand -> downloadAndApplySubtitle(cand) },
                    onRunAutoCalibration = { runAutoCalibrationNow() },
                    onAdjustSubDelayBy = { delta -> adjustSubtitleDelay(delta) },
                    onResetSubDelay = { setSubtitleDelay(0L) },
                    onHearAndSyncCue = ::applyHearAndSync,
                    onBakeDelayIntoSrt = { bakeCurrentDelayIntoSrt() },
                    onSelectAudioTrack = { id ->
                        if (!switchingMedia && id != uiState.value.currentAudioTrackId &&
                            uiState.value.audioTracks.any { it.id == id }
                        ) {
                            if (calibrationInFlight) beginSubtitleChange()
                            uiState.value.audioTracks.firstOrNull { it.id == id }?.let(vlcController::setAudioTrack)
                            uiState.update { it.copy(
                                currentAudioTrackId = id,
                                subtitleTool = it.subtitleTool.copy(lastCalibration = null)
                            ) }
                        }
                    },
                    onAdjustAudioDelayBy = { delta ->
                        if (!switchingMedia) {
                            val next = uiState.value.audioDelayMs + delta
                            vlcController.setAudioDelayMs(next)
                            uiState.update { it.copy(audioDelayMs = next) }
                        }
                    },
                    onSelectSpeed = { spd ->
                        if (!switchingMedia) {
                            vlcController.setPlaybackSpeed(spd)
                            uiState.update { it.copy(playbackSpeed = spd, activeSheet = ActiveSheet.NONE) }
                            showToast("Speed ${spd}x")
                        }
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
        if (rejectPinnedVaultIntent(intent)) return
        savePlaybackStateNow()
        setIntent(intent)
        frameworkRestore = false
        parseIntentPlaylist(intent)
        if (playlistUris.isEmpty()) {
            switchingMedia = true
            finish()
            return
        }
        queuePlaylistLoad()
    }

    private fun rejectPinnedVaultIntent(incoming: Intent): Boolean {
        if (!incoming.getBooleanExtra(EXTRA_IS_VAULT_VIDEO, false) ||
            (!isInPictureInPictureMode && !requestingPip && !uiState.value.isInPipMode)
        ) return false
        // Don't replace the current intent, title, playback input, or vault session.
        Toast.makeText(this, "Expand the player before opening a Vault video.", Toast.LENGTH_LONG).show()
        return true
    }

    private fun queuePlaylistLoad(carryDisabled: Boolean = false, automaticAdvance: Boolean = false) {
        loadMediaJob?.cancel()
        loadMediaJob = lifecycleScope.launch { loadCurrentPlaylistItem(carryDisabled, automaticAdvance) }
    }

    override fun onStart() {
        super.onStart()
        vlcController.startVideoOutput()
    }

    override fun onResume() {
        super.onResume()
        foregroundResumed = true
        hideSystemBars()
        vlcController.setHostPlaybackActive(true)
        updateScreenAwake(uiState.value.isPlaying && !uiState.value.isBuffering)
        resumeAfterSubtitlePicker()
    }

    private fun resumeAfterSubtitlePicker() {
        if (pickingSubtitle || !resumeAfterPicker || switchingMedia) return
        resumeAfterPicker = false
        vlcController.play()
    }

    override fun onPause() {
        foregroundResumed = false
        updateScreenAwake(false)
        savePlaybackStateNow()
        if (isVaultSession || (!isInPictureInPictureMode && !requestingPip)) {
            vlcController.setHostPlaybackActive(false)
        }
        super.onPause()
    }

    override fun onStop() {
        vlcController.setHostPlaybackActive(false)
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
        requestingPip = false
        if (isInPictureInPictureMode && isVaultSession) {
            // Defensive backstop for a platform-driven PiP transition racing a new intent.
            switchingMedia = true
            loadMediaJob?.cancel()
            if (::vlcController.isInitialized) {
                vlcController.setHostPlaybackActive(false)
                vlcController.stopVideoOutput()
                vlcController.clearInput()
            }
            uiState.update { it.copy(title = "", uriString = "", isInPipMode = true,
                subtitleTool = SubtitleToolState()) }
            app.vaultRepository.lock()
            finish()
            return
        }
        uiState.update { it.copy(isInPipMode = isInPictureInPictureMode) }
        if (::vlcController.isInitialized) {
            vlcController.setHostPlaybackActive(foregroundResumed || (isInPictureInPictureMode && !isVaultSession))
        }
        updateScreenAwake(uiState.value.isPlaying && !uiState.value.isBuffering)
    }

    override fun onDestroy() {
        updateScreenAwake(false)
        savePlaybackStateNow()
        saveProgressJob?.cancel()
        sleepTimerJob?.cancel()
        localSubScanJob?.cancel()
        hideControlsJob?.cancel()
        vlcController.release()
        super.onDestroy()
    }

    private fun parseIntentPlaylist(intent: Intent) {
        saveNetworkStream = intent.getBooleanExtra(EXTRA_SAVE_NETWORK_STREAM, false)
        resumeExistingHistory = intent.getBooleanExtra(EXTRA_RESUME_EXISTING_HISTORY, false)
        val nextVaultSession = intent.getBooleanExtra(EXTRA_IS_VAULT_VIDEO, false)
        if (isVaultSession && !nextVaultSession) {
            // Keep FLAG_SECURE on this existing window until it closes; its Surface
            // can retain the previous private frame while a new provider is opening.
            vlcController.clearInput()
            app.vaultRepository.lock()
            // Do not persist the previous private URI during the asynchronous media switch.
            uiState.update { it.copy(uriString = "", title = "", subtitleTool = SubtitleToolState()) }
        }
        isVaultSession = nextVaultSession
        uiState.update { it.copy(isVaultSession = isVaultSession) }
        if (isVaultSession) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val playlist = intent.getStringExtra("velo.playlist")?.let(app::playlist)
        val uris = playlist?.first ?: intent.getStringArrayListExtra(EXTRA_PLAYLIST_URIS)
        val titles = playlist?.second ?: intent.getStringArrayListExtra(EXTRA_PLAYLIST_TITLES)
        if (!uris.isNullOrEmpty()) {
            playlistUris = uris
            playlistTitles = titles.orEmpty()
            currentIndex = intent.getIntExtra(EXTRA_START_INDEX, 0).coerceIn(0, uris.lastIndex)
        } else {
            val dataUri = intent.data
            if (dataUri != null) {
                playlistUris = listOf(dataUri.toString())
                playlistTitles = listOf(intent.getStringExtra(EXTRA_TITLE).orEmpty())
                currentIndex = 0
            } else {
                playlistUris = emptyList()
                playlistTitles = emptyList()
                currentIndex = 0
            }
        }
    }

    private suspend fun loadCurrentPlaylistItem(
        carryDisabledSubtitles: Boolean = false,
        automaticAdvance: Boolean = false
    ) {
        val rawUri = playlistUris.getOrNull(currentIndex)?.takeIf { it.isNotBlank() } ?: run {
            vlcController.clearInput()
            switchingMedia = false
            uiState.update { it.copy(isPlaying = false, isBuffering = false, isSeekable = false,
                title = "", uriString = "", errorMessage = "Choose a video to play.") }
            return
        }
        val privatePlayback = isVaultSession
        val stream = if (privatePlayback) null else StreamAddress.parse(rawUri)
        val uriStr = stream?.url ?: rawUri
        val permitResume = !privatePlayback && (stream == null || saveNetworkStream || resumeExistingHistory)
        val token = when {
            !permitResume || frameworkRestore -> null
            automaticAdvance && uiState.value.uriString == uriStr -> historyToken
            automaticAdvance && stream != null -> null
            else -> app.playbackHistory.open(uriStr)
        }
        switchingMedia = true
        vlcController.clearInput()
        updateScreenAwake(false)
        historyToken = null
        streamRecordedForInput = false
        openedForHistory = false
        resumeAfterPicker = false
        localSubScanJob?.cancel()
        searchJob?.cancel()
        beginSubtitleChange()
        val revision = ++mediaRevision
        searchRevision++
        uiState.update { it.copy(
            isPlaying = false, isBuffering = true, isSeekable = false,
            title = "", uriString = "", errorMessage = null,
            positionMs = 0L, durationMs = 0L,
            hasPrevious = currentIndex > 0, hasNext = currentIndex < playlistUris.lastIndex,
            mediaToken = it.mediaToken + 1, activeSheet = ActiveSheet.NONE,
            audioTracks = emptyList(), subtitleTracks = emptyList(),
            currentAudioTrackId = -1, currentSubtitleTrackId = -1,
            videoWidth = 0, videoHeight = 0, videoFps = null,
            subtitleTool = SubtitleToolState(languageIso3 = it.subtitleTool.languageIso3)
        ) }
        val uri = Uri.parse(uriStr)
        val suppliedTitle = playlistTitles.getOrNull(currentIndex)?.takeIf { it.isNotBlank() }
        val title = if (privatePlayback) suppliedTitle ?: "Vault video" else (
            stream?.label ?: suppliedTitle ?: when (uri.scheme) {
                "content" -> withTimeoutOrNull(3_000L) { queryMediaTitle(uri) }
                "file" -> uri.lastPathSegment
                else -> null
            } ?: "Video"
        )
        val saved = token?.let {
            try {
                withTimeoutOrNull(5_000L) { app.playbackHistory.load(it).await() }
            } catch (canceled: CancellationException) {
                throw canceled
            } catch (_: Exception) {
                null
            }
        }
        val parsed = MediaFilenameParser.parse(title)

        val validSubPath = saved?.externalSubtitlePath?.takeUnless { it.startsWith("track:") }
            ?.takeIf { File(it).isFile }
        val existingCues = if (validSubPath != null) {
            withContext(Dispatchers.IO) { SrtParser.parse(File(validSubPath)) }
        } else emptyList()
        if (revision != mediaRevision) return
        currentStream = stream
        historyToken = token
        val savedTrack = saved?.externalSubtitlePath?.takeIf { it.startsWith("track:") }
            ?.removePrefix("track:")?.toIntOrNull()?.takeIf { it >= -1 }
        trackChoice = when {
            savedTrack != null -> "track:$savedTrack"
            validSubPath == null && carryDisabledSubtitles -> "track:-1"
            else -> null
        }
        pendingRestoredTrack = savedTrack?.takeIf { it >= 0 }
        val savedSubtitleDelay = if ((savedTrack != null && savedTrack >= 0) || validSubPath != null) {
            saved?.subtitleDelayMs ?: 0L
        } else 0L
        finishedPlayback = saved?.completed == true
        switchingMedia = false

        uiState.update {
            it.copy(
                title = title,
                uriString = uriStr,
                positionMs = saved?.positionMs ?: 0L,
                durationMs = saved?.durationMs ?: 0L,
                subtitleDelayMs = savedSubtitleDelay,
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
            subtitleDelayMs = savedSubtitleDelay,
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
        localSubScanJob?.cancel()
        val initialChoice = subtitleRevision
        val initialMedia = mediaRevision
        val initialLanguage = uiState.value.subtitleTool.languageIso3
        localSubScanJob = lifecycleScope.launch {
            val matches = runCatching {
                LocalSubtitleMatcher.findMatchingSubtitles(
                    context = this@PlayerActivity,
                    videoUri = videoUri,
                    videoFilename = videoFilename,
                    preferredLanguageIso3 = initialLanguage,
                    safFolderTreeUri = appSettings.localSubtitleFolderUri
                )
            }.getOrDefault(emptyList())

            currentCoroutineContext().ensureActive()
            if (initialMedia != mediaRevision || uiState.value.uriString != videoUri.toString() ||
                initialLanguage != uiState.value.subtitleTool.languageIso3
            ) return@launch

            uiState.update {
                it.copy(subtitleTool = it.subtitleTool.copy(localMatches = matches))
            }

            val topMatch = LocalSubtitleMatcher.singleAutoMatch(matches) { it.score }
            if (initialChoice == subtitleRevision && !alreadyHasExternalSub &&
                !switchingMedia && !pickingSubtitle && subtitleJob?.isActive != true &&
                trackChoice == null && uiState.value.subtitleTool.activeExternalSrtPath == null &&
                appSettings.autoMatchLocalSubtitles &&
                topMatch != null
            ) {
                attachLocalSubtitleCandidate(topMatch, autoMatched = true)
            }
        }
    }

    private fun attachLocalSubtitleCandidate(candidate: LocalSubtitleCandidate, autoMatched: Boolean) {
        if (switchingMedia) return
        val revision = beginSubtitleChange()
        val delayRevision = manualDelayEdits.snapshot()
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
            val delayMs = manualDelayEdits.delayForNewSubtitle(delayRevision, uiState.value.subtitleDelayMs)
            vlcController.setSubtitleDelayMs(delayMs)

            uiState.update {
                it.copy(
                    subtitleDelayMs = delayMs,
                    subtitleTool = it.subtitleTool.copy(
                        activeSubtitleFpsHint = null,
                        activeLocalUri = candidate.uri.toString(),
                        activeExternalSrtPath = cachedFile.absolutePath,
                        activeExternalSrtName = candidate.fileName,
                        activeSrtCues = cues,
                        lastCalibration = null,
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

    private fun selectSubtitleTrack(id: Int) {
        val state = uiState.value
        if (switchingMedia || state.activeSheet != ActiveSheet.SUBTITLES ||
            (id >= 0 && state.subtitleTracks.none { it.id == id }) ||
            !vlcController.canPersistSubtitleTrack(id)
        ) return
        if (!vlcController.setSubtitleTrack(id)) return
        beginSubtitleChange()
        pendingRestoredTrack = null
        trackChoice = "track:$id"
        vlcController.setSubtitleDelayMs(0L)
        uiState.update { it.copy(currentSubtitleTrackId = id, subtitleDelayMs = 0L, subtitleTool = it.subtitleTool.copy(
            activeLocalUri = null, activeExternalSrtPath = null, activeExternalSrtName = null,
            activeSrtCues = emptyList(), activeSubtitleFpsHint = null, lastCalibration = null
        )) }
        savePlaybackStateNow()
    }

    private fun playIndex(index: Int, saveCurrent: Boolean = true) {
        if (index !in playlistUris.indices || index == currentIndex) return
        if (saveCurrent) {
            savePlaybackStateNow()
            frameworkRestore = false
        }
        val carryDisabled = index == currentIndex + 1 && trackChoice == "track:-1"
        currentIndex = index
        queuePlaylistLoad(carryDisabled, automaticAdvance = !saveCurrent)
    }

    private fun reloadWithCurrentPosition(hwAccel: Boolean, retry: Boolean = false) {
        val state = uiState.value
        if (switchingMedia || state.uriString.isBlank()) return
        savePlaybackStateNow()
        openedForHistory = false
        val audioTrack = state.audioTracks.firstOrNull { it.id == state.currentAudioTrackId }
        uiState.update { it.copy(
            errorMessage = null, isBuffering = true, isSeekable = false, mediaToken = it.mediaToken + 1
        ) }
        vlcController.playUri(
            uri = Uri.parse(state.uriString),
            hwAccel = hwAccel,
            resumePositionMs = if (finishedPlayback) 0L else vlcController.positionForCheckpoint(),
            externalSubtitlePath = trackChoice ?: state.subtitleTool.activeExternalSrtPath,
            subtitleDelayMs = state.subtitleDelayMs,
            audioDelayMs = state.audioDelayMs,
            playbackSpeed = state.playbackSpeed,
            paused = !retry && if (vlcController.hasStartedPlayback()) !state.isPlaying else !vlcController.isPlayRequested(),
            audioTrack = audioTrack
        )
        showToast(if (hwAccel) "Hardware Decoding" else "Software Decoding")
    }

    private fun refreshTracksAndMetadata() {
        if (switchingMedia) return
        val tracks = vlcController.getSubtitleTracks()
        val selected = vlcController.getCurrentSubtitleTrackId()
        val (w, h, fps) = vlcController.getVideoMetadata()
        uiState.update {
            it.copy(
                audioTracks = vlcController.getAudioTracks(),
                currentAudioTrackId = vlcController.getCurrentAudioTrackId(),
                subtitleTracks = tracks,
                currentSubtitleTrackId = selected,
                videoWidth = if (w > 0) w else it.videoWidth,
                videoHeight = if (h > 0) h else it.videoHeight,
                videoFps = fps ?: it.videoFps
            )
        }
        pendingRestoredTrack?.takeIf { vlcController.hasStartedPlayback() }?.let { restored ->
            pendingRestoredTrack = null
            if (trackChoice == "track:$restored" && selected != restored &&
                (tracks.none { it.id == restored } || !vlcController.setSubtitleTrack(restored))
            ) {
                trackChoice = null
                vlcController.setSubtitleDelayMs(0L)
                uiState.update { it.copy(subtitleDelayMs = 0L) }
                savePlaybackStateNow()
                val current = uiState.value
                if (current.uriString.isNotBlank()) {
                    scanAndAutoMatchLocalSubtitles(Uri.parse(current.uriString), current.title, false)
                }
            }
        }
    }

    private fun handlePlaybackEnded() {
        if (switchingMedia) return
        finishedPlayback = true
        savePlaybackStateNow()
        if (currentIndex < playlistUris.lastIndex) {
            playIndex(currentIndex + 1, saveCurrent = false)
        } else {
            uiState.update { it.copy(isPlaying = false, controlsVisible = true) }
        }
    }

    private fun openSheet(sheet: ActiveSheet) {
        if (switchingMedia) return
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
        if (isVaultSession || switchingMedia) return
        val state = uiState.value
        if (state.uriString.isBlank()) return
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
                    videoUri = state.uriString.takeIf { it.isNotBlank() && currentStream == null }?.let { Uri.parse(it) },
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
        if (isVaultSession || switchingMedia || candidate !in uiState.value.subtitleTool.candidates) return
        val revision = beginSubtitleChange()
        val delayRevision = manualDelayEdits.snapshot()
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
            currentCoroutineContext().ensureActive()
            if (revision != subtitleRevision || switchingMedia) return@launch
            result.onSuccess { srtFile ->
                val cues = withContext(Dispatchers.IO) { SrtParser.parse(srtFile) }
                if (revision != subtitleRevision || !attachChecked(srtFile)) return@launch
                val delayChanged = manualDelayEdits.changedSince(delayRevision)
                val delayMs = manualDelayEdits.delayForNewSubtitle(delayRevision, uiState.value.subtitleDelayMs)
                vlcController.setSubtitleDelayMs(delayMs)

                uiState.update {
                    it.copy(
                        subtitleDelayMs = delayMs,
                        subtitleTool = it.subtitleTool.copy(
                            isDownloading = false,
                            activeLocalUri = null,
                            activeExternalSrtPath = srtFile.absolutePath,
                            activeExternalSrtName = candidate.fileName,
                            activeSrtCues = cues,
                            activeSubtitleFpsHint = candidate.fps,
                            lastCalibration = null,
                            statusMessage = "Subtitle loaded (${cues.size} cues)."
                        )
                    )
                }
                savePlaybackStateNow()
                showToast("Subtitle applied!")

                if (!delayChanged && appSettings.autoSyncOnDownload && !candidate.isHashMatch) {
                    runAutoCalibrationNow()
                }
            }.onFailure { err ->
                if (revision != subtitleRevision || switchingMedia) return@onFailure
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
        if (switchingMedia) return
        val state = uiState.value
        val srtPath = state.subtitleTool.activeExternalSrtPath ?: return
        val srtFile = File(srtPath)
        if (!srtFile.isFile || state.uriString.isBlank()) return
        val revision = beginSubtitleChange()
        val delayRevision = manualDelayEdits.snapshot()
        val audioOrdinal = vlcController.getAudioTracks().filter { it.id >= 0 }
            .indexOfFirst { it.id == vlcController.getCurrentAudioTrackId() }.takeIf { it >= 0 }
        calibrationInFlight = true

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
                    playingAudioOrdinal = audioOrdinal,
                    onProgress = { msg ->
                        if (revision == subtitleRevision) uiState.update { it.copy(subtitleTool = it.subtitleTool.copy(statusMessage = msg)) }
                    }
                )
            }.getOrNull()

            if (revision != subtitleRevision) return@launch
            if (manualDelayEdits.changedSince(delayRevision)) {
                calibrationInFlight = false
                uiState.update { it.copy(subtitleTool = it.subtitleTool.copy(
                    isCalibrating = false, statusMessage = "Kept your manual subtitle delay."
                )) }
                return@launch
            }
            if (cal == null) {
                calibrationInFlight = false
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

            if (cal.confidencePercent == 0 && cal.calibratedFile == null) {
                calibrationInFlight = false
                uiState.update { it.copy(subtitleTool = it.subtitleTool.copy(
                    isCalibrating = false, lastCalibration = cal, statusMessage = cal.summary
                )) }
                return@launch
            }
            if (cal.calibratedFile != null && cal.calibratedFile.exists()) {
                val updatedCues = withContext(Dispatchers.IO) { SrtParser.parse(cal.calibratedFile) }
                if (revision != subtitleRevision) return@launch
                calibrationInFlight = false
                if (manualDelayEdits.changedSince(delayRevision)) {
                    uiState.update { it.copy(subtitleTool = it.subtitleTool.copy(
                        isCalibrating = false, statusMessage = "Kept your manual subtitle delay."
                    )) }
                    return@launch
                }
                if (!attachChecked(cal.calibratedFile)) return@launch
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
                calibrationInFlight = false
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

    private fun applyHearAndSync(cue: SubtitleCue, referencePositionMs: Long) {
        if (switchingMedia || cue !in uiState.value.subtitleTool.activeSrtCues) return
        val offset = SubtitleAutoCalibrator.computeManualSyncOffset(referencePositionMs, cue)
        setSubtitleDelay(offset)
        val sign = if (offset >= 0) "+" else ""
        showToast("Synced! Delay ${sign}${offset} ms")
    }

    private fun adjustSubtitleDelay(deltaMs: Long) {
        setSubtitleDelay(uiState.value.subtitleDelayMs + deltaMs)
    }

    private fun setSubtitleDelay(delayMs: Long) {
        if (switchingMedia) return
        manualDelayEdits.recordEdit()
        vlcController.setSubtitleDelayMs(delayMs)
        uiState.update { it.copy(
            subtitleDelayMs = delayMs, subtitleTool = it.subtitleTool.copy(lastCalibration = null)
        ) }
        savePlaybackStateNow()
    }

    private fun bakeCurrentDelayIntoSrt() {
        if (switchingMedia) return
        val state = uiState.value
        val path = state.subtitleTool.activeExternalSrtPath ?: return
        val file = File(path)
        if (!SrtParser.canRewriteAsSrt(file)) {
            showToast("Only SRT files can be rewritten. You can still adjust the playback delay.")
            return
        }
        val delayMs = state.subtitleDelayMs
        if (delayMs == 0L) return
        val revision = beginSubtitleChange()

        subtitleJob = lifecycleScope.launch {
            runCatching {
                val cues = withContext(Dispatchers.IO) { SrtParser.parseForRewrite(file) }
                val baked = withContext(Dispatchers.IO) {
                    SrtParser.writeCalibratedSrt(cues, delayMs, 1.0, File.createTempFile("shift_", ".srt", file.parentFile))
                }
                val newCues = withContext(Dispatchers.IO) { SrtParser.parse(baked) }
                if (revision != subtitleRevision || !attachChecked(baked)) return@launch
                // Preserve any delay adjustments made while the original delay was baked in.
                val remainingDelayMs = uiState.value.subtitleDelayMs - delayMs
                vlcController.setSubtitleDelayMs(remainingDelayMs)
                uiState.update {
                    it.copy(
                        subtitleDelayMs = remainingDelayMs,
                        subtitleTool = it.subtitleTool.copy(
                            activeExternalSrtPath = baked.absolutePath,
                            activeSrtCues = newCues,
                            lastCalibration = null,
                            statusMessage = "Saved ${delayMs}ms shift permanently into SRT."
                        )
                    )
                }
                savePlaybackStateNow()
                showToast("Timing saved into SRT!")
            }.onFailure {
                if (revision == subtitleRevision) showToast(it.message ?: "Could not save subtitle timing")
            }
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
        if (isVaultSession || switchingMedia || isFinishing || isDestroyed) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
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
            requestingPip = true
            if (!runCatching { enterPictureInPictureMode(params) }.getOrDefault(false)) requestingPip = false
        }
    }

    private fun updateScreenAwake(playbackActive: Boolean) {
        val awake = playbackActive && foregroundResumed && !isInPictureInPictureMode
        if (awake) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private fun beginBrightnessGesture() {
        brightnessStaging = 0f
        val currentOverride = window.attributes.screenBrightness.takeIf { it in 0f..1f }
        val system = if (currentOverride == null && currentBrightness == null) {
            Settings.System.getInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS, 128)
                .coerceIn(1, 255) / 255f
        } else 0.5f
        brightnessSeed = currentBrightness ?: currentOverride ?: system
        automaticBrightness = currentBrightness == null && currentOverride == null &&
            Settings.System.getInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE, 0) ==
            Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC
    }

    private fun adjustBrightness(delta: Float): Float {
        val lp = window.attributes
        val base = currentBrightness ?: brightnessSeed
        val effectiveDelta = if (automaticBrightness && currentBrightness == null) {
            brightnessStaging += delta
            if (kotlin.math.abs(brightnessStaging) < 0.035f) return base
            brightnessStaging
        } else delta
        brightnessStaging = 0f
        val next = (base + effectiveDelta).coerceIn(0.02f, 1f)
        currentBrightness = next
        window.attributes = lp.apply { screenBrightness = next }
        return next
    }

    private fun resetBrightness() {
        currentBrightness = null
        brightnessStaging = 0f
        window.attributes = window.attributes.apply {
            screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        }
        showToast("Using system brightness")
    }

    private fun beginVolumeGesture() {
        val max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        volumeGesture.begin(audioManager.getStreamVolume(AudioManager.STREAM_MUSIC), max)
    }

    private fun adjustVolume(delta: Float): Int {
        val max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val target = volumeGesture.adjust(delta, max)
        if (audioManager.getStreamVolume(AudioManager.STREAM_MUSIC) != target.systemStep) {
            audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, target.systemStep, 0)
        }
        vlcController.setVlcVolume(target.vlcPercent)
        uiState.update { it.copy(volumeBoostPercent = target.displayPercent) }
        return target.displayPercent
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
            updateScreenAwake(false)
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

    private fun savePlaybackStateNow(includeStream: Boolean = false) {
        val token = historyToken ?: return
        if (isVaultSession || switchingMedia || !openedForHistory ||
            (currentStream != null && !saveNetworkStream)
        ) return
        val state = uiState.value
        if (state.uriString.isBlank()) return
        val completed = finishedPlayback
        val selection = trackChoice ?: state.subtitleTool.activeExternalSrtPath
        val recent = currentStream?.takeIf { includeStream && !streamRecordedForInput }?.let {
            streamRecordedForInput = true
            StreamHistoryEntity(url = it.url, title = it.label)
        }
        app.playbackHistory.save(
            token,
            PlaybackStateEntity(
                uriString = state.uriString,
                title = state.title,
                positionMs = if (completed) 0L else vlcController.positionForCheckpoint(),
                durationMs = state.durationMs,
                externalSubtitlePath = selection,
                subtitleDelayMs = state.subtitleDelayMs,
                audioDelayMs = state.audioDelayMs,
                playbackSpeed = state.playbackSpeed,
                completed = completed,
                hasPlayed = true,
                lastPlayedAt = System.currentTimeMillis()
            ),
            recent
        )
    }

    private fun hideSystemBars() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.hide(WindowInsetsCompat.Type.systemBars())
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    }

    private suspend fun queryMediaTitle(uri: Uri): String? =
        suspendCancellableCoroutine { completion ->
            val signal = CancellationSignal()
            val worker = lifecycleScope.launch(Dispatchers.IO) {
                completion.resume(queryDisplayName(uri, signal))
            }
            completion.invokeOnCancellation {
                worker.cancel()
                runCatching { signal.cancel() }
            }
        }

    private fun queryDisplayName(uri: Uri, signal: CancellationSignal? = null): String? {
        return runCatching {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null, signal)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull()
    }
}
