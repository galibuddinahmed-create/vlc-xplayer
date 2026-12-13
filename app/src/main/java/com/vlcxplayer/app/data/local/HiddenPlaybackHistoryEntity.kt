package com.vlcxplayer.app.data.local

import androidx.room.Entity
import androidx.room.PrimaryKey

/** Hides an entry from history without deleting its resume position or playback preferences. */
@Entity(tableName = "hidden_playback_history")
data class HiddenPlaybackHistoryEntity(@PrimaryKey val uriString: String)
