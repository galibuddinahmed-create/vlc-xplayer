package com.vlcxplayer.app.data.local

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackHistoryStoreTest {
    private val url = "https://example.test/video"
    private val uri = "content://media/external/video/media/13"

    @Test fun forgetQueuedDuringSaveCannotBeUndoneByOldPipInput() = checkStore { store, dao ->
        val firstStarted = CompletableDeferred<Unit>()
        val allowFirstToComplete = CompletableDeferred<Unit>()
        dao.beforeWrite = {
            firstStarted.complete(Unit)
            allowFirstToComplete.await()
        }
        val old = store.open(url)
        val oldState = PlaybackStateEntity(uriString = url, title = "Stream", positionMs = 15_000)
        val stream = StreamHistoryEntity(url, "Stream")
        val ongoing = store.save(old, oldState, stream)
        firstStarted.await()
        val forget = store.forgetStream(url)
        val sameActiveSessionTick = store.save(old, oldState.copy(positionMs = 20_000), stream)
        allowFirstToComplete.complete(Unit)
        forget.await()
        assertTrue(ongoing.await())
        assertFalse(sameActiveSessionTick.await())
        assertNull(dao.getState(url))
        assertFalse(dao.containsStream(url))
        assertNull(store.load(old).await())

        val next = store.open(url)
        assertTrue(store.save(next, oldState, stream).await())
        assertEquals(oldState, dao.getState(url))
        assertTrue(dao.containsStream(url))
        assertFalse(store.save(old, oldState.copy(positionMs = 25_000), stream).await())
    }

    @Test fun successfulMediaDeleteBlocksExistingInputButNotDifferentPlayback() = checkStore { store, dao ->
        val before = store.open(uri)
        val unrelated = store.open("content://media/external/video/media/14")
        val first = PlaybackStateEntity(uriString = uri, title = "One")
        val second = PlaybackStateEntity(uriString = unrelated.uriString, title = "Two")
        assertTrue(store.save(before, first).await())
        val remove = store.removeHistory(listOf(uri))
        val late = store.save(before, first.copy(positionMs = 5_000))
        assertTrue(store.save(unrelated, second).await())
        remove.await()
        assertFalse(late.await())
        assertNull(dao.getState(uri))
        assertEquals(second, dao.getState(unrelated.uriString))
    }

    @Test fun removeWatchHistoryKeepsStreamShortcutButBlocksOldSessionWrites() = checkStore { store, dao ->
        val input = store.open(url)
        val state = PlaybackStateEntity(uriString = url, title = "Stream", positionMs = 5_000)
        val stream = StreamHistoryEntity(url, "Safe title")
        assertTrue(store.save(input, state, stream).await())
        store.removeHistory(listOf(url)).await()
        assertFalse(store.save(input, state, stream).await())
        assertNull(dao.getState(url))
        assertTrue(store.isRemembered(url).await())
    }

    @Test fun recreationKeepsExistingCheckpointButCannotRestoreForgottenEntry() = checkStore { store, dao ->
        val initial = PlaybackStateEntity(uriString = uri, title = "Episode", positionMs = 34_000)
        assertTrue(store.save(store.open(uri), initial).await())
        val checkpoint = requireNotNull(store.resumeExisting(uri).await())
        assertEquals(initial, checkpoint.second)
        val updated = initial.copy(positionMs = 85_000)
        assertTrue(store.save(checkpoint.first, updated).await())
        store.removeHistory(listOf(uri)).await()
        assertNull(store.resumeExisting(uri).await())
        assertFalse(store.save(checkpoint.first, updated).await())
        assertNull(dao.getState(uri))
    }

    @Test fun hideAndUndoPreserveSettingsAcrossActiveProgressWrites() = checkStore { store, dao ->
        val token = store.open(uri)
        val state = PlaybackStateEntity(uri, "Episode", positionMs = 32_000, subtitleDelayMs = 1_500)
        assertTrue(store.save(token, state).await())
        store.hideWatchHistory(uri).await()
        assertTrue(dao.isHidden(uri))
        val next = state.copy(positionMs = 40_000)
        assertTrue(store.save(token, next).await())
        assertEquals(next, dao.getState(uri))
        assertTrue(dao.isHidden(uri))
        store.unhideWatchHistory(listOf(uri)).await()
        assertFalse(dao.isHidden(uri))
        assertEquals(next, dao.getState(uri))
    }

    @Test fun intentionalReplayUnhidesButLatePlayingAndAutomaticAdvanceDoNot() = checkStore { store, dao ->
        val first = store.open(uri)
        val state = PlaybackStateEntity(uri, "Episode", positionMs = 32_000, subtitleDelayMs = 900)
        store.save(first, state).await()
        store.hideWatchHistory(uri).await()
        store.markReplayStarted(first).await()
        assertTrue(dao.isHidden(uri))
        store.markReplayStarted(store.open(uri, intentionalReplay = false)).await()
        assertTrue(dao.isHidden(uri))
        val restored = requireNotNull(store.resumeExisting(uri).await())
        store.markReplayStarted(restored.first).await()
        assertTrue(dao.isHidden(uri))
        val replay = store.open(uri)
        assertEquals(state, store.load(replay).await())
        store.markReplayStarted(replay).await()
        assertFalse(dao.isHidden(uri))
        store.hideWatchHistory(uri).await()
        store.markReplayStarted(replay).await()
        assertTrue(dao.isHidden(uri))
        assertEquals(state, dao.getState(uri))
    }

    private fun checkStore(test: suspend (PlaybackHistoryStore, FakeDao) -> Unit) {
        runBlocking {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val dao = FakeDao()
                withTimeout(5_000) { test(PlaybackHistoryStore(dao, scope), dao) }
            } finally {
                scope.cancel()
            }
        }
    }

    private class FakeDao : PlaybackStateDao {
        private val states = mutableMapOf<String, PlaybackStateEntity>()
        private val hidden = mutableSetOf<String>()
        fun isHidden(uri: String) = uri in hidden
        private val streams = mutableMapOf<String, StreamHistoryEntity>()
        var beforeWrite: suspend () -> Unit = {}

        override suspend fun savedSubtitlePaths() = states.values.mapNotNull { it.externalSubtitlePath }.distinct()
        override fun observeAllStates() = flowOf(states.values.toList())
        override fun observeBadges(uris: List<String>) = flowOf(emptyList<PlaybackBadge>())
        override suspend fun pruneHistoryOnlyPeeks(olderThan: Long, keepRecent: Int) = Unit
        override fun observeRecentlyWatched() = observeAllStates()
        override fun observeResumable() = observeAllStates()
        override fun observeStreams() = flowOf(streams.values.toList())
        override suspend fun getState(uriString: String) = states[uriString]
        override suspend fun deleteState(uriString: String) { states.remove(uriString) }
        override suspend fun hideWatchHistory(item: HiddenPlaybackHistoryEntity) { hidden.add(item.uriString) }
        override suspend fun unhideWatchHistory(uriStrings: List<String>) { hidden.removeAll(uriStrings.toSet()) }
        override suspend fun deleteStateChunk(uriStrings: List<String>) { uriStrings.forEach { states.remove(it) } }
        override suspend fun upsert(state: PlaybackStateEntity) {
            beforeWrite()
            states[state.uriString] = state
        }
        override suspend fun upsertStream(stream: StreamHistoryEntity) { streams[stream.url] = stream }
        override suspend fun containsStream(url: String) = streams.containsKey(url)
        override suspend fun recentForPortableBackup(limit: Int) = states.values.take(limit)
        override suspend fun insertRestoredPlayback(states: List<PlaybackStateEntity>) =
            states.map { state -> if (this.states.putIfAbsent(state.uriString, state) == null) 1L else -1L }
        override suspend fun streamsForPortableBackup(limit: Int) = streams.values.take(limit)
        override suspend fun insertRestoredStreams(streams: List<StreamHistoryEntity>) =
            streams.map { if (this.streams.putIfAbsent(it.url, it) == null) 1L else -1L }
        override suspend fun deleteStream(url: String) { streams.remove(url) }
    }
}
