package com.vlcxplayer.app.data.local

import android.app.Application
import android.database.sqlite.SQLiteDatabase
import androidx.datastore.core.CorruptionException
import androidx.datastore.preferences.preferencesDataStoreFile
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE, application = Application::class)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class StorageMigrationTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()

    @Test fun completeMigrationFromOriginalV1RunsThroughRoomAndPreservesHistory() {
        openLegacy("test-v1.db", 1) { db ->
            db.execSQL("INSERT INTO playback_states VALUES ('partially-watched', 'Film', 250, 1000, '/sub.srt', 12, -8, 1.5, 111)")
            db.execSQL("INSERT INTO playback_states VALUES ('finished', 'Other', 1000, 1000, NULL, 0, 0, 1, 112)")
            db.execSQL("INSERT INTO playback_states VALUES ('legacy-zero', 'Old History', 0, 1000, NULL, 0, 0, 1, 113)")
            db.execSQL("INSERT INTO stream_history VALUES ('https://example.invalid/video', 'Stream', 210)")
        }
        AppDatabase.build(app, "test-v1.db") { error("Unexpected corruption") }.useDatabase { room ->
            val db = room.openHelper.writableDatabase
            assertEquals(7, db.version)
            db.query("SELECT positionMs,durationMs,externalSubtitlePath,subtitleDelayMs,audioDelayMs,playbackSpeed,lastPlayedAt,completed,hasPlayed FROM playback_states WHERE uriString='partially-watched'").use {
                assertTrue(it.moveToFirst())
                assertEquals(250L, it.getLong(0))
                assertEquals(1000L, it.getLong(1))
                assertEquals("/sub.srt", it.getString(2))
                assertEquals(12L, it.getLong(3))
                assertEquals(-8L, it.getLong(4))
                assertEquals(1.5f, it.getFloat(5))
                assertEquals(111L, it.getLong(6))
                assertEquals(0, it.getInt(7))
                assertEquals(1, it.getInt(8))
            }
            db.query("SELECT positionMs,completed,hasPlayed FROM playback_states WHERE uriString='finished'").use {
                assertTrue(it.moveToFirst())
                assertEquals(listOf(0, 1, 1), (0..2).map(it::getInt))
            }
            db.query("SELECT positionMs,completed,hasPlayed FROM playback_states WHERE uriString='legacy-zero'").use {
                assertTrue(it.moveToFirst())
                assertEquals(listOf(0, 0, 1), (0..2).map(it::getInt))
            }
            assertEquals(1, count(db, "SELECT count(*) FROM stream_history"))
            assertEquals(0, count(db, "SELECT count(*) FROM sqlite_master WHERE name='vault_videos'"))
            assertEquals(0, count(db, "SELECT count(*) FROM hidden_playback_history"))
            assertEquals(1, count(db, "SELECT count(*) FROM sqlite_master WHERE type='index' AND name='index_playback_states_lastPlayedAt'"))
        }
    }

    @Test fun freshInstallDoesNotCreateRetiredMediaIndex() {
        AppDatabase.build(app, "fresh-player.db") { error("Unexpected corruption") }.useDatabase { room ->
            val db = room.openHelper.writableDatabase
            assertEquals(7, db.version)
            assertEquals(0, count(db, "SELECT count(*) FROM sqlite_master WHERE name='vault_videos'"))
            assertEquals(0, count(db, "SELECT count(*) FROM playback_states"))
        }
    }

    @Test fun migrationLeavesRetiredMediaIndexUntouched() {
        for (version in listOf(2, 4, 5, 6)) {
            val filename = "test-v$version.db"
            openLegacy(filename, version) { db ->
                db.execSQL("INSERT INTO stream_history VALUES ('https://example.invalid/video', 'Saved stream', 800)")
                db.execSQL("INSERT INTO vault_videos VALUES ('v1', 'Private', 444, 123, 1, 2, 'video/mp4', '/locked.vlt', '/locked.tmb', 'Camera', 321)")
            }
            AppDatabase.build(app, filename) { error("Unexpected corruption") }.useDatabase { room ->
                val db = room.openHelper.writableDatabase
                assertEquals(7, db.version)
                assertEquals(1, count(db, "SELECT count(*) FROM stream_history"))
                db.query("SELECT id,displayName,encryptedFilePath,encryptedThumbPath,originalFolderName,addedAt FROM vault_videos").use {
                    assertTrue(it.moveToFirst())
                    assertEquals(listOf("v1","Private","/locked.vlt","/locked.tmb","Camera"), (0..4).map(it::getString))
                    assertEquals(321L, it.getLong(5))
                }
            }
        }
    }

    @Test fun wrongSchemaIdentityDoesNotEraseVaultRows() {
        val name = "foreign-schema.db"
        openLegacy(name, 6) { }
        AppDatabase.build(app, name) { error("Unexpected physical corruption") }.useDatabase { room ->
            val db = room.openHelper.writableDatabase
            db.execSQL("INSERT INTO vault_videos VALUES ('preserve', 'Private', 1, 1, 1, 2, 'video/mp4', '/vault.vlt', NULL, 'Camera', 1)")
            db.execSQL("UPDATE room_master_table SET identity_hash='unexpected-identity'")
        }
        val failure = AppDatabase.build(app, name) { error("Unexpected physical corruption") }.useDatabase { room ->
            runCatching { room.openHelper.writableDatabase }.exceptionOrNull()
        }
        assertTrue(failure is IllegalStateException)
        SQLiteDatabase.openDatabase(app.getDatabasePath(name).path, null, SQLiteDatabase.OPEN_READONLY).use { legacy ->
            legacy.rawQuery("SELECT id,encryptedFilePath FROM vault_videos", null).use {
                assertTrue(it.moveToFirst())
                assertEquals("preserve", it.getString(0))
                assertEquals("/vault.vlt", it.getString(1))
            }
        }
    }

    @Test fun malformedDatabaseIsNotRecreatedByAndroidOrRoom() {
        val name = "file-is-not-a-database.db"
        val path = app.getDatabasePath(name)
        val original = ByteArray(4096) { 87 }
        path.parentFile!!.mkdirs()
        path.writeBytes(original)
        val failures = mutableListOf<StorageFailure>()
        val failure = AppDatabase.build(app, name) { failures += it }.useDatabase { room ->
            runCatching { room.openHelper.writableDatabase }.exceptionOrNull()
        }
        assertNotNull(failure)
        assertArrayEquals(original, path.readBytes())
        assertTrue(failures.any { it == StorageFailure(StorageArea.DATABASE, true) })
    }

    @Test fun corruptPreferencesCannotBeResetOrOverwritten() = runBlocking {
        val original = byteArrayOf(0x80.toByte()) // truncated protobuf varint
        val source = app.preferencesDataStoreFile("xplayer_prefs")
        source.parentFile!!.mkdirs()
        source.writeBytes(original)
        val failures = mutableListOf<StorageFailure>()
        val prefs = UserPreferences(app) { failures += it }
        assertTrue(runCatching { prefs.verifyStorage() }.exceptionOrNull() is CorruptionException)
        assertTrue(runCatching { prefs.saveSettings(AppSettings(oledDarkMode = false)) }.exceptionOrNull() is CorruptionException)
        assertTrue(failures.all { it == StorageFailure(StorageArea.SETTINGS, true) })
        assertFalse(failures.isEmpty())
        assertArrayEquals(original, source.readBytes())
        assertArrayEquals(original, File(app.storageQuarantineDir(), "settings-original.preferences_pb").readBytes())
    }

    private inline fun <T> AppDatabase.useDatabase(block: (AppDatabase) -> T): T =
        try { block(this) } finally { close() }

    private fun count(db: androidx.sqlite.db.SupportSQLiteDatabase, sql: String): Int =
        db.query(sql).use { if (it.moveToFirst()) it.getInt(0) else -1 }

    private fun openLegacy(name: String, version: Int, insertData: (SQLiteDatabase) -> Unit) {
        val file = app.getDatabasePath(name)
        file.parentFile!!.mkdirs()
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            // Original v1 columns from 8b322db; no vault table existed in that release.
            db.execSQL("""CREATE TABLE playback_states (
                uriString TEXT NOT NULL PRIMARY KEY, title TEXT NOT NULL, positionMs INTEGER NOT NULL,
                durationMs INTEGER NOT NULL, externalSubtitlePath TEXT, subtitleDelayMs INTEGER NOT NULL,
                audioDelayMs INTEGER NOT NULL, playbackSpeed REAL NOT NULL, lastPlayedAt INTEGER NOT NULL
            )""")
            db.execSQL("CREATE TABLE stream_history (url TEXT NOT NULL PRIMARY KEY, title TEXT NOT NULL, addedAt INTEGER NOT NULL)")
            if (version >= 2) db.execSQL("""CREATE TABLE vault_videos (
                id TEXT NOT NULL PRIMARY KEY, displayName TEXT NOT NULL, durationMs INTEGER NOT NULL,
                sizeBytes INTEGER NOT NULL, width INTEGER NOT NULL, height INTEGER NOT NULL, mimeType TEXT NOT NULL,
                encryptedFilePath TEXT NOT NULL, encryptedThumbPath TEXT, originalFolderName TEXT NOT NULL, addedAt INTEGER NOT NULL
            )""")
            if (version >= 3) {
                db.execSQL("ALTER TABLE playback_states ADD COLUMN completed INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE playback_states ADD COLUMN hasPlayed INTEGER NOT NULL DEFAULT 0")
            }
            if (version >= 5) {
                db.execSQL("CREATE TABLE hidden_playback_history (uriString TEXT NOT NULL PRIMARY KEY)")
                db.execSQL("INSERT INTO hidden_playback_history VALUES ('kept-hidden')")
            }
            if (version >= 6) db.execSQL("CREATE INDEX index_playback_states_lastPlayedAt ON playback_states(lastPlayedAt)")
            insertData(db)
            db.version = version
        }
    }
}
