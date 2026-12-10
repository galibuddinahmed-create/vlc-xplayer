package com.vlcxplayer.app.player

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer
import org.videolan.libvlc.interfaces.IMedia
import org.videolan.libvlc.util.VLCVideoLayout
import java.io.File

/**
 * Wraps VideoLAN's official LibVLC engine for full codec playback, hardware acceleration,
 * software volume boost (up to 200%), track switching, subtitle/audio delay, and aspect modes.
 */
class VlcPlayerController(
    private val context: Context,
    private val onStateUpdated: () -> Unit,
    private val onPlaybackEnded: () -> Unit,
    private val onError: (String) -> Unit
) {
    private val libVlc: LibVLC
    val mediaPlayer: MediaPlayer

    private var currentPfd: ParcelFileDescriptor? = null
    private var attachedLayout: VLCVideoLayout? = null
    private var pendingSeekMs: Long = 0L
    private var pendingSubPath: String? = null
    private var pendingSubDelayMs: Long = 0L
    private var pendingAudioDelayMs: Long = 0L
    private var pendingSpeed: Float = 1.0f

    var isBuffering: Boolean = true
        private set
    var isPlaying: Boolean = false
        private set
    var positionMs: Long = 0L
        private set
    var durationMs: Long = 0L
        private set

    init {
        val options = arrayListOf(
            "--no-drop-late-frames",
            "--no-skip-frames",
            "--rtsp-tcp",
            "--network-caching=1500",
            "--file-caching=600",
            "--sub-text-scale=100",
            "--freetype-outline-thickness=4",
            "--audio-time-stretch"
        )
        libVlc = LibVLC(context, options)
        mediaPlayer = MediaPlayer(libVlc)

        mediaPlayer.setEventListener { event ->
            when (event.type) {
                MediaPlayer.Event.Opening -> {
                    isBuffering = true
                    onStateUpdated()
                }
                MediaPlayer.Event.Buffering -> {
                    isBuffering = event.buffering < 100f
                    onStateUpdated()
                }
                MediaPlayer.Event.Playing -> {
                    isPlaying = true
                    isBuffering = false
                    durationMs = mediaPlayer.length.coerceAtLeast(0L)
                    if (pendingSeekMs > 2_000L && durationMs > 0L && pendingSeekMs < durationMs - 3_000L) {
                        mediaPlayer.time = pendingSeekMs
                        pendingSeekMs = 0L
                    }
                    if (pendingSpeed != 1.0f) {
                        mediaPlayer.rate = pendingSpeed
                        pendingSpeed = 1.0f
                    }
                    if (pendingAudioDelayMs != 0L) {
                        mediaPlayer.audioDelay = pendingAudioDelayMs * 1000L
                        pendingAudioDelayMs = 0L
                    }
                    pendingSubPath?.let { path ->
                        val f = File(path)
                        if (f.exists()) {
                            mediaPlayer.addSlave(IMedia.Slave.Type.Subtitle, Uri.fromFile(f), true)
                        }
                        pendingSubPath = null
                    }
                    if (pendingSubDelayMs != 0L) {
                        mediaPlayer.spuDelay = pendingSubDelayMs * 1000L
                        pendingSubDelayMs = 0L
                    }
                    onStateUpdated()
                }
                MediaPlayer.Event.Paused -> {
                    isPlaying = false
                    onStateUpdated()
                }
                MediaPlayer.Event.Stopped -> {
                    isPlaying = false
                    onStateUpdated()
                }
                MediaPlayer.Event.TimeChanged -> {
                    positionMs = event.timeChanged.coerceAtLeast(0L)
                    if (durationMs <= 0L) {
                        durationMs = mediaPlayer.length.coerceAtLeast(0L)
                    }
                    onStateUpdated()
                }
                MediaPlayer.Event.LengthChanged -> {
                    durationMs = event.lengthChanged.coerceAtLeast(0L)
                    onStateUpdated()
                }
                MediaPlayer.Event.ESAdded,
                MediaPlayer.Event.ESDeleted,
                MediaPlayer.Event.ESSelected -> {
                    onStateUpdated()
                }
                MediaPlayer.Event.EndReached -> {
                    isPlaying = false
                    onPlaybackEnded()
                }
                MediaPlayer.Event.EncounteredError -> {
                    isPlaying = false
                    isBuffering = false
                    onError("LibVLC could not play this media source.")
                }
            }
        }
    }

    fun attachVideoLayout(layout: VLCVideoLayout) {
        if (attachedLayout === layout) return
        if (attachedLayout != null) {
            runCatching { mediaPlayer.detachViews() }
        }
        attachedLayout = layout
        mediaPlayer.attachViews(layout, null, true, false)
    }

    fun detachVideoLayout() {
        if (attachedLayout != null) {
            runCatching { mediaPlayer.detachViews() }
            attachedLayout = null
        }
    }

    fun playUri(
        uri: Uri,
        hwAccel: Boolean,
        resumePositionMs: Long = 0L,
        externalSubtitlePath: String? = null,
        subtitleDelayMs: Long = 0L,
        audioDelayMs: Long = 0L,
        playbackSpeed: Float = 1.0f
    ) {
        mediaPlayer.stop()
        closeCurrentPfd()

        positionMs = resumePositionMs.coerceAtLeast(0L)
        durationMs = 0L
        isBuffering = true
        pendingSeekMs = resumePositionMs
        pendingSubPath = externalSubtitlePath
        pendingSubDelayMs = subtitleDelayMs
        pendingAudioDelayMs = audioDelayMs
        pendingSpeed = playbackSpeed

        val media: Media = if (uri.scheme.equals("content", ignoreCase = true)) {
            val pfd = runCatching { context.contentResolver.openFileDescriptor(uri, "r") }.getOrNull()
            if (pfd != null) {
                currentPfd = pfd
                Media(libVlc, pfd.fileDescriptor)
            } else {
                Media(libVlc, uri)
            }
        } else {
            Media(libVlc, uri)
        }

        media.setHWDecoderEnabled(hwAccel, false)
        if (!hwAccel) {
            media.addOption(":codec=avcodec,all")
        }

        mediaPlayer.media = media
        media.release()
        mediaPlayer.play()
    }

    fun togglePlayPause() {
        if (mediaPlayer.isPlaying) {
            mediaPlayer.pause()
        } else {
            mediaPlayer.play()
        }
    }

    fun pause() {
        if (mediaPlayer.isPlaying) {
            mediaPlayer.pause()
        }
    }

    fun play() {
        if (!mediaPlayer.isPlaying) {
            mediaPlayer.play()
        }
    }

    fun seekTo(ms: Long) {
        val clamped = if (durationMs > 0L) ms.coerceIn(0L, durationMs) else ms.coerceAtLeast(0L)
        positionMs = clamped
        mediaPlayer.time = clamped
        onStateUpdated()
    }

    fun seekBy(deltaMs: Long) {
        seekTo(positionMs + deltaMs)
    }

    fun setPlaybackSpeed(speed: Float) {
        mediaPlayer.rate = speed.coerceIn(0.25f, 3.0f)
        onStateUpdated()
    }

    fun setAspectMode(mode: AspectMode) {
        mediaPlayer.videoScale = when (mode) {
            AspectMode.BEST_FIT -> MediaPlayer.ScaleType.SURFACE_BEST_FIT
            AspectMode.FIT_SCREEN -> MediaPlayer.ScaleType.SURFACE_FIT_SCREEN
            AspectMode.FILL -> MediaPlayer.ScaleType.SURFACE_FILL
            AspectMode.RATIO_16_9 -> MediaPlayer.ScaleType.SURFACE_16_9
            AspectMode.RATIO_4_3 -> MediaPlayer.ScaleType.SURFACE_4_3
            AspectMode.ORIGINAL -> MediaPlayer.ScaleType.SURFACE_ORIGINAL
        }
    }

    fun setVlcVolume(percent: Int) {
        mediaPlayer.volume = percent.coerceIn(0, 200)
    }

    fun getAudioTracks(): List<TrackOption> {
        return mediaPlayer.audioTracks?.map { TrackOption(it.id, it.name ?: "Track ${it.id}") } ?: emptyList()
    }

    fun getCurrentAudioTrackId(): Int = mediaPlayer.audioTrack

    fun setAudioTrack(id: Int) {
        mediaPlayer.audioTrack = id
        onStateUpdated()
    }

    fun getSubtitleTracks(): List<TrackOption> {
        return mediaPlayer.spuTracks?.map { TrackOption(it.id, it.name ?: "Subtitle ${it.id}") } ?: emptyList()
    }

    fun getCurrentSubtitleTrackId(): Int = mediaPlayer.spuTrack

    fun setSubtitleTrack(id: Int) {
        mediaPlayer.spuTrack = id
        onStateUpdated()
    }

    fun attachExternalSubtitle(file: File): Boolean {
        if (!file.exists()) return false
        val ok = mediaPlayer.addSlave(IMedia.Slave.Type.Subtitle, Uri.fromFile(file), true)
        onStateUpdated()
        return ok
    }

    fun setSubtitleDelayMs(delayMs: Long) {
        mediaPlayer.spuDelay = delayMs * 1000L
        onStateUpdated()
    }

    fun setAudioDelayMs(delayMs: Long) {
        mediaPlayer.audioDelay = delayMs * 1000L
        onStateUpdated()
    }

    fun getVideoMetadata(): Triple<Int, Int, Double?> {
        val track = runCatching { mediaPlayer.currentVideoTrack }.getOrNull() ?: return Triple(0, 0, null)
        val fps = if (track.frameRateDen > 0 && track.frameRateNum > 0) {
            track.frameRateNum.toDouble() / track.frameRateDen.toDouble()
        } else null
        return Triple(track.width, track.height, fps)
    }

    fun release() {
        runCatching { mediaPlayer.stop() }
        detachVideoLayout()
        runCatching { mediaPlayer.release() }
        runCatching { libVlc.release() }
        closeCurrentPfd()
    }

    private fun closeCurrentPfd() {
        runCatching { currentPfd?.close() }
        currentPfd = null
    }
}
