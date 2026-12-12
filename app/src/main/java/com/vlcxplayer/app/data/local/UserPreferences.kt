package com.vlcxplayer.app.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "xplayer_prefs")

enum class SortOrder(val label: String) {
    DATE_DESC("Date (Newest)"),
    NAME_ASC("Name (A–Z)"),
    SIZE_DESC("Size (Largest)"),
    DURATION_DESC("Length (Longest)")
}

enum class LibraryTab {
    FOLDERS,
    ALL_VIDEOS,
    VAULT,
    STREAMS
}

data class AppSettings(
    val oledDarkMode: Boolean = true,
    val paletteId: String = "IRIS",
    val autoMatchLocalSubtitles: Boolean = true,
    val localSubtitleFolderUri: String = "",
    val subtitleLanguage: String = "eng",
    val openSubtitlesApiKey: String = "",
    val subDlApiKey: String = "",
    val autoSyncOnDownload: Boolean = true,
    val hardwareAcceleration: Boolean = true,
    val isGridView: Boolean = false,
    val sortOrder: SortOrder = SortOrder.DATE_DESC,
    val vaultPinSalt: String = "",
    val vaultPinHash: String = "",
    val vaultWrappedMasterKey: String = ""
) {
    val isVaultPinConfigured: Boolean
        get() = vaultPinSalt.isNotBlank() && vaultPinHash.isNotBlank() && vaultWrappedMasterKey.isNotBlank()
}

class UserPreferences internal constructor(private val store: DataStore<Preferences>) {
    constructor(context: Context) : this(context.applicationContext.dataStore)

    private object Keys {
        val PALETTE = stringPreferencesKey("color_palette")
        val OLED_DARK_MODE = booleanPreferencesKey("oled_dark_mode")
        val AUTO_MATCH_LOCAL_SUBS = booleanPreferencesKey("auto_match_local_subs")
        val LOCAL_SUB_FOLDER_URI = stringPreferencesKey("local_sub_folder_uri")
        val SUBTITLE_LANG = stringPreferencesKey("subtitle_lang")
        val OS_API_KEY = stringPreferencesKey("os_api_key")
        val SUBDL_API_KEY = stringPreferencesKey("subdl_api_key")
        val AUTO_SYNC = booleanPreferencesKey("auto_sync_on_download")
        val HW_ACCEL = booleanPreferencesKey("hw_accel")
        val GRID_VIEW = booleanPreferencesKey("grid_view")
        val SORT_ORDER = stringPreferencesKey("sort_order")
        val VAULT_PIN_SALT = stringPreferencesKey("vault_pin_salt")
        val VAULT_PIN_HASH = stringPreferencesKey("vault_pin_hash")
        val VAULT_WRAPPED_KEY = stringPreferencesKey("vault_wrapped_master_key")
    }

    val settings: Flow<AppSettings> = store.data.map { prefs ->
        AppSettings(
            paletteId = prefs[Keys.PALETTE] ?: "IRIS",
            oledDarkMode = prefs[Keys.OLED_DARK_MODE] ?: true,
            autoMatchLocalSubtitles = prefs[Keys.AUTO_MATCH_LOCAL_SUBS] ?: true,
            localSubtitleFolderUri = prefs[Keys.LOCAL_SUB_FOLDER_URI] ?: "",
            subtitleLanguage = prefs[Keys.SUBTITLE_LANG] ?: "eng",
            openSubtitlesApiKey = prefs[Keys.OS_API_KEY] ?: "",
            subDlApiKey = prefs[Keys.SUBDL_API_KEY] ?: "",
            autoSyncOnDownload = prefs[Keys.AUTO_SYNC] ?: true,
            hardwareAcceleration = prefs[Keys.HW_ACCEL] ?: true,
            isGridView = prefs[Keys.GRID_VIEW] ?: false,
            sortOrder = runCatching {
                SortOrder.valueOf(prefs[Keys.SORT_ORDER] ?: SortOrder.DATE_DESC.name)
            }.getOrDefault(SortOrder.DATE_DESC),
            vaultPinSalt = prefs[Keys.VAULT_PIN_SALT] ?: "",
            vaultPinHash = prefs[Keys.VAULT_PIN_HASH] ?: "",
            vaultWrappedMasterKey = prefs[Keys.VAULT_WRAPPED_KEY] ?: ""
        )
    }

    suspend fun setVaultCredentials(salt: String, pinHash: String, wrappedMasterKey: String) {
        store.edit {
            it[Keys.VAULT_PIN_SALT] = salt
            it[Keys.VAULT_PIN_HASH] = pinHash
            check(it[Keys.VAULT_WRAPPED_KEY].isNullOrBlank())
            it[Keys.VAULT_WRAPPED_KEY] = wrappedMasterKey
        }
    }

    suspend fun updateVaultPinHash(salt: String, pinHash: String) {
        store.edit {
            it[Keys.VAULT_PIN_SALT] = salt
            it[Keys.VAULT_PIN_HASH] = pinHash
        }
    }

    /** Saves only fields edited together by Settings; concurrent Vault, grid and sort writes are preserved. */
    suspend fun saveSettings(settings: AppSettings) {
        store.edit {
            it[Keys.OLED_DARK_MODE] = settings.oledDarkMode
            it[Keys.PALETTE] = settings.paletteId
            it[Keys.AUTO_MATCH_LOCAL_SUBS] = settings.autoMatchLocalSubtitles
            it[Keys.SUBTITLE_LANG] = settings.subtitleLanguage
            it[Keys.OS_API_KEY] = settings.openSubtitlesApiKey.trim()
            it[Keys.SUBDL_API_KEY] = settings.subDlApiKey.trim()
            it[Keys.AUTO_SYNC] = settings.autoSyncOnDownload
            it[Keys.HW_ACCEL] = settings.hardwareAcceleration
        }
    }

    suspend fun setAppearance(enabled: Boolean, paletteId: String) {
        store.edit {
            it[Keys.OLED_DARK_MODE] = enabled
            it[Keys.PALETTE] = paletteId
        }
    }

    suspend fun setAutoMatchLocalSubtitles(enabled: Boolean) {
        store.edit { it[Keys.AUTO_MATCH_LOCAL_SUBS] = enabled }
    }

    suspend fun setLocalSubtitleFolderUri(uri: String) {
        store.edit { it[Keys.LOCAL_SUB_FOLDER_URI] = uri }
    }

    suspend fun setSubtitleLanguage(lang: String) {
        store.edit { it[Keys.SUBTITLE_LANG] = lang }
    }

    suspend fun setOpenSubtitlesApiKey(key: String) {
        store.edit { it[Keys.OS_API_KEY] = key.trim() }
    }

    suspend fun setSubDlApiKey(key: String) {
        store.edit { it[Keys.SUBDL_API_KEY] = key.trim() }
    }

    suspend fun setAutoSyncOnDownload(enabled: Boolean) {
        store.edit { it[Keys.AUTO_SYNC] = enabled }
    }

    suspend fun setHardwareAcceleration(enabled: Boolean) {
        store.edit { it[Keys.HW_ACCEL] = enabled }
    }

    suspend fun setGridView(grid: Boolean) {
        store.edit { it[Keys.GRID_VIEW] = grid }
    }

    suspend fun setSortOrder(order: SortOrder) {
        store.edit { it[Keys.SORT_ORDER] = order.name }
    }
}
