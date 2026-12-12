package com.vlcxplayer.app.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerRevisionsTest {
    @Test fun oldListenerCannotConsumeNextPlaybackState() {
        val fence = PlaybackEventFence()
        val original = fence.advance()
        val oldListener = { fence.accepts(original) }
        assertTrue(oldListener())
        val next = fence.advance()
        assertFalse(oldListener())
        assertTrue(fence.accepts(next))
    }

    @Test fun manualDelayDuringDownloadTakesPrecedenceWithoutEndingDownload() {
        val edits = ManualSubtitleDelayEdits()
        val operation = edits.snapshot()
        assertEquals(0L, edits.delayForNewSubtitle(operation, 400L))
        edits.recordEdit()
        assertTrue(edits.changedSince(operation))
        assertEquals(-350L, edits.delayForNewSubtitle(operation, -350L))
    }

    @Test fun explicitManualResetAlsoSupersedesCalibration() {
        val edits = ManualSubtitleDelayEdits()
        val calibration = edits.snapshot()
        edits.recordEdit()
        assertTrue(edits.changedSince(calibration))
        assertEquals(0L, edits.delayForNewSubtitle(calibration, 0L))
    }
}
