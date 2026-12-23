package com.vlcxplayer.app.data.local

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import java.lang.ref.WeakReference

internal class PlaybackHistoryGeneration {
    var visibility = 0L
}

internal class PlaybackHistoryToken internal constructor(
    internal val uriString: String,
    internal val generation: PlaybackHistoryGeneration,
    internal val openedVisibility: Long,
    internal var mayReveal: Boolean
)

/**
 * App-scoped so saves and explicit removals keep their order through Activity / PiP transitions.
 * Only a new logical open can obtain a valid permit after the user removes an input from history.
 */
internal class PlaybackHistoryStore(
    private val dao: PlaybackStateDao,
    private val scope: CoroutineScope,
    private val onStorageError: ((Throwable) -> Unit)? = null
) {
    private val tokens = mutableMapOf<String, WeakReference<PlaybackHistoryGeneration>>()
    private var tail: Deferred<*>? = null
    private var savesUntilPrune = 1

    @Synchronized
    fun open(uriString: String, intentionalReplay: Boolean = true): PlaybackHistoryToken {
        tokens.entries.removeAll { it.value.get() == null }
        val generation = tokens[uriString]?.get() ?: PlaybackHistoryGeneration().also {
            tokens[uriString] = WeakReference(it)
        }
        return PlaybackHistoryToken(uriString, generation, generation.visibility, intentionalReplay)
    }

    /** Framework recreation can continue a persisted row, but cannot create a forgotten one. */
    @Synchronized
    fun resumeExisting(uriString: String): Deferred<Pair<PlaybackHistoryToken, PlaybackStateEntity>?> {
        val candidate = open(uriString, intentionalReplay = false)
        return enqueue {
            val row = if (valid(candidate)) dao.getState(uriString) else null
            row?.takeIf { valid(candidate) }?.let { candidate to it }
        }
    }

    fun load(token: PlaybackHistoryToken): Deferred<PlaybackStateEntity?> = enqueue {
        if (valid(token)) dao.getState(token.uriString)?.takeIf { valid(token) } else null
    }

    fun isRemembered(url: String): Deferred<Boolean> = enqueue { dao.containsStream(url) }

    fun save(
        token: PlaybackHistoryToken,
        state: PlaybackStateEntity,
        stream: StreamHistoryEntity? = null
    ): Deferred<Boolean> = enqueue {
        if (token.uriString != state.uriString || (stream != null && stream.url != state.uriString) || !valid(token)) {
            false
        } else {
            dao.recordPlayback(state, stream)
            if (--savesUntilPrune <= 0) {
                savesUntilPrune = 256
                try {
                    dao.pruneHistoryOnlyPeeks(System.currentTimeMillis() - 90L * 24 * 60 * 60 * 1000, 1000)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // Bounded best-effort maintenance cannot mark a successful write as failed.
                }
            }
            true
        }
    }

    @Synchronized
    fun hideWatchHistory(uriString: String): Deferred<Unit> {
        // A subsequent late Playing event for a video opened before Hide must not undo it.
        tokens[uriString]?.get()?.let { it.visibility++ }
        return enqueue {
            if (dao.getState(uriString) != null) dao.hideWatchHistory(HiddenPlaybackHistoryEntity(uriString))
        }
    }

    @Synchronized
    fun hideWatchHistory(uris: Collection<String>): Deferred<Unit> {
        val unique = uris.distinct()
        unique.forEach { uriString ->
            tokens[uriString]?.get()?.let { it.visibility++ }
        }
        return enqueue {
            val existing = unique.mapNotNull { uriString ->
                if (dao.getState(uriString) != null) HiddenPlaybackHistoryEntity(uriString) else null
            }
            if (existing.isNotEmpty()) dao.hideWatchHistoryAll(existing)
        }
    }

    fun markReplayStarted(token: PlaybackHistoryToken): Deferred<Unit> = enqueue {
        val reveal = synchronized(this) {
            val allowed = token.mayReveal && token.openedVisibility == token.generation.visibility && valid(token)
            token.mayReveal = false
            allowed
        }
        if (reveal) dao.unhideWatchHistory(listOf(token.uriString))
    }

    fun unhideWatchHistory(uris: Collection<String>): Deferred<Unit> = enqueue {
        dao.unhideWatchHistoryChunked(uris.distinct())
    }

    @Synchronized
    fun removeHistory(uris: Collection<String>): Deferred<Unit> {
        val unique = uris.distinct()
        unique.forEach { tokens.remove(it) }
        return enqueue { dao.deleteStates(unique) }
    }

    @Synchronized
    fun forgetStream(url: String): Deferred<Unit> {
        tokens.remove(url)
        return enqueue { dao.forgetStream(url) }
    }

    @Synchronized
    private fun valid(token: PlaybackHistoryToken): Boolean = tokens[token.uriString]?.get() === token.generation

    @Synchronized
    private fun <T> enqueue(operation: suspend () -> T): Deferred<T> {
        val previous = tail
        return scope.async {
            previous?.join()
            try {
                operation()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                onStorageError?.invoke(error)
                throw error
            }
        }.also { tail = it }
    }
}
