package com.vlcxplayer.app.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [PlaybackStateEntity::class, StreamHistoryEntity::class, VaultVideoEntity::class, HiddenPlaybackHistoryEntity::class],
    version = 6,
    exportSchema = true
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun playbackStateDao(): PlaybackStateDao
    abstract fun vaultDao(): VaultDao

    companion object {
        internal const val DATABASE_NAME = "vlcxplayer.db"
        @Volatile
        private var INSTANCE: AppDatabase? = null

        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `vault_videos` (
                        `id` TEXT NOT NULL,
                        `displayName` TEXT NOT NULL,
                        `durationMs` INTEGER NOT NULL,
                        `sizeBytes` INTEGER NOT NULL,
                        `width` INTEGER NOT NULL,
                        `height` INTEGER NOT NULL,
                        `mimeType` TEXT NOT NULL,
                        `encryptedFilePath` TEXT NOT NULL,
                        `encryptedThumbPath` TEXT,
                        `originalFolderName` TEXT NOT NULL,
                        `addedAt` INTEGER NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent()
                )
            }
        }

        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE playback_states ADD COLUMN completed INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE playback_states ADD COLUMN hasPlayed INTEGER NOT NULL DEFAULT 0")
                db.execSQL("UPDATE playback_states SET hasPlayed = 1 WHERE positionMs > 0")
                db.execSQL(
                    "UPDATE playback_states SET completed = 1, positionMs = 0 WHERE durationMs > 0 AND positionMs >= durationMs"
                )
            }
        }

        private val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // Old versions wrote completed playback back with position=0 and no completion flag.
                // A zero position therefore cannot distinguish completion from a failed open: preserve
                // legacy history without treating those entries as resumable or definitely completed.
                db.execSQL("UPDATE playback_states SET hasPlayed = 1 WHERE hasPlayed = 0")
            }
        }

        private val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `hidden_playback_history` (`uriString` TEXT NOT NULL, PRIMARY KEY(`uriString`))"
                )
            }
        }

        private val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_playback_states_lastPlayedAt` ON `playback_states` (`lastPlayedAt`)")
            }
        }

        internal fun build(context: Context, name: String, report: (StorageFailure) -> Unit): AppDatabase =
            Room.databaseBuilder(context.applicationContext, AppDatabase::class.java, name)
                .openHelperFactory(PreserveDatabaseOnCorruption(report))
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6)
                .build()

        internal fun getInstance(context: Context, report: (StorageFailure) -> Unit): AppDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: build(context, DATABASE_NAME, report).also { INSTANCE = it }
            }
        }
    }
}
