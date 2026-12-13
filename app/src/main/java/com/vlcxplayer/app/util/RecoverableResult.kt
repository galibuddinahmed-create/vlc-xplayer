package com.vlcxplayer.app.util

import kotlinx.coroutines.CancellationException

/** Classify an ordinary failure without converting coroutine cancellation to a bad/empty result. */
internal inline fun <T> recoverableResult(block: () -> T): Result<T> = try {
    Result.success(block())
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (error: Exception) {
    Result.failure(error)
}
