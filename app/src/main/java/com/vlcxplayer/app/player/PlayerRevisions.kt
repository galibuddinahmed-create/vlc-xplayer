package com.vlcxplayer.app.player

import java.util.concurrent.atomic.AtomicLong

/** The listener, not a late callback, decides which playback owns an event. */
internal class PlaybackEventFence {
    private val generation = AtomicLong()
    fun advance(): Long = generation.incrementAndGet()
    fun current(): Long = generation.get()
    fun accepts(captured: Long): Boolean = captured == generation.get()
}

/** On the UI thread, manual edits supersede a worker's default delay without cancelling it. */
internal class ManualSubtitleDelayEdits {
    private var revision = 0L
    fun recordEdit() { revision++ }
    fun snapshot(): Long = revision
    fun changedSince(snapshot: Long): Boolean = snapshot != revision
    fun delayForNewSubtitle(snapshot: Long, manualDelayMs: Long): Long =
        if (changedSince(snapshot)) manualDelayMs else 0L
}


/** VLC reports seeking asynchronously; a late progress event must not erase a new checkpoint. */
internal class SeekCheckpoint {
    private var target: Long? = null
    private var requestedAt = 0L

    fun request(positionMs: Long, now: Long) {
        target = positionMs
        requestedAt = now
    }

    fun onNativePosition(positionMs: Long, now: Long) {
        val requested = target ?: return
        if (now - requestedAt >= 10_000L || kotlin.math.abs(positionMs - requested) <= 300L) clear()
    }

    fun position(nativePositionMs: Long, now: Long): Long =
        target?.takeIf { now - requestedAt < 10_000L } ?: nativePositionMs

    fun clear() { target = null }
}


/** Viewing preferences and a session override must never share the persisted value. */
internal class EpisodeSpeed {
    var checkpointSpeed: Float = 1f
        private set
    private var sessionSpeed: Float? = null

    fun startEpisode(savedSpeed: Float?, seriesSpeed: Float? = null): Float {
        checkpointSpeed = savedSpeed ?: seriesSpeed ?: 1f
        return sessionSpeed ?: checkpointSpeed.also { sessionSpeed = it }
    }

    fun setSessionSpeed(speed: Float) { sessionSpeed = speed }
    fun resetSession() { sessionSpeed = null }
}

internal fun mayPlayInBackground(vault: Boolean, enabled: Boolean, serviceRunning: Boolean): Boolean =
    !vault && enabled && serviceRunning

internal fun embeddedIdsFromSource(baseline: Set<Int>, sourceTextTrackIds: Iterable<Int>): Set<Int> =
    baseline + sourceTextTrackIds.filter { it >= 0 }
