package com.vlcxplayer.app.data.local

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey
import androidx.room.Index

@Entity(tableName = "playback_states", indices = [Index(value = ["lastPlayedAt"])])
data class PlaybackStateEntity(
    @PrimaryKey
    val uriString: String,
    val title: String,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val externalSubtitlePath: String? = null,
    val subtitleDelayMs: Long = 0L,
    val audioDelayMs: Long = 0L,
    val playbackSpeed: Float = 1.0f,
    val lastPlayedAt: Long = System.currentTimeMillis(),
    @ColumnInfo(defaultValue = "0")
    val completed: Boolean = false,
    @ColumnInfo(defaultValue = "0")
    val hasPlayed: Boolean = false
)

@Entity(tableName = "stream_history")
data class StreamHistoryEntity(
    @PrimaryKey
    val url: String,
    val title: String,
    val addedAt: Long = System.currentTimeMillis()
)

data class PlaybackBadge(
    val uriString: String,
    val positionMs: Long,
    val durationMs: Long,
    val completed: Boolean,
    val hasSubtitle: Boolean
)
