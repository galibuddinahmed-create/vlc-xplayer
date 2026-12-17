package com.vlcxplayer.app.player

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerControlsVisibilityTest {

    @Test
    fun bufferingWhilePlayingDoesNotRevealHiddenControls() {
        assertFalse(shouldShowControlsOnPlaybackState(playing = true, currentVisible = false))
        assertTrue(shouldShowControlsOnPlaybackState(playing = true, currentVisible = true))
    }

    @Test
    fun pausedStateAlwaysShowsControls() {
        assertTrue(shouldShowControlsOnPlaybackState(playing = false, currentVisible = false))
        assertTrue(shouldShowControlsOnPlaybackState(playing = false, currentVisible = true))
    }
}
