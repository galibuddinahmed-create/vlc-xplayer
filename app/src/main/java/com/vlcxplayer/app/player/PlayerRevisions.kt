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
