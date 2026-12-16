package com.vlcxplayer.app.ui.player

import com.vlcxplayer.app.player.ActiveSheet
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerGestureHudVisibilityTest {

    @Test
    fun centerTransportButtonsHideDuringSeekBrightnessAndVolumeGestures() {
        assertTrue(shouldShowCenterTransport(upNextInSeconds = null, gestureMode = GestureMode.NONE))
        assertFalse(shouldShowCenterTransport(upNextInSeconds = null, gestureMode = GestureMode.SEEK))
        assertFalse(shouldShowCenterTransport(upNextInSeconds = null, gestureMode = GestureMode.BRIGHTNESS))
        assertFalse(shouldShowCenterTransport(upNextInSeconds = null, gestureMode = GestureMode.VOLUME))
        assertFalse(shouldShowCenterTransport(upNextInSeconds = 5, gestureMode = GestureMode.NONE))
        assertFalse(shouldShowCenterTransport(upNextInSeconds = 5, gestureMode = GestureMode.SEEK))
    }

    @Test
    fun upNextBannerMovesOutOfCenterWheneverDragGestureIsActive() {
        assertFalse(shouldUseCompactUpNext(isLocked = false, activeSheet = ActiveSheet.NONE, gestureMode = GestureMode.NONE))
        assertTrue(shouldUseCompactUpNext(isLocked = false, activeSheet = ActiveSheet.NONE, gestureMode = GestureMode.SEEK))
        assertTrue(shouldUseCompactUpNext(isLocked = false, activeSheet = ActiveSheet.NONE, gestureMode = GestureMode.BRIGHTNESS))
        assertTrue(shouldUseCompactUpNext(isLocked = false, activeSheet = ActiveSheet.NONE, gestureMode = GestureMode.VOLUME))
        assertTrue(shouldUseCompactUpNext(isLocked = true, activeSheet = ActiveSheet.NONE, gestureMode = GestureMode.NONE))
        assertTrue(shouldUseCompactUpNext(isLocked = false, activeSheet = ActiveSheet.SUBTITLES, gestureMode = GestureMode.NONE))
    }
}
