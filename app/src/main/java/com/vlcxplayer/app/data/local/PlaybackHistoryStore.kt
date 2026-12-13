package com.vlcxplayer.app.data.local

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import java.lang.ref.WeakReference

internal class PlaybackHistoryToken internal constructor(internal val uriString: String)

/**
 * App-scoped so saves and explicit removals keep their order through Activity / PiP transitions.
 * Only a new logical open can obtain a valid permit after the user removes an input from history.
 */
internal class PlaybackHistoryStore(
    private val dao: PlaybackStateDao,
    private val scope: CoroutineScope
) {
    private val tokens = mutableMapOf<String, WeakReference<PlaybackHistoryToken>>()
    private var tail: Deferred<*>? = null

    @Synchronized
    fun open(uriString: String): PlaybackHistoryToken {
        tokens.entries.removeAll { it.value.get() == null }
        return tokens[uriString]?.get() ?: PlaybackHistoryToken(uriString).also {
            tokens[uriString] = WeakReference(it)
        }
    }

    /** Framework recreation can continue a persisted row, but cannot create a forgotten one. */
    @Synchronized
    fun resumeExisting(uriString: String): Deferred<Pair<PlaybackHistoryToken, PlaybackStateEntity>?> {
        val candidate = open(uriString)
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
            true
        }
    }

    fun hideWatchHistory(uriString: String): Deferred<Unit> = enqueue {
        if (dao.getState(uriString) != null) dao.hideWatchHistory(HiddenPlaybackHistoryEntity(uriString))
    }

    fun unhideWatchHistory(uris: Collection<String>): Deferred<Unit> = enqueue {
        dao.unhideWatchHistory(uris.distinct())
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
    private fun valid(token: PlaybackHistoryToken): Boolean = tokens[token.uriString]?.get() === token

    @Synchronized
    private fun <T> enqueue(operation: suspend () -> T): Deferred<T> {
        val previous = tail
        return scope.async {
            previous?.join()
            operation()
        }.also { tail = it }
    }
}
