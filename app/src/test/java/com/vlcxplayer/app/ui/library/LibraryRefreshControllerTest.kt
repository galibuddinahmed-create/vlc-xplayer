package com.vlcxplayer.app.ui.library

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections

class LibraryRefreshControllerTest {

    @Test
    fun initialLoadCompletesWithoutShowingPullToRefreshSpinner() = withController(minMs = 120L) { controller, _ ->
        assertTrue(controller.isInitialLoading.value)
        assertFalse(controller.isRefreshing.value)

        val done = CompletableDeferred<Unit>()
        controller.refresh(silent = true, work = { done.complete(Unit) })
        done.await()
        controller.isInitialLoading.first { !it }

        assertFalse(controller.isInitialLoading.value)
        assertFalse(controller.isRefreshing.value)
    }

    @Test
    fun fastManualRefreshExposesTrueThenFalseAcrossBackgroundDispatcherWithoutConflation() =
        withController(minMs = 120L) { controller, scope ->
            // Complete initial load first.
            controller.refresh(silent = true, work = {})
            controller.isInitialLoading.first { !it }

            val observed = Collections.synchronizedList(mutableListOf<Boolean>())
            val collectorStarted = CompletableDeferred<Unit>()
            val sawTrue = CompletableDeferred<Unit>()
            val sawFalseAfterTrue = CompletableDeferred<Unit>()
            val collectJob = scope.launch {
                controller.isRefreshing
                    .map { it }
                    .flowOn(Dispatchers.Default)
                    .collect { refreshing ->
                        observed += refreshing
                        if (!collectorStarted.isCompleted) collectorStarted.complete(Unit)
                        if (refreshing && !sawTrue.isCompleted) sawTrue.complete(Unit)
                        if (!refreshing && sawTrue.isCompleted && !sawFalseAfterTrue.isCompleted) {
                            sawFalseAfterTrue.complete(Unit)
                        }
                    }
            }
            collectorStarted.await()

            val workFinished = CompletableDeferred<Unit>()
            controller.refresh(silent = false, work = { workFinished.complete(Unit) })
            assertTrue(controller.isRefreshing.value)
            workFinished.await()
            // Still true immediately after instant work so Compose cannot miss the transition.
            assertTrue(controller.isRefreshing.value)

            sawTrue.await()
            sawFalseAfterTrue.await()
            collectJob.cancel()

            assertFalse(controller.isRefreshing.value)
            assertEquals(listOf(false, true, false), observed.distinctAdjacent())
        }

    @Test
    fun manualRefreshFailureStillClearsRefreshingAfterMinimumVisibilityWindow() =
        withController(minMs = 90L) { controller, _ ->
            controller.refresh(silent = true, work = {})
            controller.isInitialLoading.first { !it }

            val reported = CompletableDeferred<String>()
            controller.refresh(
                silent = false,
                work = { throw IllegalStateException("MediaStore unavailable") },
                onError = { reported.complete(it.message.orEmpty()) }
            )
            assertTrue(controller.isRefreshing.value)
            assertEquals("MediaStore unavailable", reported.await())
            controller.isRefreshing.first { !it }
            assertFalse(controller.isRefreshing.value)
        }

    @Test
    fun overlappingManualRefreshDoesNotPrematurelyClearActiveSpinner() =
        withController(minMs = 80L) { controller, _ ->
            controller.refresh(silent = true, work = {})
            controller.isInitialLoading.first { !it }

            val firstStarted = CompletableDeferred<Unit>()
            val blockFirst = CompletableDeferred<Unit>()
            controller.refresh(
                silent = false,
                work = {
                    firstStarted.complete(Unit)
                    blockFirst.await()
                }
            )
            firstStarted.await()
            assertTrue(controller.isRefreshing.value)

            val secondStarted = CompletableDeferred<Unit>()
            val allowSecondFinish = CompletableDeferred<Unit>()
            controller.refresh(
                silent = false,
                work = {
                    secondStarted.complete(Unit)
                    allowSecondFinish.await()
                }
            )
            secondStarted.await()
            delay(40L)
            // First job's cancellation finally must NOT turn off second job's spinner.
            assertTrue(controller.isRefreshing.value)

            allowSecondFinish.complete(Unit)
            controller.isRefreshing.first { !it }
            assertFalse(controller.isRefreshing.value)
        }

    @Test
    fun silentObserverRefreshWhileIdleNeverShowsPullToRefreshSpinner() =
        withController(minMs = 120L) { controller, _ ->
            controller.refresh(silent = true, work = {})
            controller.isInitialLoading.first { !it }

            val ran = CompletableDeferred<Unit>()
            controller.refresh(silent = true, work = { ran.complete(Unit) })
            assertFalse(controller.isRefreshing.value)
            ran.await()
            assertFalse(controller.isRefreshing.value)
        }

    @Test
    fun silentObserverRefreshInterruptingManualRefreshPreservesCleanTrueToFalseTransition() =
        withController(minMs = 110L) { controller, _ ->
            controller.refresh(silent = true, work = {})
            controller.isInitialLoading.first { !it }

            val manualStarted = CompletableDeferred<Unit>()
            val holdManual = CompletableDeferred<Unit>()
            controller.refresh(
                silent = false,
                work = {
                    manualStarted.complete(Unit)
                    holdManual.await()
                }
            )
            manualStarted.await()
            assertTrue(controller.isRefreshing.value)

            // Silent observer refresh arrives 10ms in and finishes instantly.
            val silentDone = CompletableDeferred<Unit>()
            controller.refresh(silent = true, work = { silentDone.complete(Unit) })
            silentDone.await()
            assertTrue(controller.isRefreshing.value)

            controller.isRefreshing.first { !it }
            assertFalse(controller.isRefreshing.value)
        }

    @Test
    fun permissionRevocationImmediatelyCancelsAndClearsRefreshing() =
        withController(minMs = 500L) { controller, _ ->
            controller.refresh(silent = true, work = {})
            controller.isInitialLoading.first { !it }

            val started = CompletableDeferred<Unit>()
            controller.refresh(
                silent = false,
                work = {
                    started.complete(Unit)
                    CompletableDeferred<Unit>().await()
                }
            )
            started.await()
            assertTrue(controller.isRefreshing.value)

            controller.cancelAndReset()
            assertFalse(controller.isRefreshing.value)
            assertFalse(controller.isInitialLoading.value)
        }

    private fun <T> List<T>.distinctAdjacent(): List<T> = buildList {
        for (item in this@distinctAdjacent) {
            if (isEmpty() || last() != item) add(item)
        }
    }

    private fun withController(
        minMs: Long,
        block: suspend (LibraryRefreshController, CoroutineScope) -> Unit
    ) = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            withTimeout(5_000L) {
                block(LibraryRefreshController(scope, minVisibleDurationMs = minMs), scope)
            }
        } finally {
            scope.cancel()
        }
    }
}
