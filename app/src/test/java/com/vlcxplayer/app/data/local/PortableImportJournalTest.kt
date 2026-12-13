package com.vlcxplayer.app.data.local

import android.app.Application
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE, application = Application::class)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class PortableImportJournalTest {
    @Test fun confirmedImportCanResumeAfterInterruptionAndNeverOverwritesExistingEntries() = runBlocking {
        val app: Application = RuntimeEnvironment.getApplication()
        val preferences = UserPreferences(app) { error("Unexpected settings corruption") }
        preferences.setVaultCredentials("salt", "hash", "wrapped")
        val s = PortableSettings.from(AppSettings(paletteId = "IRIS", subtitleLanguage = "ara"))
        val old = StreamHistoryEntity("https://existing.invalid/video", "Existing", 10)
        val added = StreamHistoryEntity("https://new.invalid/video", "New", 20)
        val journal = PortableBackupCodec.encode(PortableBackup(settings = s, history = emptyList(),
            extras = PortableExtras(streams = listOf(old.copy(addedAt = 99), added)))).toString(Charsets.UTF_8)
        preferences.stagePortableImport(s, PortableExtras("my-key"), null, journal)
        val staged = preferences.settings.first()
        assertEquals("my-key", staged.openSubtitlesApiKey)
        assertEquals("wrapped", staged.vaultWrappedMasterKey)
        assertNotNull(preferences.pendingPortableImport())

        val room = AppDatabase.build(app, "portable-import.db") { error("Unexpected database corruption") }
        try {
            val dao = room.playbackStateDao()
            dao.upsertStream(old)
            val repo = PortableBackupRepository(app, dao, preferences)
            assertEquals(0 to 1, repo.resumePendingImport())
            assertEquals(0 to 0, repo.resumePendingImport())
            assertNull(preferences.pendingPortableImport())
            assertEquals(10L, dao.streamsForPortableBackup(20).single { it.url == old.url }.addedAt)
            assertEquals(2, dao.streamsForPortableBackup(20).size)
            assertEquals("ara", preferences.settings.first().subtitleLanguage)
        } finally {
            room.close()
        }
    }
}
