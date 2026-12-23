package com.vlcxplayer.app.player

import android.content.Context
import android.content.res.AssetFileDescriptor
import android.os.CancellationSignal
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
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
    private val requestAudioFocus: () -> Boolean,
    private val onAudioFocusDenied: () -> Unit,
    private val onBufferingProgress: (Int?) -> Unit,
    private val onPositionUpdated: (posMs: Long, durMs: Long) -> Unit,
    private val onSeekabilityChanged: (Boolean) -> Unit,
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

    private val openScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var openJob: Job? = null
    private var currentAsset: AssetFileDescriptor? = null
    private var readyAsset: AssetFileDescriptor? = null
    private var resolvingContent = false
    private var hostActive = false
    private var audioWithoutVideoOutput = false
    private var videoOutputAttached = false
    private var nativeInputStarted = false
    private var needsVideoRebind = false
    private var resumeOpeningInput = false
    private var pauseWhenReady = false
    private var requestedVolumePercent = 100
    private var aspect = AspectMode.BEST_FIT
    private var seekable = false
    private var pendingAudioTrack: TrackOption? = null
    private var pendingPlayRequest: PlayRequest? = null

    private val mediaEvents = PlaybackEventFence()
    private var playbackReady = false
    private var pendingTrack: Int? = null
    // addSlave exposes ephemeral track IDs. Only IDs present before the first
    // app-managed sidecar are safe to offer as reusable embedded selections.
    private var embeddedSubtitleIds: Set<Int>? = null
    private var externalSubtitleActive = false
    private var pendingSeekMs: Long = 0L
    private val seekCheckpoint = SeekCheckpoint()
    private var pendingSubPath: String? = null
    private var pendingSubDelayMs: Long? = null
    private var pendingAudioDelayMs: Long? = null
    private var pendingSpeed: Float? = null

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
        val playbackSpeed: Float,
        val audioTrack: TrackOption?,
        val subtitleOptions: List<String>
    )

    init {
        val options = arrayListOf(
            // Velo selects sidecars. VLC's directory scan can load every sibling SRT.
            "--no-sub-autodetect-file",
            "--rtsp-tcp",
            "--network-caching=1500",
            "--file-caching=600",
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
                onBufferingProgress(null)
                isBuffering = true
                onPlaybackStateChanged(isPlaying, true)
            }
            MediaPlayer.Event.Buffering -> {
                val nowBuffering = bufferingVal < 99.5f
                onBufferingProgress(bufferingVal.toInt().coerceIn(0, 100).takeIf { nowBuffering && bufferingVal.isFinite() })
                if (nowBuffering != isBuffering) {
                    isBuffering = nowBuffering
                    onPlaybackStateChanged(isPlaying, nowBuffering)
                }
            }
            MediaPlayer.Event.Playing -> {
                if (!hostActive) {
                    resumeOpeningInput = !playbackReady && !pauseWhenReady
                    runCatching { mediaPlayer.pause() }
                    return
                }
                isPlaying = true
                isBuffering = false
                playbackReady = true
                updateSeekability()
                restoreAudioTrack()
                applyStartupOption("length") {
                    val len = mediaPlayer.length
                    if (len > 0L) durationMs = len
                }
                applyStartupOption("seek", ::applyPendingSeek)
                pendingSpeed?.let {
                    pendingSpeed = null
                    applyStartupOption("rate") { mediaPlayer.rate = it }
                }
                pendingAudioDelayMs?.let {
                    pendingAudioDelayMs = null
                    applyStartupOption("audio delay") { mediaPlayer.setAudioDelay(it * 1000L) }
                }
                pendingSubPath?.let { path ->
                    pendingSubPath = null
                    if (!File(path).isFile || !addExternalSubtitle(File(path))) onQueuedSubtitleFailed(path)
                }
                pendingTrack?.let {
                    pendingTrack = null
                    applyStartupOption("subtitle track") { mediaPlayer.setSpuTrack(it) }
                }
                pendingSubDelayMs?.let {
                    pendingSubDelayMs = null
                    applyStartupOption("subtitle delay") { mediaPlayer.setSpuDelay(it * 1000L) }
                }
                applyStartupOption("aspect") { setAspectMode(aspect) }
                applyStartupOption("volume") { mediaPlayer.volume = if (pauseWhenReady) 0 else requestedVolumePercent }
                onBufferingProgress(null)
                if (pauseWhenReady) {
                    isPlaying = false
                    runCatching { mediaPlayer.pause() }
                }
                onPlaybackStateChanged(isPlaying, false)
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
                seekCheckpoint.onNativePosition(positionMs, SystemClock.elapsedRealtime())
                if (isBuffering) {
                    isBuffering = false
                    onPlaybackStateChanged(isPlaying, false)
                }
                onPositionUpdated(positionMs, durationMs)
            }
            MediaPlayer.Event.LengthChanged -> {
                if (lenVal > 0L) {
                    durationMs = lenVal
                    applyPendingSeek()
                    onPositionUpdated(positionMs, durationMs)
                }
            }
            MediaPlayer.Event.SeekableChanged -> {
                updateSeekability()
                applyPendingSeek()
            }
            MediaPlayer.Event.ESAdded -> {
                extendEmbeddedSubtitleBaseline()
                scheduleTrackMetadataRefresh()
            }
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

    private fun applyStartupOption(option: String, apply: () -> Unit) {
        runCatching(apply).onFailure {
            // Do not log a URI, title, or the native exception message.
            Log.w("VeloPlayer", "Could not apply startup " + option)
        }
    }

    private fun scheduleTrackMetadataRefresh() {
        trackRefreshRunnable?.let { mainHandler.removeCallbacks(it) }
        val revision = mediaEvents.current()
        val r = Runnable {
            if (!released.get() && mediaEvents.accepts(revision)) {
                restoreAudioTrack()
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
        if (nativeInputStarted) needsVideoRebind = true
        output.visible = false
        videoOutputAttached = false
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
                if (!videoOutputAttached) return@post
                runCatching { mediaPlayer.updateVideoSurfaces() }
                if (needsVideoRebind && hostActive && nativeInputStarted && playbackReady &&
                    layout.isAttachedToWindow && layout.width > 0 && layout.height > 0
                ) {
                    needsVideoRebind = false
                    runCatching {
                        mediaPlayer.setVideoTrackEnabled(false)
                        mediaPlayer.setVideoTrackEnabled(true)
                        mediaPlayer.updateVideoSurfaces()
                        if (!mediaPlayer.isPlaying && seekable && durationMs > 0L) {
                            val pos = positionForCheckpoint().coerceIn(0L, durationMs)
                            mediaPlayer.setTime(pos, false)
                        }
                    }
                } else {
                    runCatching { mediaPlayer.setVideoTrackEnabled(true) }
                }
            } else {
                onError("Could not reconnect the video display. Reopen this video.")
            }
        }
    }

    fun setHostPlaybackActive(active: Boolean) {
        if (released.get()) return
        hostActive = active
        if (active) {
            refreshVideoOutput()
        } else if (nativeInputStarted) {
            resumeOpeningInput = resumeOpeningInput || (!playbackReady && !pauseWhenReady)
            runCatching { mediaPlayer.pause() }
            isPlaying = false
            onPlaybackStateChanged(false, isBuffering)
        }
    }

    fun setAudioWithoutVideoOutput(allowed: Boolean) {
        audioWithoutVideoOutput = allowed
        if (allowed && hostActive) bindOutput()
    }

    private fun bindOutput(): Boolean {
        val attached = output.ensureAttached()
        videoOutputAttached = attached
        if (!attached && !audioWithoutVideoOutput) return false
        if (hostActive && !resolvingContent) pendingPlayRequest?.let { req ->
            val asset = readyAsset
            readyAsset = null
            pendingPlayRequest = null
            executePlayRequest(req, asset)
        }
        if (hostActive && resumeOpeningInput && nativeInputStarted && !pauseWhenReady) {
            resumeOpeningInput = false
            startNativePlayback()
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
        playbackSpeed: Float = 1.0f,
        paused: Boolean = false,
        audioTrack: TrackOption? = null,
        subtitleOptions: List<String> = emptyList()
    ) {
        if (released.get()) return
        val req = PlayRequest(uri, hwAccel, resumePositionMs, externalSubtitlePath,
            subtitleDelayMs, audioDelayMs, playbackSpeed, audioTrack, subtitleOptions)
        clearInput()
        val revision = mediaEvents.current()
        pendingPlayRequest = req
        positionMs = resumePositionMs.coerceAtLeast(0L)
        pauseWhenReady = paused
        isBuffering = true
        onSeekabilityChanged(false)
        onBufferingProgress(null)
        onPlaybackStateChanged(false, true)
        resolvingContent = uri.scheme.equals("content", ignoreCase = true)
        if (!resolvingContent) {
            bindOutput()
            return
        }
        openJob = openScope.launch {
            val result = openAsset(uri)
            if (released.get() || !mediaEvents.accepts(revision)) {
                closeAsset(result.getOrNull())
                return@launch
            }
            resolvingContent = false
            val asset = result.getOrElse {
                failOpen(if (it is SecurityException) "File access expired. Open the video again from the picker."
                    else if (it is ProviderSlice) "This provider offers only part of a file. Save a full local copy and open it in Velo."
                    else "Could not open the video from its file provider.")
                return@launch
            }
            // The LibVLC FD input is unrestricted. A provider slice must never
            // be played as a whole file, which could display unrelated bytes.
            readyAsset = asset
            bindOutput()
        }
    }

    /** Stop the old input immediately, before the title/database/provider for the next one is ready. */
    fun clearInput() {
        if (released.get()) return
        mediaEvents.advance()
        mediaPlayer.setEventListener(null)
        trackRefreshRunnable?.let { mainHandler.removeCallbacks(it) }
        openJob?.cancel()
        openJob = null
        resolvingContent = false
        pendingPlayRequest = null
        closeAsset(readyAsset)
        readyAsset = null
        runCatching { mediaPlayer.stop() }
        runCatching { mediaPlayer.media = null }
        closeAsset(currentAsset)
        currentAsset = null
        nativeInputStarted = false
        needsVideoRebind = false
        playbackReady = false
        resumeOpeningInput = false
        isPlaying = false
        seekable = false
        seekCheckpoint.clear()
        pendingSeekMs = 0L
        positionMs = 0L
        durationMs = 0L
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private suspend fun openAsset(uri: Uri): Result<AssetFileDescriptor> =
        suspendCancellableCoroutine { completion ->
            val signal = CancellationSignal()
            val worker = openScope.launch(Dispatchers.IO) {
                val result = runCatching {
                    val asset = context.contentResolver.openAssetFileDescriptor(uri, "r", signal)
                        ?: error("Provider did not return a descriptor")
                    try {
                        val length = asset.declaredLength
                        if (asset.startOffset != 0L ||
                            (length >= 0L && length != asset.parcelFileDescriptor.statSize)
                        ) throw ProviderSlice()
                        asset
                    } catch (error: Throwable) {
                        closeAsset(asset)
                        throw error
                    }
                }
                completion.resume(result) { _, discarded, _ -> closeAsset(discarded.getOrNull()) }
            }
            completion.invokeOnCancellation {
                worker.cancel()
                runCatching { signal.cancel() }
            }
        }

    private class ProviderSlice : Exception()

    private fun failOpen(message: String) {
        pendingPlayRequest = null
        isBuffering = false
        onPlaybackStateChanged(false, false)
        onError(message)
    }

    private fun executePlayRequest(req: PlayRequest, asset: AssetFileDescriptor?) {
        if (released.get()) {
            closeAsset(asset)
            return
        }
        currentAsset = asset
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
        pendingAudioTrack = req.audioTrack
        onPlaybackStateChanged(false, true)

        try {
            val media = if (asset != null) Media(libVlc, asset.fileDescriptor) else Media(libVlc, req.uri)
            try {
                media.setHWDecoderEnabled(req.hwAccel, false)
                if (!req.hwAccel) media.addOption(":codec=avcodec,all")
                req.subtitleOptions.forEach { option ->
                    media.addOption(":" + option.removePrefix("--").removePrefix(":"))
                }
                mediaPlayer.media = media
            } finally {
                media.release()
            }
            listenForMedia(mediaEvents.current())
            nativeInputStarted = true
            startNativePlayback(primePaused = pauseWhenReady)
        } catch (t: Throwable) {
            nativeInputStarted = false
            runCatching { mediaPlayer.media = null }
            closeAsset(currentAsset)
            currentAsset = null
            isBuffering = false
            isPlaying = false
            onPlaybackStateChanged(false, false)
            onError(t.message ?: "Failed to open video file.")
        }
    }

    private fun ensurePlaybackAudioFocus(pauseIfDenied: Boolean = false): Boolean {
        if (requestAudioFocus()) return true
        pauseWhenReady = true
        if (pauseIfDenied) runCatching { mediaPlayer.pause() }
        isPlaying = false
        isBuffering = false
        onBufferingProgress(null)
        onPlaybackStateChanged(false, false)
        onAudioFocusDenied()
        return false
    }

    private fun startNativePlayback(primePaused: Boolean = false): Boolean {
        if (!hostActive || !nativeInputStarted || released.get()) return false
        if (!primePaused && !ensurePlaybackAudioFocus()) return false
        if (primePaused) mediaPlayer.volume = 0 else mediaPlayer.volume = requestedVolumePercent
        mediaPlayer.play()
        return true
    }

    fun togglePlayPause() {
        if (released.get() || !hostActive) return
        if (!playbackReady && (pendingPlayRequest != null || nativeInputStarted)) {
            if (pauseWhenReady) play() else pause()
        } else if (isPlaying) pause() else play()
    }

    fun pause() {
        if (released.get()) return
        pauseWhenReady = true
        resumeOpeningInput = false
        if (nativeInputStarted) runCatching { mediaPlayer.pause() }
        isPlaying = false
        onPlaybackStateChanged(false, isBuffering)
    }

    fun play() {
        if (released.get() || !hostActive) return
        pauseWhenReady = false
        runCatching {
            if (bindOutput() && nativeInputStarted && !pauseWhenReady) {
                if (needsVideoRebind && output.visible) refreshVideoOutput()
                if (!mediaPlayer.isPlaying) {
                    startNativePlayback()
                } else if (ensurePlaybackAudioFocus(pauseIfDenied = true)) {
                    mediaPlayer.volume = requestedVolumePercent
                }
            }
        }
    }

    private fun updateSeekability() {
        val next = nativeInputStarted && runCatching { mediaPlayer.isSeekable }.getOrDefault(false)
        if (seekable != next) {
            seekable = next
            onSeekabilityChanged(next)
        }
    }

    private fun applyPendingSeek() {
        if (!hostActive || !seekable || durationMs <= 0L) return
        val restore = pendingSeekMs
        pendingSeekMs = 0L
        if (restore > 0L && restore < durationMs && !seekTo(restore)) {
            pendingSeekMs = restore
        }
    }

    fun seekTo(ms: Long): Boolean {
        if (released.get() || !hostActive || !seekable || durationMs <= 0L ||
            !runCatching { mediaPlayer.isSeekable }.getOrDefault(false)
        ) return false
        pendingSeekMs = 0L
        return runCatching {
            val target = ms.coerceIn(0L, durationMs)
            if (mediaPlayer.setTime(target) < 0L) return false
            seekCheckpoint.request(target, SystemClock.elapsedRealtime())
            true
        }.getOrDefault(false)
    }

    fun positionForCheckpoint(): Long =
        seekCheckpoint.position(positionMs, SystemClock.elapsedRealtime())

    fun seekBy(deltaMs: Long): Boolean = seekTo(positionForCheckpoint() + deltaMs)

    fun setPlaybackSpeed(speed: Float) {
        if (released.get()) return
        val bounded = speed.coerceIn(0.25f, 3.0f)
        pendingPlayRequest?.let {
            pendingPlayRequest = it.copy(playbackSpeed = bounded)
            return
        }
        if (!playbackReady) pendingSpeed = bounded
        else runCatching { mediaPlayer.rate = bounded }
    }

    fun setAspectMode(mode: AspectMode) {
        aspect = mode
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
        requestedVolumePercent = percent.coerceIn(0, 200)
        if (!pauseWhenReady) runCatching { mediaPlayer.volume = requestedVolumePercent }
    }

    fun getChapters(): List<ChapterOption> {
        if (released.get() || !playbackReady) return emptyList()
        return runCatching {
            mediaPlayer.getChapters(-1).orEmpty().take(250).mapIndexedNotNull { index, chapter ->
                if (chapter.timeOffset < 0L) null
                else ChapterOption(chapter.name?.takeIf { it.isNotBlank() } ?: "Chapter ${index + 1}", chapter.timeOffset)
            }
        }.getOrDefault(emptyList())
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

    fun setAudioTrack(track: TrackOption) {
        if (released.get()) return
        pendingPlayRequest?.let {
            pendingPlayRequest = it.copy(audioTrack = track)
            return
        }
        pendingAudioTrack = track
        if (playbackReady) restoreAudioTrack()
    }

    private fun restoreAudioTrack() {
        val wanted = pendingAudioTrack ?: return
        val tracks = getAudioTracks()
        val restored = tracks.firstOrNull { it.id == wanted.id && it.name == wanted.name }
            ?: tracks.filter { it.name == wanted.name }.singleOrNull()
            ?: return
        if (getCurrentAudioTrackId() == restored.id ||
            runCatching { mediaPlayer.setAudioTrack(restored.id) }.getOrDefault(false)
        ) pendingAudioTrack = null
    }

    private fun extendEmbeddedSubtitleBaseline() {
        val baseline = embeddedSubtitleIds ?: return
        val source = runCatching { mediaPlayer.media }.getOrNull() ?: return
        try {
            // The source container, not the player's current slave list, is
            // authoritative when a track appears after an external file loaded.
            val sourceTextIds = (0 until source.trackCount.coerceIn(0, 256)).mapNotNull { index ->
                source.getTrack(index)?.takeIf { it.type == IMedia.Track.Type.Text }?.id
            }
            embeddedSubtitleIds = embeddedIdsFromSource(baseline, sourceTextIds)
        } catch (_: RuntimeException) {
            // Unknown IDs remain transient. Don't save a sidecar ID as embedded.
        } finally {
            source.release()
        }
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

    fun isPlayRequested(): Boolean = !pauseWhenReady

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
            extendEmbeddedSubtitleBaseline()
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
        pendingPlayRequest?.let {
            pendingPlayRequest = it.copy(audioDelayMs = delayMs)
            return
        }
        if (!playbackReady) pendingAudioDelayMs = delayMs
        else runCatching { mediaPlayer.setAudioDelay(delayMs * 1000L) }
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
        openScope.cancel()
        closeAsset(readyAsset)
        readyAsset = null
        pendingPlayRequest = null
        runCatching { mediaPlayer.setEventListener(null) }
        runCatching { mediaPlayer.stop() }
        runCatching { mediaPlayer.media = null }
        output.detach()
        output.layout = null
        runCatching { mediaPlayer.release() }
        runCatching { libVlc.release() }
        closeAsset(currentAsset)
        currentAsset = null
    }

    private fun closeAsset(asset: AssetFileDescriptor?) {
        runCatching { asset?.close() }
    }
}
