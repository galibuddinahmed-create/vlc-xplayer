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

    @Test fun seekThenExitUsesRequestedTimeUntilVlcCatchesUp() {
        val seek = SeekCheckpoint()
        seek.request(120_000L, 1_000L)
        seek.onNativePosition(59_800L, 1_100L)
        assertEquals(120_000L, seek.position(59_800L, 1_101L))
        seek.onNativePosition(120_200L, 1_300L)
        assertEquals(120_200L, seek.position(120_200L, 1_301L))
    }

    @Test fun repeatSeekUsesLatestTargetAndNeverLeaksIntoNextMedia() {
        val seek = SeekCheckpoint()
        seek.request(20_000L, 500L)
        seek.request(seek.position(10_000L, 525L) + 10_000L, 525L)
        seek.onNativePosition(20_000L, 550L)
        assertEquals(30_000L, seek.position(20_000L, 550L))
        seek.clear()
        assertEquals(7_000L, seek.position(7_000L, 575L))
    }

    @Test fun oldUnconfirmedSeekDoesNotOverrideReportedPlaybackForever() {
        val seek = SeekCheckpoint()
        seek.request(120_000L, 0L)
        assertEquals(65_000L, seek.position(65_000L, 10_001L))
    }

    @Test fun inheritedAndExplicitSessionSpeedNeverReplaceEpisodeCheckpointSpeed() {
        val speed = EpisodeSpeed()
        assertEquals(1.25f, speed.startEpisode(1.25f))
        assertEquals(1.25f, speed.startEpisode(0.75f))
        assertEquals(0.75f, speed.checkpointSpeed)
        speed.setSessionSpeed(2f)
        assertEquals(2f, speed.startEpisode(null, 1.5f))
        assertEquals(1.5f, speed.checkpointSpeed)
        speed.resetSession()
        assertEquals(0.75f, speed.startEpisode(0.75f, 1.5f))
    }

    @Test fun privateOrDisabledBackgroundPlaybackCannotUseEvenAnActiveService() {
        assertFalse(mayPlayInBackground(vault = true, enabled = true, serviceRunning = true))
        assertFalse(mayPlayInBackground(vault = false, enabled = false, serviceRunning = true))
        assertFalse(mayPlayInBackground(vault = false, enabled = true, serviceRunning = false))
        assertTrue(mayPlayInBackground(vault = false, enabled = true, serviceRunning = true))
    }

    @Test fun lateEmbeddedTracksExtendBaselineWithoutNegativeControlIds() {
        assertEquals(setOf(2, 4, 17), embeddedIdsFromSource(setOf(2, 4), listOf(-1, 4, 17)))
    }
}
