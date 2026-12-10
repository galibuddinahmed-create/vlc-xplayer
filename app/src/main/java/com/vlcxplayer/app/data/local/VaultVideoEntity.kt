package com.vlcxplayer.app.data.local

import androidx.compose.runtime.Immutable
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Immutable
@Entity(tableName = "vault_videos")
data class VaultVideoEntity(
    @PrimaryKey
    val id: String,
    val displayName: String,
    val durationMs: Long,
    val sizeBytes: Long,
    val width: Int,
    val height: Int,
    val mimeType: String,
    val encryptedFilePath: String,
    val encryptedThumbPath: String?,
    val originalFolderName: String,
    val addedAt: Long = System.currentTimeMillis()
) {
    val isImage: Boolean
        get() = mimeType.startsWith("image/", ignoreCase = true)
}

@Dao
interface VaultDao {
    @Query("SELECT * FROM vault_videos ORDER BY addedAt DESC")
    fun observeAll(): Flow<List<VaultVideoEntity>>

    @Query("SELECT * FROM vault_videos WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): VaultVideoEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(video: VaultVideoEntity)

    @Query("DELETE FROM vault_videos WHERE id IN (:ids)")
    suspend fun deleteByIds(ids: List<String>)
}
