package com.vlcxplayer.app.player

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer
import org.videolan.libvlc.interfaces.IMedia
import org.videolan.libvlc.util.VLCVideoLayout
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Thread-safe, crash-hardened LibVLC engine wrapper:
 * - Dispatches all native MediaPlayer events safely to the Android main thread.
 * - Never queries tracks/metadata on high-frequency TimeChanged ticks (prevents JNI deadlocks).
 * - Waits until VLCVideoLayout is attached before starting playback (prevents frozen video frames).
 * - Safely detaches media before closing ParcelFileDescriptors.
 */
class VlcPlayerController(
    private val context: Context,
    private val onPositionUpdated: (posMs: Long, durMs: Long) -> Unit,
    private val onPlaybackStateChanged: (playing: Boolean, buffering: Boolean) -> Unit,
    private val onTracksOrMetadataChanged: () -> Unit,
    private val onPlaybackEnded: () -> Unit,
    private val onQueuedSubtitleFailed: (String) -> Unit,
    private val onError: (String) -> Unit
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val released = AtomicBoolean(false)
    private val libVlc: LibVLC
    private val mediaPlayer: MediaPlayer

    private var currentPfd: ParcelFileDescriptor? = null
    private var pendingPlayRequest: PlayRequest? = null

    private val mediaEvents = PlaybackEventFence()
    private var playbackReady = false
    private var pendingTrack: Int? = null
    // addSlave exposes ephemeral track IDs. Only IDs present before the first
    // app-managed sidecar are safe to offer as reusable embedded selections.
    private var embeddedSubtitleIds: Set<Int>? = null
    private var externalSubtitleActive = false
    private var pendingSeekMs: Long = 0L
    private var pendingSubPath: String? = null
    private var pendingSubDelayMs: Long? = null
    private var pendingAudioDelayMs: Long? = null
    private var pendingSpeed: Float = 1.0f

    private var trackRefreshRunnable: Runnable? = null

    @Volatile
    var isBuffering: Boolean = true
        private set

    @Volatile
    var isPlaying: Boolean = false
        private set

    @Volatile
    var positionMs: Long = 0L
        private set

    @Volatile
    var durationMs: Long = 0L
        private set

    private data class PlayRequest(
        val uri: Uri,
        val hwAccel: Boolean,
        val resumePositionMs: Long,
        val externalSubtitlePath: String?,
        val subtitleDelayMs: Long,
        val audioDelayMs: Long,
        val playbackSpeed: Float
    )

    init {
        val options = arrayListOf(
            // Velo selects sidecars. VLC's directory scan can load every sibling SRT.
            "--no-sub-autodetect-file",
            "--rtsp-tcp",
            "--network-caching=1500",
            "--file-caching=600",
            "--sub-text-scale=100",
            "--freetype-outline-thickness=4",
            "--audio-time-stretch"
        )
        libVlc = LibVLC(context.applicationContext, options)
        mediaPlayer = MediaPlayer(libVlc)
    }

    private fun listenForMedia(revision: Long) {
        mediaPlayer.setEventListener { event ->
            if (released.get() || !mediaEvents.accepts(revision)) return@setEventListener
            val type = event.type
            val bufferingVal = event.buffering
            val timeVal = event.timeChanged
            val lenVal = event.lengthChanged

            mainHandler.post {
                if (released.get() || !mediaEvents.accepts(revision)) return@post
                handleEventOnMain(type, bufferingVal, timeVal, lenVal)
            }
        }
    }

    private fun handleEventOnMain(type: Int, bufferingVal: Float, timeVal: Long, lenVal: Long) {
        when (type) {
            MediaPlayer.Event.Opening -> {
                isBuffering = true
                onPlaybackStateChanged(isPlaying, true)
            }
            MediaPlayer.Event.Buffering -> {
                val nowBuffering = bufferingVal < 99.5f
                if (nowBuffering != isBuffering) {
                    isBuffering = nowBuffering
                    onPlaybackStateChanged(isPlaying, nowBuffering)
                }
            }
            MediaPlayer.Event.Playing -> {
                isPlaying = true
                isBuffering = false
                playbackReady = true
                runCatching {
                    val len = mediaPlayer.length
                    if (len > 0L) durationMs = len
                    if (pendingSeekMs > 2_000L && durationMs > 0L && pendingSeekMs < durationMs - 3_000L) {
                        mediaPlayer.time = pendingSeekMs
                        positionMs = pendingSeekMs
                    }
                    pendingSeekMs = 0L
                    if (pendingSpeed != 1.0f) {
                        mediaPlayer.rate = pendingSpeed
                        pendingSpeed = 1.0f
                    }
                    pendingAudioDelayMs?.let {
                        mediaPlayer.setAudioDelay(it * 1000L)
                        pendingAudioDelayMs = null
                    }
                    pendingSubPath?.let { path ->
                        pendingSubPath = null
                        val f = File(path)
                        if (!f.isFile || !addExternalSubtitle(f)) onQueuedSubtitleFailed(path)
                    }
                    pendingTrack?.let {
                        mediaPlayer.setSpuTrack(it)
                        pendingTrack = null
                    }
                    pendingSubDelayMs?.let {
                        mediaPlayer.setSpuDelay(it * 1000L)
                        pendingSubDelayMs = null
                    }
                }
                onPlaybackStateChanged(true, false)
                onPositionUpdated(positionMs, durationMs)
                scheduleTrackMetadataRefresh()
            }
            MediaPlayer.Event.Paused -> {
                isPlaying = false
                isBuffering = false
                onPlaybackStateChanged(false, false)
            }
            MediaPlayer.Event.Stopped -> {
                isPlaying = false
                isBuffering = false
                onPlaybackStateChanged(false, false)
            }
            MediaPlayer.Event.TimeChanged -> {
                positionMs = timeVal.coerceAtLeast(0L)
                if (isBuffering) {
                    isBuffering = false
                    onPlaybackStateChanged(isPlaying, false)
                }
                onPositionUpdated(positionMs, durationMs)
            }
            MediaPlayer.Event.LengthChanged -> {
                if (lenVal > 0L) {
                    durationMs = lenVal
                    onPositionUpdated(positionMs, durationMs)
                }
            }
            MediaPlayer.Event.ESAdded,
            MediaPlayer.Event.ESDeleted,
            MediaPlayer.Event.ESSelected -> {
                scheduleTrackMetadataRefresh()
            }
            MediaPlayer.Event.EndReached -> {
                isPlaying = false
                isBuffering = false
                onPlaybackStateChanged(false, false)
                onPlaybackEnded()
            }
            MediaPlayer.Event.EncounteredError -> {
                isPlaying = false
                isBuffering = false
                onPlaybackStateChanged(false, false)
                onError("Unable to play this video source. Try switching HW/SW decoding or reopening.")
            }
        }
    }

    private fun scheduleTrackMetadataRefresh() {
        trackRefreshRunnable?.let { mainHandler.removeCallbacks(it) }
        val revision = mediaEvents.current()
        val r = Runnable {
            if (!released.get() && mediaEvents.accepts(revision)) {
                onTracksOrMetadataChanged()
            }
        }
        trackRefreshRunnable = r
        mainHandler.postDelayed(r, 250L)
    }

    private val output by lazy {
        VideoOutputBinding<VLCVideoLayout>(
            connected = { mediaPlayer.getVLCVout().areViewsAttached() },
            connect = { mediaPlayer.attachViews(it, null, true, false) },
            disconnect = { mediaPlayer.detachViews() }
        )
    }

    fun attachVideoLayout(layout: VLCVideoLayout) {
        if (released.get()) return
        output.layout = layout
        refreshVideoOutput()
    }

    fun startVideoOutput() {
        if (released.get()) return
        output.visible = true
        refreshVideoOutput()
    }

    fun stopVideoOutput() {
        if (released.get()) return
        output.visible = false
        output.detach()
    }

    fun refreshVideoOutput() {
        if (released.get() || !output.visible) return
        val layout = output.layout ?: return
        bindOutput()
        // Recheck after Android has restored the window or resized it for PiP.
        layout.post {
            if (released.get() || !output.visible || output.layout !== layout) return@post
            if (bindOutput()) {
                mediaPlayer.updateVideoSurfaces()
                mediaPlayer.setVideoTrackEnabled(true)
            } else {
                onError("Could not reconnect the video display. Reopen this video.")
            }
        }
    }

    private fun bindOutput(): Boolean {
        if (!output.ensureAttached()) return false
        pendingPlayRequest?.let { req ->
            pendingPlayRequest = null
            executePlayRequest(req)
        }
        return true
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
        if (released.get()) return
        val req = PlayRequest(
            uri = uri,
            hwAccel = hwAccel,
            resumePositionMs = resumePositionMs,
            externalSubtitlePath = externalSubtitlePath,
            subtitleDelayMs = subtitleDelayMs,
            audioDelayMs = audioDelayMs,
            playbackSpeed = playbackSpeed
        )
        // Disarm the previous input immediately, including when the output is
        // unavailable and the next input has not started yet.
        mediaEvents.advance()
        mediaPlayer.setEventListener(null)
        trackRefreshRunnable?.let { mainHandler.removeCallbacks(it) }
        playbackReady = false
        isPlaying = false
        if (!output.ensureAttached()) {
            runCatching { mediaPlayer.stop() }
            pendingPlayRequest = req
            return
        }
        pendingPlayRequest = null
        executePlayRequest(req)
    }

    private fun executePlayRequest(req: PlayRequest) {
        if (released.get()) return
        runCatching { mediaPlayer.stop() }
        runCatching { mediaPlayer.media = null }
        closeCurrentPfd()

        embeddedSubtitleIds = null
        externalSubtitleActive = false
        positionMs = req.resumePositionMs.coerceAtLeast(0L)
        durationMs = 0L
        isBuffering = true
        pendingSeekMs = req.resumePositionMs
        pendingTrack = req.externalSubtitlePath?.removePrefix("track:")?.toIntOrNull()
        pendingSubPath = req.externalSubtitlePath?.takeUnless { it.startsWith("track:") }
        pendingSubDelayMs = req.subtitleDelayMs
        pendingAudioDelayMs = req.audioDelayMs
        pendingSpeed = req.playbackSpeed
        onPlaybackStateChanged(false, true)

        try {
            val media: Media = if (req.uri.scheme.equals("content", ignoreCase = true)) {
                val pfd = runCatching { context.contentResolver.openFileDescriptor(req.uri, "r") }.getOrNull()
                if (pfd != null) {
                    currentPfd = pfd
                    Media(libVlc, pfd.fileDescriptor)
                } else {
                    Media(libVlc, req.uri)
                }
            } else {
                Media(libVlc, req.uri)
            }

            try {
                media.setHWDecoderEnabled(req.hwAccel, false)
                if (!req.hwAccel) media.addOption(":codec=avcodec,all")
                mediaPlayer.media = media
            } finally {
                media.release()
            }
            listenForMedia(mediaEvents.current())
            mediaPlayer.play()
        } catch (t: Throwable) {
            isBuffering = false
            isPlaying = false
            onPlaybackStateChanged(false, false)
            onError(t.message ?: "Failed to open video file.")
        }
    }

    fun togglePlayPause() {
        if (released.get()) return
        runCatching {
            if (mediaPlayer.isPlaying) {
                mediaPlayer.pause()
            } else {
                if (!bindOutput()) return
                mediaPlayer.play()
            }
        }
    }

    fun pause() {
        if (released.get()) return
        runCatching {
            if (mediaPlayer.isPlaying) {
                mediaPlayer.pause()
            }
        }
    }

    fun play() {
        if (released.get()) return
        runCatching {
            if (!mediaPlayer.isPlaying && bindOutput()) {
                mediaPlayer.play()
            }
        }
    }

    fun seekTo(ms: Long) {
        if (released.get()) return
        val clamped = if (durationMs > 0L) ms.coerceIn(0L, durationMs) else ms.coerceAtLeast(0L)
        positionMs = clamped
        runCatching { mediaPlayer.time = clamped }
        onPositionUpdated(positionMs, durationMs)
    }

    fun seekBy(deltaMs: Long) {
        seekTo(positionMs + deltaMs)
    }

    fun setPlaybackSpeed(speed: Float) {
        if (released.get()) return
        runCatching { mediaPlayer.rate = speed.coerceIn(0.25f, 3.0f) }
    }

    fun setAspectMode(mode: AspectMode) {
        if (released.get()) return
        runCatching {
            mediaPlayer.videoScale = when (mode) {
                AspectMode.BEST_FIT -> MediaPlayer.ScaleType.SURFACE_BEST_FIT
                AspectMode.FIT_SCREEN -> MediaPlayer.ScaleType.SURFACE_FIT_SCREEN
                AspectMode.FILL -> MediaPlayer.ScaleType.SURFACE_FILL
                AspectMode.RATIO_16_9 -> MediaPlayer.ScaleType.SURFACE_16_9
                AspectMode.RATIO_4_3 -> MediaPlayer.ScaleType.SURFACE_4_3
                AspectMode.ORIGINAL -> MediaPlayer.ScaleType.SURFACE_ORIGINAL
            }
        }
    }

    fun setVlcVolume(percent: Int) {
        if (released.get()) return
        runCatching { mediaPlayer.volume = percent.coerceIn(0, 200) }
    }

    fun getAudioTracks(): List<TrackOption> {
        if (released.get()) return emptyList()
        return runCatching {
            mediaPlayer.audioTracks?.map { TrackOption(it.id, it.name ?: "Track ${it.id}") } ?: emptyList()
        }.getOrDefault(emptyList())
    }

    fun getCurrentAudioTrackId(): Int {
        if (released.get()) return -1
        return runCatching { mediaPlayer.audioTrack }.getOrDefault(-1)
    }

    fun setAudioTrack(id: Int) {
        if (released.get()) return
        runCatching { mediaPlayer.setAudioTrack(id) }
    }

    private fun rawSubtitleTracks(): List<TrackOption> {
        if (released.get()) return emptyList()
        return runCatching {
            mediaPlayer.spuTracks?.map { TrackOption(it.id, it.name ?: "Subtitle ${it.id}") } ?: emptyList()
        }.getOrDefault(emptyList())
    }

    fun getSubtitleTracks(): List<TrackOption> {
        val tracks = rawSubtitleTracks()
        val embedded = embeddedSubtitleIds ?: return tracks
        val current = if (externalSubtitleActive) getCurrentSubtitleTrackId() else -1
        return tracks.filter { it.id < 0 || it.id in embedded || it.id == current }
    }

    fun canPersistSubtitleTrack(id: Int): Boolean =
        id == -1 || (id >= 0 && (embeddedSubtitleIds?.contains(id)
            ?: rawSubtitleTracks().any { it.id == id }))

    fun hasStartedPlayback(): Boolean = playbackReady

    fun getCurrentSubtitleTrackId(): Int {
        if (released.get()) return -1
        return runCatching { mediaPlayer.spuTrack }.getOrDefault(-1)
    }

    fun setSubtitleTrack(id: Int): Boolean {
        if (released.get()) return false
        pendingPlayRequest?.let {
            pendingPlayRequest = it.copy(externalSubtitlePath = "track:$id")
            return true
        }
        if (playbackReady && !runCatching { mediaPlayer.setSpuTrack(id) }.getOrDefault(false) &&
            getCurrentSubtitleTrackId() != id
        ) return false
        pendingSubPath = null
        externalSubtitleActive = false
        pendingTrack = if (playbackReady) null else id
        scheduleTrackMetadataRefresh()
        return true
    }

    fun attachExternalSubtitle(file: File): Boolean {
        if (released.get() || !file.exists()) return false
        pendingPlayRequest?.let {
            pendingPlayRequest = it.copy(externalSubtitlePath = file.absolutePath, subtitleDelayMs = 0L)
            return true
        }
        if (!playbackReady) {
            pendingSubPath = file.absolutePath
            pendingTrack = null
            return true
        }
        return addExternalSubtitle(file)
    }

    private fun addExternalSubtitle(file: File): Boolean = runCatching {
        val baseline = embeddedSubtitleIds ?: rawSubtitleTracks().map { it.id }.toSet()
        val ok = mediaPlayer.addSlave(IMedia.Slave.Type.Subtitle, Uri.fromFile(file), true)
        if (ok) {
            embeddedSubtitleIds = baseline
            externalSubtitleActive = true
        }
        scheduleTrackMetadataRefresh()
        ok
    }.getOrDefault(false)

    fun setSubtitleDelayMs(delayMs: Long) {
        if (released.get()) return
        pendingPlayRequest?.let {
            pendingPlayRequest = it.copy(subtitleDelayMs = delayMs)
            return
        }
        if (!playbackReady) {
            pendingSubDelayMs = delayMs
        } else {
            pendingSubDelayMs = null
            runCatching { mediaPlayer.setSpuDelay(delayMs * 1000L) }
        }
    }

    fun setAudioDelayMs(delayMs: Long) {
        if (released.get()) return
        runCatching { mediaPlayer.setAudioDelay(delayMs * 1000L) }
    }

    fun getVideoMetadata(): Triple<Int, Int, Double?> {
        if (released.get()) return Triple(0, 0, null)
        val track = runCatching { mediaPlayer.currentVideoTrack }.getOrNull() ?: return Triple(0, 0, null)
        val fps = if (track.frameRateDen > 0 && track.frameRateNum > 0) {
            track.frameRateNum.toDouble() / track.frameRateDen.toDouble()
        } else null
        return Triple(track.width, track.height, fps)
    }

    fun release() {
        if (!released.compareAndSet(false, true)) return
        mainHandler.removeCallbacksAndMessages(null)
        pendingPlayRequest = null
        runCatching { mediaPlayer.setEventListener(null) }
        runCatching { mediaPlayer.stop() }
        runCatching { mediaPlayer.media = null }
        output.detach()
        output.layout = null
        runCatching { mediaPlayer.release() }
        runCatching { libVlc.release() }
        closeCurrentPfd()
    }

    private fun closeCurrentPfd() {
        runCatching { currentPfd?.close() }
        currentPfd = null
    }
}
