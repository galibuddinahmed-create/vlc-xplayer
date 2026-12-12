package com.vlcxplayer.app.ui.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VaultImportQueueTest {
    @Test fun preservesMultipleSharesAndLibrarySelectionInArrivalOrder() {
        val queue = VaultImportQueue<String>()
        assertTrue(queue.offer("first share", 2, 0))
        assertTrue(queue.offer("library selection", 1, 0))
        assertTrue(queue.offer("second share", 3, 0))
        assertEquals("first share", queue.next())
        assertEquals("library selection", queue.next())
        assertEquals("second share", queue.next())
        assertNull(queue.next())
    }

    @Test fun overflowRejectsNewBatchWithoutTouchingAcknowledgedBatches() {
        val queue = VaultImportQueue<Int>()
        repeat(20) { assertTrue(queue.offer(it, 1, 0)) }
        assertFalse(queue.offer(20, 1, 0))
        assertEquals((0..19).toList(), List(20) { queue.next() })
        assertTrue(queue.isEmpty)
    }

    @Test fun neverPartiallyEnqueuesAnOversizedBatchAndBoundsUnacknowledgedResults() {
        val queue = VaultImportQueue<Int>()
        assertFalse(queue.offer(0, 201, 0))
        assertFalse(queue.offer(1, 10, 59))
        assertTrue(queue.offer(2, 200, 58))
        assertEquals(2, queue.next())
    }
}
