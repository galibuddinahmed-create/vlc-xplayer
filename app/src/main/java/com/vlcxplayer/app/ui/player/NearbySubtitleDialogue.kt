package com.vlcxplayer.app.ui.player

import com.vlcxplayer.app.data.subtitle.SubtitleCue

/** Show likely dialogue first, with the captured delay accounted for, without reordering during playback. */
internal fun nearbyDialogue(cues: List<SubtitleCue>, positionMs: Long, appliedDelayMs: Long): List<SubtitleCue> {
    val subtitleTime = (positionMs - appliedDelayMs).coerceAtLeast(0L)
    return cues.sortedWith(
        compareBy<SubtitleCue> {
            when {
                subtitleTime < it.startMs -> it.startMs - subtitleTime
                subtitleTime > it.endMs -> subtitleTime - it.endMs
                else -> 0L
            }
        }.thenBy { it.startMs > subtitleTime }
            .thenByDescending { it.startMs }
    ).take(15)
}
