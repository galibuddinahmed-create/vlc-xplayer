package com.vlcxplayer.app.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VolumeGestureTest {
    @Test fun tinyMovementAccumulates() {
        val gesture = VolumeGesture()
        gesture.begin(5, 10)
        val target = List(60) { gesture.adjust(0.002f, 10) }.last()
        assertTrue(target.displayPercent > 50)
        assertTrue(target.systemStep > 5)
    }

    @Test fun aNewGestureStartsAtHardwareVolume() {
        val gesture = VolumeGesture()
        gesture.begin(3, 10)
        assertEquals(30, gesture.adjust(0f, 10).displayPercent)
        gesture.begin(7, 10)
        assertEquals(70, gesture.adjust(0f, 10).displayPercent)
    }

    @Test fun hardwareVolumeChangesExitBoost() {
        val gesture = VolumeGesture()
        gesture.begin(10, 10)
        assertEquals(200, gesture.adjust(1f, 10).vlcPercent)
        gesture.begin(10, 10)
        assertEquals(200, gesture.adjust(0f, 10).vlcPercent)
        gesture.begin(8, 10)
        assertEquals(100, gesture.adjust(0f, 10).vlcPercent)
    }

    @Test fun nextVideoDropsBoostWithoutChangingSystemVolume() {
        val gesture = VolumeGesture()
        gesture.begin(10, 10)
        assertEquals(200, gesture.adjust(1f, 10).vlcPercent)
        gesture.reset(8, 10)
        val target = gesture.adjust(0f, 10)
        assertEquals(100, target.vlcPercent)
        assertEquals(8, target.systemStep)
    }
}
