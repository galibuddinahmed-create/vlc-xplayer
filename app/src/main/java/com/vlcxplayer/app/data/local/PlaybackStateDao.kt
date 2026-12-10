package com.vlcxplayer.app.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface PlaybackStateDao {
    @Query("SELECT * FROM playback_states")
    fun observeAllStates(): Flow<List<PlaybackStateEntity>>

    @Query("SELECT * FROM playback_states WHERE uriString = :uriString LIMIT 1")
    suspend fun getState(uriString: String): PlaybackStateEntity?

    @Query("SELECT * FROM playback_states ORDER BY lastPlayedAt DESC LIMIT 15")
    fun observeRecentlyWatched(): Flow<List<PlaybackStateEntity>>

    @Query("DELETE FROM playback_states WHERE uriString = :uriString")
    suspend fun deleteState(uriString: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(state: PlaybackStateEntity)

    @Query("SELECT * FROM stream_history ORDER BY addedAt DESC LIMIT 20")
    fun observeStreams(): Flow<List<StreamHistoryEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertStream(stream: StreamHistoryEntity)

    @Query("DELETE FROM stream_history WHERE url = :url")
    suspend fun deleteStream(url: String)
}
