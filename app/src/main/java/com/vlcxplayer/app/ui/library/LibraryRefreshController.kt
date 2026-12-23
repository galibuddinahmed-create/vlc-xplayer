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

    private val stateLock = Any()
    private var refreshGeneration = 0L
    private var refreshJob: Job? = null
    private var indicatorHoldJob: Job? = null
    private var manualRefreshInFlight = false
    private var pendingManualErrorHandler: ((Exception) -> Unit)? = null

    fun refresh(
        silent: Boolean,
        work: suspend () -> Unit,
        onError: (Exception) -> Unit = {}
    ) {
        val token: Long
        val keepIndicatorVisible: Boolean
        val notifyOnError: Boolean
        val effectiveOnError: (Exception) -> Unit
        val previousJob: Job?
        val holdToAwait: Job?
        synchronized(stateLock) {
            token = ++refreshGeneration
            val wasManualRefreshInFlight = manualRefreshInFlight
            val startingManual = !silent && !isInitialLoading.value
            keepIndicatorVisible = startingManual || isRefreshing.value
            notifyOnError = !silent || wasManualRefreshInFlight
            manualRefreshInFlight = startingManual || (silent && wasManualRefreshInFlight)
            effectiveOnError = when {
                !silent -> {
                    pendingManualErrorHandler = if (startingManual) onError else null
                    onError
                }
                wasManualRefreshInFlight -> pendingManualErrorHandler ?: onError
                else -> onError
            }
            previousJob = refreshJob
            if (startingManual) {
                isRefreshing.value = true
                indicatorHoldJob?.cancel()
                indicatorHoldJob = if (minVisibleDurationMs > 0L) {
                    scope.launch { delay(minVisibleDurationMs) }
                } else {
                    null
                }
            }
            holdToAwait = if (keepIndicatorVisible) indicatorHoldJob else null
        }
        previousJob?.cancel()
        val launched = scope.launch {
            try {
                synchronized(stateLock) {
                    if (refreshGeneration == token && keepIndicatorVisible) {
                        isRefreshing.value = true
                    }
                }
                if (refreshTimeoutMs > 0L) {
                    withTimeout(refreshTimeoutMs) { work() }
                } else {
                    work()
                }
                holdToAwait?.join()
            } catch (timeout: TimeoutCancellationException) {
                if (notifyOnError) effectiveOnError(IllegalStateException("Refresh timed out", timeout))
                holdToAwait?.join()
            } catch (cancelled: CancellationException) {
                synchronized(stateLock) {
                    if (refreshGeneration == token) {
                        indicatorHoldJob?.cancel()
                        indicatorHoldJob = null
                    }
                }
                throw cancelled
            } catch (error: Exception) {
                if (notifyOnError) effectiveOnError(error)
                holdToAwait?.join()
            } finally {
                synchronized(stateLock) {
                    if (refreshGeneration == token) {
                        indicatorHoldJob = null
                        manualRefreshInFlight = false
                        pendingManualErrorHandler = null
                        isRefreshing.value = false
                        isInitialLoading.value = false
                    }
                }
            }
        }
        synchronized(stateLock) {
            if (refreshGeneration == token) {
                refreshJob = launched
            }
        }
    }

    fun cancelAndReset() {
        val jobToCancel: Job?
        val holdToCancel: Job?
        synchronized(stateLock) {
            ++refreshGeneration
            holdToCancel = indicatorHoldJob
            indicatorHoldJob = null
            jobToCancel = refreshJob
            refreshJob = null
            manualRefreshInFlight = false
            pendingManualErrorHandler = null
            isRefreshing.value = false
            isInitialLoading.value = false
        }
        holdToCancel?.cancel()
        jobToCancel?.cancel()
    }
}
