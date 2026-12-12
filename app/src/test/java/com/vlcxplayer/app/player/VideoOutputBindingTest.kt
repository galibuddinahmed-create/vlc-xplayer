package com.vlcxplayer.app.player

import org.junit.Assert.*
import org.junit.Test

class VideoOutputBindingTest {
    private var nativeSurface = false
    private var attaches = 0
    private var detaches = 0
    private var fail = false
    private val output = VideoOutputBinding<Any>(
        connected = { nativeSurface },
        connect = {
            attaches++
            check(!fail)
            nativeSurface = true
        },
        disconnect = { detaches++; nativeSurface = false }
    ).apply { layout = Any(); visible = true }

    @Test fun sameLayoutSurvivesSurfaceLoss() {
        assertTrue(output.ensureAttached())
        nativeSurface = false
        assertTrue(output.ensureAttached())
        assertEquals(2, attaches)
        assertEquals(1, detaches)
    }

    @Test fun repeatedPauseAndReturn() {
        repeat(100) {
            output.visible = true
            assertTrue(output.ensureAttached())
            output.visible = false
            output.detach()
            assertFalse(output.ensureAttached())
        }
        assertEquals(100, attaches)
        assertEquals(100, detaches)
    }

    @Test fun pipResizeKeepsWorkingSurface() {
        repeat(10) { assertTrue(output.ensureAttached()) }
        assertEquals(1, attaches)
        assertEquals(0, detaches)
    }

    @Test fun failedAttachRetries() {
        fail = true
        assertFalse(output.ensureAttached())
        fail = false
        assertTrue(output.ensureAttached())
        assertEquals(2, attaches)
    }

    @Test fun replacementAndRelease() {
        assertTrue(output.ensureAttached())
        output.layout = Any()
        assertTrue(output.ensureAttached())
        assertEquals(2, attaches)
        output.detach()
        output.layout = null
        assertFalse(output.ensureAttached())
        assertEquals(2, detaches)
    }
}
