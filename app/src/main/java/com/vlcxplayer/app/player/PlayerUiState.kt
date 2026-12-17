package com.vlcxplayer.app.player

import com.vlcxplayer.app.data.subtitle.CalibrationResult
import com.vlcxplayer.app.data.subtitle.LocalSubtitleCandidate
import com.vlcxplayer.app.data.subtitle.OnlineSubtitleCandidate
import com.vlcxplayer.app.data.subtitle.SubtitleCue
import com.vlcxplayer.app.data.subtitle.TitleMatch

data class TrackOption(
    val id: Int,
    val name: String
)

data class ChapterOption(val title: String, val startMs: Long)

enum class AspectMode(val label: String) {
    BEST_FIT("Best Fit"),
    FIT_SCREEN("Fit Screen"),
    FILL("Fill / Crop"),
    RATIO_16_9("16:9"),
    RATIO_4_3("4:3"),
    ORIGINAL("Original")
}

enum class ActiveSheet {
    NONE,
    SUBTITLES,
    AUDIO_TRACKS,
    SPEED,
    MORE_OPTIONS
}

data class SubtitleToolState(
    val query: String = "",
    val seasonInput: String = "",
    val episodeInput: String = "",
    val languageIso3: String = "eng",
    val isSearching: Boolean = false,
    val isDownloading: Boolean = false,
    val isCalibrating: Boolean = false,
    val statusMessage: String? = null,
    val errorMessage: String? = null,
    val titleMatches: List<TitleMatch> = emptyList(),
    val selectedTitle: TitleMatch? = null,
    val candidates: List<OnlineSubtitleCandidate> = emptyList(),
    val localMatches: List<LocalSubtitleCandidate> = emptyList(),
    val hashComputed: String? = null,
    val activeExternalSrtPath: String? = null,
    val activeLocalUri: String? = null,
    val activeExternalSrtName: String? = null,
    val activeSrtCues: List<SubtitleCue> = emptyList(),
    val lastCalibration: CalibrationResult? = null,
    val activeSubtitleFpsHint: Double? = null
)

data class PlayerUiState(
    val title: String = "",
    val uriString: String = "",
    val oledDarkMode: Boolean = true,
    val paletteId: String = "IRIS",
    val isPlaying: Boolean = false,
    val isPlayRequested: Boolean = true,
    val waitingForAudioFocus: Boolean = false,
    val isSeekable: Boolean = false,
    val mediaToken: Long = 0L,
    val isBuffering: Boolean = true,
    val bufferingPercent: Int? = null,
    val durationMs: Long = 0L,
    val playbackSpeed: Float = 1.0f,
    val aspectMode: AspectMode = AspectMode.BEST_FIT,
    val isLocked: Boolean = false,
    val controlsVisible: Boolean = true,
    val audioTracks: List<TrackOption> = emptyList(),
    val chapters: List<ChapterOption> = emptyList(),
    val currentAudioTrackId: Int = -1,
    val subtitleTracks: List<TrackOption> = emptyList(),
    val currentSubtitleTrackId: Int = -1,
    val subtitleDelayMs: Long = 0L,
    val audioDelayMs: Long = 0L,
    val volumeBoostPercent: Int = 100,
    val videoFps: Double? = null,
    val videoWidth: Int = 0,
    val videoHeight: Int = 0,
    val hwDecodingEnabled: Boolean = true,
    val sleepAtEpisodeEnd: Boolean = false,
    val sleepTimerSelectedMinutes: Int? = null,
    val backgroundAudio: Boolean = false,
    val upNextInSeconds: Int? = null,
    val hasPrevious: Boolean = false,
    val hasNext: Boolean = false,
    val isInPipMode: Boolean = false,
    val errorMessage: String? = null,
    val toastMessage: String? = null,
    val activeSheet: ActiveSheet = ActiveSheet.NONE,
    val subtitleTool: SubtitleToolState = SubtitleToolState()
)

/**
 * A transient buffering event (for example while seeking) must not pop the full
 * controls overlay back up. Only a paused/stopped state forces controls visible.
 */
internal fun shouldShowControlsOnPlaybackState(playing: Boolean, currentVisible: Boolean): Boolean =
    !playing || currentVisible
