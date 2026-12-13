package com.vlcxplayer.app

import com.vlcxplayer.app.util.recoverableResult
import android.app.PictureInPictureParams
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.media.AudioManager
import android.media.session.MediaSession
import android.os.SystemClock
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
import com.vlcxplayer.app.data.local.SeriesPlaybackKey
import com.vlcxplayer.app.data.local.SeriesPlaybackDefaults
import com.vlcxplayer.app.data.local.StorageArea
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
import com.vlcxplayer.app.player.TrackOption
import com.vlcxplayer.app.player.PlayerAudioSession
import com.vlcxplayer.app.player.EpisodeSpeed
import com.vlcxplayer.app.player.mayPlayInBackground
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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import java.io.File

class PlayerActivity : ComponentActivity() {
    private val storageGate = StartupStorageGate(this)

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
    private lateinit var audioSession: PlayerAudioSession

    private val uiState = MutableStateFlow(PlayerUiState())
    private val playbackPosition = MutableStateFlow(0L)
    private val sleepRemaining = MutableStateFlow<Int?>(null)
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
    private var restoredLocalPause = false
    private var newIntentDuringStorageCheck = false
    private var historyToken: PlaybackHistoryToken? = null
    private var currentStream: StreamAddress? = null
    private var resumeOnAudioFocus = false
    private var waitingForAudioFocus = false
        set(value) {
            field = value
            uiState.update { it.copy(waitingForAudioFocus = value) }
        }
    private var backgroundAudioEnabled = false
    private var pipActionSignature: String? = null
    private val episodeSpeed = EpisodeSpeed()
    private var upNextJob: Job? = null
    private var sleepFadeMultiplier = 1f
    private var currentVlcVolume = 100
    private var autoSubtitleJob: Job? = null
    private var activeSeriesKey: SeriesPlaybackKey? = null
    private var pendingSeriesSubtitleDelay: Long? = null
    private var localScanFinished = false
    private var localMatchViable = false
    private var autoAttemptedRevision = -1L
    private var autoEligibleSubtitleRevision = -1L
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
        autoSubtitleJob?.cancel()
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
        if (!::vlcController.isInitialized) return@registerForActivityResult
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
        storageGate.start { openPlayer(savedInstanceState) }
    }

    private fun openPlayer(savedInstanceState: Bundle?) {
        // An OS recreation can replay an old intent after its history was
        // explicitly removed. Do not mint fresh permissions for that intent.
        val restoreState = savedInstanceState.takeUnless { newIntentDuringStorageCheck }
        frameworkRestore = restoreState != null
        hideSystemBars()

        app = application as XPlayerApplication
        subtitleRepo = OnlineSubtitleRepository(this)
        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        volumeControlStream = AudioManager.STREAM_MUSIC
        beginVolumeGesture()
        audioSession = PlayerAudioSession(
            this, audioManager,
            onInterruption = { resume ->
                cancelUpNext()
                pauseForOtherAudio(resume)
            },
            onFocusReturned = {
                val shouldResume = waitingForAudioFocus || resumeOnAudioFocus
                waitingForAudioFocus = false
                resumeOnAudioFocus = false
                if (shouldResume && mayUseAudio() && !switchingMedia) vlcController.play()
            },
            onNoisy = {
                if (::vlcController.isInitialized) {
                    cancelUpNext()
                    waitingForAudioFocus = false
                    pauseForOtherAudio(false)
                    audioSession.abandon()
                }
            },
            onTransportCommand = ::onTransportCommand,
            controls = object : MediaSession.Callback() {
                override fun onPlay() { userPlay() }
                override fun onPause() { userPause() }
                override fun onStop() { userPause() }
                override fun onSkipToPrevious() { previousOrRestart() }
                override fun onSkipToNext() { nextNow() }
                override fun onSeekTo(pos: Long) {
                    if (mayUseAudio() && !switchingMedia && vlcController.seekTo(pos)) finishedPlayback = false
                }
            }
        )

        vlcController = VlcPlayerController(
            context = this,
            requestAudioFocus = {
                val focus = audioSession.request()
                waitingForAudioFocus = focus == PlayerAudioSession.Focus.WAITING
                focus == PlayerAudioSession.Focus.GRANTED
            },
            onAudioFocusDenied = {
                showToast(if (waitingForAudioFocus) "Waiting for audio focus…" else "Audio is busy. Tap Play to try again.")
            },
            onBufferingProgress = { percent ->
                if (!switchingMedia) uiState.update { it.copy(bufferingPercent = percent) }
            },
            onPositionUpdated = { pos, dur ->
                if (!switchingMedia) {
                    playbackPosition.value = pos
                    if (dur > 0L) uiState.update { if (it.durationMs == dur) it else it.copy(durationMs = dur) }
                }
                if (!switchingMedia && uiState.value.let { it.sleepAtEpisodeEnd && it.isPlaying && !it.isBuffering } && dur > 0L) {
                    val fade = ((dur - pos) / 4_000f).coerceIn(0f, 1f)
                    if (fade != sleepFadeMultiplier) applyVolumeFade(fade)
                }
                updateTransportControls()
            },
            onSeekabilityChanged = { seekable ->
                if (!switchingMedia) uiState.update { it.copy(isSeekable = seekable) }
                updateTransportControls()
            },
            onPlaybackStateChanged = { playing, buffering ->
                updateScreenAwake(!switchingMedia && playing && !buffering)
                if (!playing && sleepFadeMultiplier < 1f) applyVolumeFade(1f)
                if (!switchingMedia && playing && foregroundResumed && backgroundAudioEnabled && !isVaultSession) {
                    ensureBackgroundAudio()
                }
                if (!switchingMedia && playing && !openedForHistory) {
                    openedForHistory = true
                    finishedPlayback = false
                    historyToken?.takeUnless { isVaultSession || (currentStream != null && !saveNetworkStream) }
                        ?.let { app.playbackHistory.markReplayStarted(it) }
                    savePlaybackStateNow(includeStream = true)
                }
                if (!switchingMedia) uiState.update {
                    it.copy(
                        isPlaying = playing,
                        isPlayRequested = vlcController.isPlayRequested(),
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
                updateTransportControls()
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
                audioSession.abandon()
                hideControlsJob?.cancel()
                if (!switchingMedia) uiState.update {
                    it.copy(
                        isPlaying = false,
                        isBuffering = false,
                        controlsVisible = true,
                        errorMessage = msg
                    )
                }
                updateTransportControls()
            }
        )

        if (rejectPinnedVaultIntent(intent)) {
            finish()
            return
        }
        parseIntentPlaylist(intent)
        if (!isVaultSession) restoreLocalPlaylist(restoreState)

        loadMediaJob = lifecycleScope.launch {
            appSettings = try {
                app.preferences.verifyStorage()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                app.reportStorageReadFailure(StorageArea.SETTINGS, error)
                return@launch
            }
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
        if (lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) {
            vlcController.startVideoOutput()
        }
        if (lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) {
            onPlayerResumed()
        }

        setContent {
            val state by uiState.collectAsState()
            VlcXPlayerTheme(oledDarkMode = state.oledDarkMode, paletteId = state.paletteId) {
                PlayerScreen(
                    state = state,
                    playbackPosition = playbackPosition,
                    sleepRemaining = sleepRemaining,
                    onAttachVlcLayout = { layout -> vlcController.attachVideoLayout(layout) },
                    onBack = ::handlePlayerBack,
                    onRetry = { reloadWithCurrentPosition(uiState.value.hwDecodingEnabled, retry = true) },
                    onToggleControls = { toggleControlsVisibility() },
                    onTogglePlayPause = {
                        if (!switchingMedia && (vlcController.isPlaying || waitingForAudioFocus ||
                            (uiState.value.isBuffering && vlcController.isPlayRequested()))) userPause()
                        else userPlay()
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
                    onPrevious = ::previousOrRestart,
                    onNext = ::nextNow,
                    onCancelUpNext = {
                        cancelUpNext()
                        audioSession.abandon()
                    },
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
                        if (activeSeriesKey != null) rememberSeriesDefaults(perFile = true) { it.copy(language = lang) }
                        else {
                            appSettings = appSettings.copy(subtitleLanguage = lang)
                            lifecycleScope.launch {
                            try {
                                app.preferences.setSubtitleLanguage(lang)
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (error: Exception) {
                                app.reportStorageReadFailure(StorageArea.SETTINGS, error)
                            }
                            }
                        }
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
                            uiState.value.audioTracks.firstOrNull { it.id == id }?.let { track ->
                                vlcController.setAudioTrack(track)
                                if (track.id >= 0 && !track.name.matches(Regex("""(?i)(?:track|audio|audio track)\s*\d+"""))) {
                                    rememberSeriesDefaults(perFile = true) { it.copy(audioTrackName = track.name) }
                                }
                            }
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
                            episodeSpeed.setSessionSpeed(spd)
                            rememberSeriesDefaults { it.copy(speed = spd) }
                            vlcController.setPlaybackSpeed(spd)
                            uiState.update { it.copy(playbackSpeed = spd, activeSheet = ActiveSheet.NONE) }
                            showToast("Speed ${spd}x")
                        }
                    },
                    onSelectAspectMode = { mode -> applyAspectMode(mode) },
                    onSetSleepTimerMinutes = { mins -> setSleepTimer(mins) },
                    onToggleBackgroundAudio = ::setBackgroundAudio,
                    onToggleHwDecoding = { enabled ->
                        uiState.update { it.copy(hwDecodingEnabled = enabled, errorMessage = null) }
                        lifecycleScope.launch {
                            try {
                                app.preferences.setHardwareAcceleration(enabled)
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (error: Exception) {
                                app.reportStorageReadFailure(StorageArea.SETTINGS, error)
                            }
                        }
                        reloadWithCurrentPosition(enabled)
                    }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (!::vlcController.isInitialized) {
            newIntentDuringStorageCheck = true
            setIntent(intent)
            return
        }
        if (rejectPinnedVaultIntent(intent)) return
        savePlaybackStateNow()
        setIntent(intent)
        episodeSpeed.resetSession()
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
        if (::vlcController.isInitialized) vlcController.startVideoOutput()
    }

    override fun onResume() {
        super.onResume()
        if (::vlcController.isInitialized) onPlayerResumed()
    }

    private fun onPlayerResumed() {
        foregroundResumed = true
        hideSystemBars()
        vlcController.setAudioWithoutVideoOutput(false)
        vlcController.setHostPlaybackActive(true)
        if (backgroundAudioEnabled && !isVaultSession && uiState.value.uriString.isNotBlank()) ensureBackgroundAudio()
        updateScreenAwake(uiState.value.isPlaying && !uiState.value.isBuffering)
        resumeAfterSubtitlePicker()
        updateTransportControls()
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
        if (::vlcController.isInitialized && !mayUseAudio()) {
            vlcController.setHostPlaybackActive(false)
            cancelUpNext()
            waitingForAudioFocus = false
            resumeOnAudioFocus = false
            audioSession.abandon()
        }
        updateTransportControls()
        super.onPause()
    }

    override fun onStop() {
        val keepAudio = canKeepBackgroundAudio()
        if (::vlcController.isInitialized) {
            vlcController.setAudioWithoutVideoOutput(keepAudio)
            if (!keepAudio) vlcController.setHostPlaybackActive(false)
            vlcController.stopVideoOutput()
        }
        if (!keepAudio) {
            waitingForAudioFocus = false
            resumeOnAudioFocus = false
            if (::audioSession.isInitialized) audioSession.abandon()
        }
        updateTransportControls()
        super.onStop()
        if (isVaultSession && !isChangingConfigurations && !isFinishing && !pickingSubtitle) {
            app.vaultRepository.lock()
            finish()
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (::vlcController.isInitialized && !isVaultSession && !isFinishing && !isDestroyed && vlcController.isPlaying) {
            enterPipIfSupported()
        }
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        requestingPip = false
        pipActionSignature = null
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
            vlcController.setHostPlaybackActive(mayUseAudio())
        }
        updateScreenAwake(uiState.value.isPlaying && !uiState.value.isBuffering)
        updateTransportControls()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (isVaultSession || playlistUris.getOrNull(currentIndex)?.let(::isRestorableMediaStoreUri) != true) return
        val start = (currentIndex - 25).coerceAtLeast(0)
        val end = (currentIndex + 26).coerceAtMost(playlistUris.size)
        val local = (start until end).filter { isRestorableMediaStoreUri(playlistUris[it]) }
        outState.putStringArrayList("velo.localPlaylist", ArrayList(local.map { playlistUris[it] }))
        outState.putStringArrayList("velo.localTitles", ArrayList(local.map { playlistTitles.getOrNull(it).orEmpty().take(256) }))
        outState.putInt("velo.localIndex", local.indexOf(currentIndex))
        outState.putInt("velo.sessionIndex", currentIndex)
        if (::vlcController.isInitialized && !switchingMedia) {
            outState.putBoolean("velo.localPaused", !vlcController.isPlayRequested() && !resumeOnAudioFocus && !waitingForAudioFocus)
        }
    }

    private fun restoreLocalPlaylist(saved: Bundle?) {
        val uris = saved?.getStringArrayList("velo.localPlaylist") ?: return
        val index = saved.getInt("velo.localIndex", -1)
        if (uris.size !in 1..51 || index !in uris.indices || uris.any { !isRestorableMediaStoreUri(it) }) return
        restoredLocalPause = saved.getBoolean("velo.localPaused")
        val sessionIndex = saved.getInt("velo.sessionIndex", -1)
        if (playlistUris.getOrNull(sessionIndex) == uris[index]) {
            currentIndex = sessionIndex
        } else {
            playlistUris = uris
            playlistTitles = saved.getStringArrayList("velo.localTitles").orEmpty()
            currentIndex = index
        }
    }

    private fun isRestorableMediaStoreUri(raw: String): Boolean =
        raw.length <= 160 && raw.matches(Regex("content://media/[a-zA-Z0-9_-]+/video/media/[0-9]+"))

    override fun onDestroy() {
        updateScreenAwake(false)
        savePlaybackStateNow()
        saveProgressJob?.cancel()
        sleepTimerJob?.cancel()
        upNextJob?.cancel()
        autoSubtitleJob?.cancel()
        localSubScanJob?.cancel()
        hideControlsJob?.cancel()
        if (::audioSession.isInitialized) audioSession.close()
        if (::vlcController.isInitialized) vlcController.release()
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
        if (isVaultSession) {
            // A public foreground service/transport may never outlive a switch to Vault.
            waitingForAudioFocus = false
            resumeOnAudioFocus = false
            if (::audioSession.isInitialized) {
                audioSession.stopBackground()
                audioSession.abandon()
            }
            if (::vlcController.isInitialized) vlcController.setAudioWithoutVideoOutput(false)
        }
        uiState.update { it.copy(isVaultSession = isVaultSession) }
        updateTransportControls()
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
        val duringRestore = frameworkRestore
        var token = when {
            !permitResume || duringRestore -> null
            automaticAdvance && uiState.value.uriString == uriStr -> historyToken
            automaticAdvance && stream != null -> null
            else -> app.playbackHistory.open(uriStr, intentionalReplay = !automaticAdvance)
        }
        switchingMedia = true
        cancelUpNext()
        vlcController.clearInput()
        if (waitingForAudioFocus) audioSession.abandon()
        waitingForAudioFocus = false
        resumeOnAudioFocus = false
        // Keep an acquired grant during an intentional episode transition in PiP;
        // Android 15 can deny a new focus request to non-top windows.
        if (!mayUseAudio()) audioSession.abandon()
        if (uiState.value.sleepAtEpisodeEnd) sleepFadeMultiplier = 1f
        resetPerVideoBoost()
        activeSeriesKey = null
        pendingSeriesSubtitleDelay = null
        localScanFinished = false
        localMatchViable = false
        updateScreenAwake(false)
        historyToken = null
        streamRecordedForInput = false
        openedForHistory = false
        resumeAfterPicker = false
        localSubScanJob?.cancel()
        searchJob?.cancel()
        autoEligibleSubtitleRevision = beginSubtitleChange()
        val revision = ++mediaRevision
        searchRevision++
        playbackPosition.value = 0L
        uiState.update { it.copy(
            isPlaying = false, isBuffering = true, bufferingPercent = null, isSeekable = false,
            title = "", uriString = "", errorMessage = null,
            durationMs = 0L,
            hasPrevious = currentIndex > 0, hasNext = currentIndex < playlistUris.lastIndex,
            mediaToken = it.mediaToken + 1, activeSheet = ActiveSheet.NONE,
            audioTracks = emptyList(), subtitleTracks = emptyList(), chapters = emptyList(),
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
        var historyReadFinished = false
        val saved = try {
            withTimeoutOrNull(5_000L) {
                val row = when {
                    duringRestore && permitResume -> app.playbackHistory.resumeExisting(uriStr).await()?.let {
                        token = it.first
                        it.second
                    }
                    else -> token?.let { app.playbackHistory.load(it).await() }
                }
                historyReadFinished = true
                row
            }
        } catch (canceled: CancellationException) {
            throw canceled
        } catch (_: Exception) {
            null
        }
        val parsed = MediaFilenameParser.parse(title)
        val scopedSeries = if (appSettings.useSeriesPlaybackDefaults && !isVaultSession && stream == null)
            SeriesPlaybackKey.fromFilename(title) else null
        val (series, preferredTracks) = if (scopedSeries == null) null to null else try {
            withTimeoutOrNull(400L) {
                app.preferences.seriesPlaybackDefaults(scopedSeries) to app.preferences.fileTrackDefaults(uriStr)
            } ?: (null to null)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null to null
        }

        val validSubPath = saved?.externalSubtitlePath?.takeUnless { it.startsWith("track:") }
            ?.takeIf { File(it).isFile }
        val existingCues = if (validSubPath != null) {
            withContext(Dispatchers.IO) { SrtParser.parse(File(validSubPath)) }
        } else emptyList()
        if (revision != mediaRevision) return
        val startPaused = duringRestore && restoredLocalPause
        frameworkRestore = false
        restoredLocalPause = false
        currentStream = stream
        // A timed-out or failed read is not equivalent to an absent record. Do not
        // replace durable subtitle/audio settings with defaults during this opening.
        historyToken = token.takeIf { historyReadFinished }
        val savedTrack = saved?.externalSubtitlePath?.takeIf { it.startsWith("track:") }
            ?.removePrefix("track:")?.toIntOrNull()?.takeIf { it >= -1 }
        trackChoice = when {
            savedTrack != null -> "track:$savedTrack"
            validSubPath == null && carryDisabledSubtitles -> "track:-1"
            else -> null
        }
        pendingRestoredTrack = savedTrack?.takeIf { it >= 0 }
        activeSeriesKey = scopedSeries
        pendingSeriesSubtitleDelay = series?.subtitleDelayMs.takeIf { saved == null && trackChoice != "track:-1" }
        val savedSubtitleDelay = if ((savedTrack != null && savedTrack >= 0) || validSubPath != null) {
            saved?.subtitleDelayMs ?: 0L
        } else pendingSeriesSubtitleDelay ?: 0L
        finishedPlayback = saved?.completed == true
        val nextSpeed = episodeSpeed.startEpisode(saved?.playbackSpeed, series?.speed)
        playbackPosition.value = saved?.positionMs ?: 0L
        switchingMedia = false

        uiState.update {
            it.copy(
                title = title,
                uriString = uriStr,
                durationMs = saved?.durationMs ?: 0L,
                subtitleDelayMs = savedSubtitleDelay,
                audioDelayMs = saved?.audioDelayMs ?: 0L,
                playbackSpeed = nextSpeed,
                hasPrevious = currentIndex > 0,
                hasNext = currentIndex < playlistUris.lastIndex,
                controlsVisible = true,
                errorMessage = null,
                subtitleTool = SubtitleToolState(
                    query = parsed.cleanTitle,
                    seasonInput = parsed.season?.toString().orEmpty(),
                    episodeInput = parsed.episode?.toString().orEmpty(),
                    languageIso3 = preferredTracks?.language ?: series?.language ?: appSettings.subtitleLanguage,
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
            playbackSpeed = nextSpeed,
            paused = startPaused,
            audioTrack = (preferredTracks?.audioTrackName ?: series?.audioTrackName)?.let { TrackOption(-1, it) },
            subtitleOptions = appSettings.subtitleAppearance.vlcOptions()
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
            val matches = recoverableResult {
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

            localScanFinished = true
            localMatchViable = matches.any { it.score >= LocalSubtitleMatcher.AUTO_ATTACH_THRESHOLD }
            val topMatch = LocalSubtitleMatcher.singleAutoMatch(matches) { it.score }
            if (initialChoice == subtitleRevision && !alreadyHasExternalSub &&
                !switchingMedia && !pickingSubtitle && subtitleJob?.isActive != true &&
                trackChoice == null && uiState.value.subtitleTool.activeExternalSrtPath == null &&
                appSettings.autoMatchLocalSubtitles &&
                topMatch != null
            ) {
                attachLocalSubtitleCandidate(topMatch, autoMatched = true)
            } else maybeAutoFetchSubtitles()
        }
    }

    private fun maybeAutoFetchSubtitles() {
        val media = mediaRevision
        val selection = subtitleRevision
        val search = searchRevision
        val state = uiState.value
        val uri = Uri.parse(state.uriString)
        if (!appSettings.autoFetchOnlineSubtitles || isVaultSession || currentStream != null ||
            uri.scheme !in setOf("content", "file") || !localScanFinished || localMatchViable ||
            trackChoice != null || pendingRestoredTrack != null || state.subtitleTool.activeExternalSrtPath != null ||
            autoEligibleSubtitleRevision != selection || autoAttemptedRevision == media || autoSubtitleJob?.isActive == true ||
            state.subtitleTool.isSearching || state.subtitleTool.isDownloading || state.activeSheet == ActiveSheet.SUBTITLES ||
            !vlcController.hasStartedPlayback() || subtitleJob?.isActive == true || pickingSubtitle || !mayUseAudio() ||
            vlcController.getSubtitleTracks().any { it.id >= 0 }
        ) return
        fun stillEligible(): Boolean {
            val current = uiState.value
            return mediaRevision == media && subtitleRevision == selection && searchRevision == search &&
                !isVaultSession && !switchingMedia && !pickingSubtitle && current.uriString == state.uriString &&
                current.subtitleTool.languageIso3 == state.subtitleTool.languageIso3 &&
                current.subtitleTool.activeExternalSrtPath == null && current.activeSheet != ActiveSheet.SUBTITLES &&
                !localMatchViable && mayUseAudio() && vlcController.getSubtitleTracks().none { it.id >= 0 }
        }
        autoSubtitleJob = lifecycleScope.launch {
            // LibVLC can announce embedded tracks shortly after its Playing event.
            delay(750L)
            if (!stillEligible()) return@launch
            autoAttemptedRevision = media
            val result = recoverableResult {
                withTimeoutOrNull(10_000L) {
                    subtitleRepo.findAutomaticSubtitle(uri, state.subtitleTool.languageIso3, appSettings, state.title)
                }
            }.getOrNull()
            currentCoroutineContext().ensureActive()
            if (result != null && stillEligible()) {
                autoSubtitleJob = null
                downloadAndApplySubtitle(result, automatic = true)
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
            val delayMs = selectedSubtitleDelay(delayRevision)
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
            audioTrack = audioTrack,
            subtitleOptions = appSettings.subtitleAppearance.vlcOptions()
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
                chapters = vlcController.getChapters(),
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
        maybeAutoFetchSubtitles()
    }

    private fun handlePlaybackEnded() {
        if (switchingMedia) return
        finishedPlayback = true
        savePlaybackStateNow()
        uiState.update { it.copy(isPlaying = false, controlsVisible = true) }
        if (uiState.value.sleepAtEpisodeEnd) {
            audioSession.abandon()
            if (sleepFadeMultiplier != 1f) applyVolumeFade(1f)
            uiState.update { it.copy(sleepAtEpisodeEnd = false) }
            showToast("Sleep timer stopped at the end")
        } else if (currentIndex < playlistUris.lastIndex) {
            scheduleUpNext()
        } else audioSession.abandon()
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
        autoSubtitleJob?.cancel()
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

            val bundle = recoverableResult {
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

    private fun downloadAndApplySubtitle(candidate: OnlineSubtitleCandidate, automatic: Boolean = false) {
        if (isVaultSession || switchingMedia || (!automatic && candidate !in uiState.value.subtitleTool.candidates)) return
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

            val result = subtitleRepo.downloadSubtitle(candidate, state.title, appSettings, persistent = !automatic)
            currentCoroutineContext().ensureActive()
            if (revision != subtitleRevision || switchingMedia) return@launch
            result.onSuccess { srtFile ->
                val cues = withContext(Dispatchers.IO) { SrtParser.parse(srtFile) }
                if (revision != subtitleRevision) return@launch
                if (automatic && (localMatchViable || pickingSubtitle || !mayUseAudio() ||
                    uiState.value.activeSheet == ActiveSheet.SUBTITLES ||
                    vlcController.getSubtitleTracks().any { it.id >= 0 })
                ) {
                    uiState.update { it.copy(subtitleTool = it.subtitleTool.copy(isDownloading = false, statusMessage = null)) }
                    return@launch
                }
                if (!attachChecked(srtFile)) return@launch
                val delayChanged = manualDelayEdits.changedSince(delayRevision)
                val delayMs = selectedSubtitleDelay(delayRevision)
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
                            statusMessage = if (automatic) "Matching subtitle attached."
                                else "Subtitle loaded (${cues.size} cues)."
                        )
                    )
                }
                savePlaybackStateNow()
                showToast(if (automatic) "Matching subtitle attached" else "Subtitle applied!")

                if (!delayChanged && appSettings.autoSyncOnDownload && !candidate.isHashMatch) {
                    runAutoCalibrationNow()
                }
            }.onFailure { err ->
                if (revision != subtitleRevision || switchingMedia) return@onFailure
                if (automatic) {
                    uiState.update { it.copy(subtitleTool = it.subtitleTool.copy(isDownloading = false, statusMessage = null)) }
                    return@onFailure
                }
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

            val cal = recoverableResult {
                SubtitleAutoCalibrator.autoCalibrate(
                    context = this@PlayerActivity,
                    videoUri = Uri.parse(state.uriString),
                    srtFile = srtFile,
                    videoFps = state.videoFps,
                    subtitleFpsHint = state.subtitleTool.activeSubtitleFpsHint,
                    currentPositionMs = playbackPosition.value,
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

    private fun selectedSubtitleDelay(delayRevision: Long): Long {
        val inherited = pendingSeriesSubtitleDelay
        pendingSeriesSubtitleDelay = null
        return if (inherited != null && !manualDelayEdits.changedSince(delayRevision)) inherited
            else manualDelayEdits.delayForNewSubtitle(delayRevision, uiState.value.subtitleDelayMs)
    }

    private fun rememberSeriesDefaults(
        perFile: Boolean = false,
        change: (SeriesPlaybackDefaults) -> SeriesPlaybackDefaults
    ) {
        val key = activeSeriesKey ?: return
        val uri = uiState.value.uriString.takeIf(String::isNotBlank) ?: return
        if (switchingMedia || isVaultSession) return
        lifecycleScope.launch {
            try {
                if (perFile) app.preferences.updateFileTrackDefaults(uri, change)
                app.preferences.updateSeriesPlaybackDefaults(key, change)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                app.reportStorageReadFailure(StorageArea.SETTINGS, error)
            }
        }
    }

    private fun adjustSubtitleDelay(deltaMs: Long) {
        setSubtitleDelay(uiState.value.subtitleDelayMs + deltaMs)
    }

    private fun setSubtitleDelay(delayMs: Long) {
        if (switchingMedia) return
        manualDelayEdits.recordEdit()
        pendingSeriesSubtitleDelay = null
        rememberSeriesDefaults { it.copy(subtitleDelayMs = delayMs) }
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

    private fun pipParams(): PictureInPictureParams {
        val state = uiState.value
        val w = state.videoWidth.takeIf { it > 0 } ?: 16
        val h = state.videoHeight.takeIf { it > 0 } ?: 9
        val aspect = (w.toDouble() / h).coerceIn(1.0 / 2.39, 2.39)
        return PictureInPictureParams.Builder()
            .setAspectRatio(Rational((aspect * 1000).toInt(), 1000))
            .setActions(audioSession.pipActions(state).take(maxNumPictureInPictureActions))
            .build()
    }

    private fun enterPipIfSupported() {
        if (isVaultSession || switchingMedia || isFinishing || isDestroyed) return
        requestingPip = true
        val entered = runCatching { enterPictureInPictureMode(pipParams()) }.getOrDefault(false)
        if (!entered) requestingPip = false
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
        currentVlcVolume = target.vlcPercent
        applyVolumeFade(sleepFadeMultiplier)
        uiState.update { it.copy(volumeBoostPercent = target.displayPercent) }
        return target.displayPercent
    }

    private fun canKeepBackgroundAudio(): Boolean = ::audioSession.isInitialized && mayPlayInBackground(
        vault = isVaultSession, enabled = backgroundAudioEnabled, serviceRunning = audioSession.hasBackground()
    )

    private fun mayUseAudio(): Boolean = foregroundResumed ||
        (!isVaultSession && (isInPictureInPictureMode || requestingPip || canKeepBackgroundAudio()))

    private fun ensureBackgroundAudio(): Boolean {
        if (isVaultSession || !foregroundResumed || !backgroundAudioEnabled) return false
        if (!audioSession.startBackground()) {
            backgroundAudioEnabled = false
            uiState.update { it.copy(backgroundAudio = false) }
            showToast("Android could not start background audio.")
            return false
        }
        return true
    }

    private fun setBackgroundAudio(enabled: Boolean) {
        if (isVaultSession || !foregroundResumed) return
        backgroundAudioEnabled = enabled
        uiState.update { it.copy(backgroundAudio = enabled) }
        if (enabled) ensureBackgroundAudio() else audioSession.stopBackground()
    }

    private fun onTransportCommand(command: String) {
        if (isVaultSession || !::vlcController.isInitialized) return
        when (command) {
            PlayerAudioSession.BACKGROUND_ENDED -> {
                if (!foregroundResumed && !isInPictureInPictureMode) {
                    userPause()
                    vlcController.setAudioWithoutVideoOutput(false)
                    vlcController.setHostPlaybackActive(false)
                    updateTransportControls()
                }
            }
            PlayerAudioSession.STOP_BACKGROUND -> {
                userPause()
                backgroundAudioEnabled = false
                uiState.update { it.copy(backgroundAudio = false) }
                audioSession.stopBackground()
            }
            else -> if (mayUseAudio()) when (command) {
                PlayerAudioSession.PLAY -> userPlay()
                PlayerAudioSession.PAUSE -> userPause()
                PlayerAudioSession.PREVIOUS -> previousOrRestart()
                PlayerAudioSession.NEXT -> nextNow()
            }
        }
    }

    private fun updateTransportControls() {
        if (!::audioSession.isInitialized) return
        val state = uiState.value
        audioSession.update(state, mayUseAudio(), playbackPosition.value)
        if (isInPictureInPictureMode && !isVaultSession) {
            val signature = "${state.isPlaying}:${state.waitingForAudioFocus}:${state.isBuffering}:${state.isPlayRequested}:${state.hasPrevious}:${state.hasNext}:${state.isSeekable}:${state.videoWidth}:${state.videoHeight}"
            if (signature != pipActionSignature) {
                pipActionSignature = signature
                runCatching { setPictureInPictureParams(pipParams()) }
            }
        }
    }

    private fun pauseForOtherAudio(resume: Boolean) {
        val intended = !switchingMedia && (vlcController.isPlaying ||
            (uiState.value.isBuffering && vlcController.isPlayRequested()))
        resumeOnAudioFocus = resume && (intended || resumeOnAudioFocus) && mayUseAudio()
        if (!resume) waitingForAudioFocus = false
        if (intended) vlcController.pause()
        if (sleepFadeMultiplier < 1f) applyVolumeFade(1f)
    }

    private fun userPlay() {
        if (switchingMedia || !mayUseAudio() || uiState.value.uriString.isBlank()) return
        waitingForAudioFocus = false
        resumeOnAudioFocus = false
        if (finishedPlayback) {
            cancelUpNext()
            reloadWithCurrentPosition(uiState.value.hwDecodingEnabled, retry = true)
        } else vlcController.play()
    }

    private fun userPause() {
        waitingForAudioFocus = false
        resumeOnAudioFocus = false
        cancelUpNext()
        vlcController.pause()
        if (sleepFadeMultiplier < 1f) applyVolumeFade(1f)
        audioSession.abandon()
        updateScreenAwake(false)
    }

    private fun handlePlayerBack() {
        val state = uiState.value
        when {
            state.activeSheet != ActiveSheet.NONE -> openSheet(ActiveSheet.NONE)
            state.isLocked -> {
                uiState.update { it.copy(controlsVisible = true) }
                showToast("Unlock the controls first")
            }
            else -> finish()
        }
    }

    private fun previousOrRestart() {
        if (!switchingMedia && vlcController.positionForCheckpoint() > 5_000L && vlcController.seekTo(0L)) {
            cancelUpNext()
            finishedPlayback = false
        } else playIndex(currentIndex - 1)
    }

    private fun nextNow() {
        cancelUpNext()
        if (uiState.value.sleepAtEpisodeEnd) {
            uiState.update { it.copy(sleepAtEpisodeEnd = false) }
            if (sleepFadeMultiplier < 1f) applyVolumeFade(1f)
        }
        playIndex(currentIndex + 1)
    }

    private fun cancelUpNext() {
        upNextJob?.cancel()
        upNextJob = null
        uiState.update { it.copy(upNextInSeconds = null) }
    }

    private fun scheduleUpNext() {
        cancelUpNext()
        val media = mediaRevision
        upNextJob = lifecycleScope.launch {
            var remaining = 5
            uiState.update { it.copy(upNextInSeconds = remaining) }
            while (remaining > 0 && mediaRevision == media) {
                delay(1_000L)
                if (mayUseAudio()) {
                    remaining--
                    uiState.update { it.copy(upNextInSeconds = remaining.takeIf { seconds -> seconds > 0 }) }
                }
            }
            upNextJob = null
            if (mediaRevision == media && finishedPlayback && !switchingMedia) {
                playIndex(currentIndex + 1, saveCurrent = false)
            }
        }
    }

    private fun applyVolumeFade(multiplier: Float) {
        sleepFadeMultiplier = multiplier
        vlcController.setVlcVolume((currentVlcVolume * multiplier).toInt())
    }

    private fun resetPerVideoBoost() {
        val max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        volumeGesture.reset(audioManager.getStreamVolume(AudioManager.STREAM_MUSIC), max)
        currentVlcVolume = 100
        applyVolumeFade(sleepFadeMultiplier)
        uiState.update { it.copy(volumeBoostPercent = 100) }
    }

    private fun setSleepTimer(minutes: Int?) {
        sleepTimerJob?.cancel()
        if (sleepFadeMultiplier < 1f) applyVolumeFade(1f)
        val atEnd = minutes == 0
        sleepRemaining.value = null
        uiState.update { it.copy(sleepAtEpisodeEnd = atEnd, sleepTimerSelectedMinutes = minutes?.takeIf { it > 0 }) }
        if (minutes == null || atEnd) {
            if (atEnd) cancelUpNext()
            showToast(if (atEnd) "Sleep timer: end of video" else "Sleep timer off")
            return
        }
        showToast("Sleep timer: ${minutes}m")
        sleepTimerJob = lifecycleScope.launch {
            var remaining = minutes * 60_000L
            var lastTick = SystemClock.elapsedRealtime()
            while (remaining > 0L) {
                sleepRemaining.value = ((remaining + 999L) / 1_000L).toInt()
                delay(250L)
                val now = SystemClock.elapsedRealtime()
                val active = uiState.value.let { it.isPlaying && !it.isBuffering }
                if (active) remaining -= now - lastTick
                lastTick = now
                val fade = if (active) (remaining / 4_000f).coerceIn(0f, 1f) else 1f
                if (fade != sleepFadeMultiplier) applyVolumeFade(fade)
            }
            sleepRemaining.value = null
            uiState.update { it.copy(sleepTimerSelectedMinutes = null) }
            userPause()
            applyVolumeFade(1f)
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
                playbackSpeed = episodeSpeed.checkpointSpeed,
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
