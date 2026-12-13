package com.vlcxplayer.app.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

@Dao
interface PlaybackStateDao {
    @Query("SELECT * FROM playback_states")
    fun observeAllStates(): Flow<List<PlaybackStateEntity>>

    @Query("SELECT DISTINCT externalSubtitlePath FROM playback_states WHERE externalSubtitlePath IS NOT NULL")
    suspend fun savedSubtitlePaths(): List<String>

    @Query("SELECT * FROM playback_states WHERE uriString = :uriString LIMIT 1")
    suspend fun getState(uriString: String): PlaybackStateEntity?

    @Query("SELECT * FROM playback_states WHERE (completed = 1 OR hasPlayed = 1 OR positionMs > 0) AND uriString NOT IN (SELECT uriString FROM hidden_playback_history) ORDER BY lastPlayedAt DESC, uriString ASC LIMIT 15")
    fun observeRecentlyWatched(): Flow<List<PlaybackStateEntity>>

    @Query("SELECT * FROM playback_states WHERE completed = 0 AND positionMs > 30000 AND positionMs < durationMs AND uriString NOT IN (SELECT uriString FROM hidden_playback_history) ORDER BY lastPlayedAt DESC, uriString ASC LIMIT 3")
    fun observeResumable(): Flow<List<PlaybackStateEntity>>

    @Query("DELETE FROM playback_states WHERE uriString = :uriString")
    suspend fun deleteState(uriString: String)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun hideWatchHistory(item: HiddenPlaybackHistoryEntity)

    @Query("DELETE FROM hidden_playback_history WHERE uriString IN (:uriStrings)")
    suspend fun unhideWatchHistory(uriStrings: List<String>)

    @Query("DELETE FROM playback_states WHERE uriString IN (:uriStrings)")
    suspend fun deleteStateChunk(uriStrings: List<String>)

    @Transaction
    suspend fun deleteStates(uriStrings: List<String>) {
        uriStrings.chunked(500).forEach {
            deleteStateChunk(it)
            unhideWatchHistory(it)
        }
    }

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(state: PlaybackStateEntity)

    @Query("SELECT * FROM stream_history ORDER BY addedAt DESC LIMIT 20")
    fun observeStreams(): Flow<List<StreamHistoryEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertStream(stream: StreamHistoryEntity)

    @Query("SELECT EXISTS(SELECT 1 FROM stream_history WHERE url = :url)")
    suspend fun containsStream(url: String): Boolean

    @Transaction
    suspend fun recordPlayback(state: PlaybackStateEntity, stream: StreamHistoryEntity?) {
        upsert(state)
        if (stream != null) upsertStream(stream)
    }

    @Query("SELECT * FROM playback_states WHERE uriString LIKE 'content://media/%' AND uriString NOT IN (SELECT uriString FROM hidden_playback_history) ORDER BY lastPlayedAt DESC, uriString ASC LIMIT :limit")
    suspend fun recentForPortableBackup(limit: Int): List<PlaybackStateEntity>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertRestoredPlayback(states: List<PlaybackStateEntity>): List<Long>

    @Query("DELETE FROM stream_history WHERE url = :url")
    suspend fun deleteStream(url: String)

    @Transaction
    suspend fun forgetStream(url: String) {
        deleteStream(url)
        deleteState(url)
        unhideWatchHistory(listOf(url))
    }
}
