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

    @Test
    fun systemGestureEdgeExcludesNotificationShadeAndNavSwipes() {
        val w = 2400f
        val h = 1080f
        assertTrue(isInsideSystemGestureEdge(1800f, 30f, w, h, topMarginPx = 120f, bottomMarginPx = 100f, sideMarginPx = 60f))
        assertTrue(isInsideSystemGestureEdge(1800f, 1020f, w, h, topMarginPx = 120f, bottomMarginPx = 100f, sideMarginPx = 60f))
        assertTrue(isInsideSystemGestureEdge(20f, 500f, w, h, topMarginPx = 120f, bottomMarginPx = 100f, sideMarginPx = 60f))
        assertTrue(isInsideSystemGestureEdge(2370f, 500f, w, h, topMarginPx = 120f, bottomMarginPx = 100f, sideMarginPx = 60f))
        assertFalse(isInsideSystemGestureEdge(1800f, 540f, w, h, topMarginPx = 120f, bottomMarginPx = 100f, sideMarginPx = 60f))
    }
}
