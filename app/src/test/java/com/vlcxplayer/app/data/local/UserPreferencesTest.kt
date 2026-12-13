package com.vlcxplayer.app.data.local

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import java.io.IOException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UserPreferencesTest {
    private class RecordingStore : DataStore<Preferences> {
        private val state = MutableStateFlow<Preferences>(emptyPreferences())
        override val data: Flow<Preferences> = state
        var attempts = 0
        var failWrites = false

        override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences {
            attempts++
            val edited = transform(state.value)
            if (failWrites) throw IOException("Unavailable")
            state.value = edited
            return edited
        }
    }

    @Test fun settingsFieldsCommitInOneEditAndDoNotTouchUnrelatedData() = runBlocking {
        val store = RecordingStore()
        val prefs = UserPreferences(store)
        prefs.setGridView(true)
        prefs.setSortOrder(SortOrder.NAME_ASC)
        prefs.setLocalSubtitleFolderUri("content://example/folder")
        val retiredKey = stringPreferencesKey("vault_wrapped_master_key")
        store.edit { it[retiredKey] = "wrapped" }
        val before = store.attempts

        prefs.saveSettings(AppSettings(
            oledDarkMode = false, paletteId = "OCEAN", autoMatchLocalSubtitles = false,
            subtitleLanguage = "ara", openSubtitlesApiKey = " open-key ",
            subDlApiKey = " sub-key ", autoSyncOnDownload = false, hardwareAcceleration = false
        ))

        val saved = prefs.settings.first()
        assertEquals(1, store.attempts - before)
        assertFalse(saved.oledDarkMode)
        assertEquals("OCEAN", saved.paletteId)
        assertFalse(saved.autoMatchLocalSubtitles)
        assertEquals("ara", saved.subtitleLanguage)
        assertEquals("open-key", saved.openSubtitlesApiKey)
        assertEquals("sub-key", saved.subDlApiKey)
        assertFalse(saved.autoSyncOnDownload)
        assertFalse(saved.hardwareAcceleration)
        assertTrue(saved.isGridView)
        assertEquals(SortOrder.NAME_ASC, saved.sortOrder)
        assertEquals("content://example/folder", saved.localSubtitleFolderUri)
        assertEquals("wrapped", store.data.first()[retiredKey])
    }

    @Test fun failedSettingsTransactionEmitsNoPartialSnapshot() = runBlocking {
        val store = RecordingStore()
        val prefs = UserPreferences(store)
        val previous = prefs.settings.first()
        store.failWrites = true

        val failure = runCatching {
            prefs.saveSettings(previous.copy(paletteId = "OCEAN", oledDarkMode = false, subtitleLanguage = "ara"))
        }.exceptionOrNull()

        assertTrue(failure is IOException)
        assertEquals(1, store.attempts)
        assertEquals(previous, prefs.settings.first())
    }
}
