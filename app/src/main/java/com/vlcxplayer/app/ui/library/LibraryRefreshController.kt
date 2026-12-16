package com.vlcxplayer.app.ui.library

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout

internal const val MIN_MANUAL_REFRESH_VISIBLE_MS = 350L
internal const val DEFAULT_REFRESH_TIMEOUT_MS = 15_000L

/**
 * Coordinates manual pull-to-refresh and silent background MediaStore refreshes so
 * user-initiated refreshes always expose a clear `true -> false` transition to Compose
 * without conflating fast completions or stranding `isRefreshing` on cancellation/errors.
 */
internal class LibraryRefreshController(
    private val scope: CoroutineScope,
    private val minVisibleDurationMs: Long = MIN_MANUAL_REFRESH_VISIBLE_MS,
    private val refreshTimeoutMs: Long = DEFAULT_REFRESH_TIMEOUT_MS
) {
    val isInitialLoading = MutableStateFlow(true)
    val isRefreshing = MutableStateFlow(false)

    private var refreshGeneration = 0L
    private var refreshJob: Job? = null
    private var indicatorHoldJob: Job? = null

    fun refresh(
        silent: Boolean,
        work: suspend () -> Unit,
        onError: (Exception) -> Unit = {}
    ) {
        val token = ++refreshGeneration
        val manualRefresh = !silent && !isInitialLoading.value
        val keepIndicatorVisible = manualRefresh || isRefreshing.value
        refreshJob?.cancel()
        if (manualRefresh) {
            isRefreshing.value = true
            indicatorHoldJob?.cancel()
            indicatorHoldJob = if (minVisibleDurationMs > 0L) {
                scope.launch { delay(minVisibleDurationMs) }
            } else {
                null
            }
        }
        val holdToAwait = if (keepIndicatorVisible) indicatorHoldJob else null
        refreshJob = scope.launch {
            try {
                if (keepIndicatorVisible) {
                    isRefreshing.value = true
                }
                if (refreshTimeoutMs > 0L) {
                    withTimeout(refreshTimeoutMs) { work() }
                } else {
                    work()
                }
                holdToAwait?.join()
            } catch (timeout: TimeoutCancellationException) {
                onError(IllegalStateException("Refresh timed out", timeout))
                holdToAwait?.join()
            } catch (cancelled: CancellationException) {
                if (refreshGeneration == token) {
                    indicatorHoldJob?.cancel()
                    indicatorHoldJob = null
                }
                throw cancelled
            } catch (error: Exception) {
                onError(error)
                holdToAwait?.join()
            } finally {
                if (refreshGeneration == token) {
                    indicatorHoldJob = null
                    isInitialLoading.value = false
                    isRefreshing.value = false
                }
            }
        }
    }

    fun cancelAndReset() {
        ++refreshGeneration
        indicatorHoldJob?.cancel()
        indicatorHoldJob = null
        refreshJob?.cancel()
        refreshJob = null
        isInitialLoading.value = false
        isRefreshing.value = false
    }
}
