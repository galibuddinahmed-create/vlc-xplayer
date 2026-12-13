package com.vlcxplayer.app.util

import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException

class RecoverableResultTest {
    @Test fun cancellationRemainsCancellationButIoFailureCanBeReported() {
        val cancel = CancellationException("test")
        assertSame(cancel, assertThrows(CancellationException::class.java) { recoverableResult<Unit> { throw cancel } })
        val failure = IOException("test")
        assertSame(failure, recoverableResult<Unit> { throw failure }.exceptionOrNull())
        assertEquals(7, recoverableResult { 7 }.getOrThrow())
    }
}
