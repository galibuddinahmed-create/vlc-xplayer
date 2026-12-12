package com.vlcxplayer.app.ui.player

import com.vlcxplayer.app.data.subtitle.SubtitleCue
import org.junit.Assert.assertEquals
import org.junit.Test

class NearbySubtitleDialogueTest {
    private fun cues(count: Int) = List(count) {
        SubtitleCue(it + 1, it * 1000L, it * 1000L + 500L, "Line ${it + 1}")
    }

    @Test fun denseDialoguePutsTheCurrentCueFirst() {
        val options = nearbyDialogue(cues(100), 47_200L, 0L)
        assertEquals(15, options.size)
        assertEquals(48, options.first().index)
    }

    @Test fun selectionAccountsForExistingDelay() {
        val options = nearbyDialogue(cues(100), 47_200L, 2_000L)
        assertEquals(46, options.first().index)
    }

    @Test fun creditsAndLongGapsUseNearestNotFirst() {
        assertEquals(100, nearbyDialogue(cues(100), 240_000L, 0L).first().index)
        assertEquals(emptyList<SubtitleCue>(), nearbyDialogue(emptyList(), 10_000L, 0L))
    }
}
