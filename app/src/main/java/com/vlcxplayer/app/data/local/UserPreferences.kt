package com.vlcxplayer.app.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.preferencesDataStoreFile
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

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
    val vaultWrappedMasterKey: String = "",
    val autoFetchOnlineSubtitles: Boolean = false,
    val subtitleAppearance: SubtitleAppearance = SubtitleAppearance()
) {
    val isVaultPinConfigured: Boolean
        get() = vaultPinSalt.isNotBlank() && vaultPinHash.isNotBlank() && vaultWrappedMasterKey.isNotBlank()
}

class UserPreferences internal constructor(private val store: DataStore<Preferences>) {
    internal constructor(context: Context, report: (StorageFailure) -> Unit) : this(
        PreferenceDataStoreFactory.create(
            // This callback never returns a replacement, so DataStore cannot rewrite
            // the file. Preserve the damaged bytes and propagate the original failure.
            corruptionHandler = ReplaceFileCorruptionHandler { failure ->
                PreservePreferencesCorruption(
                    context.preferencesDataStoreFile("xplayer_prefs"), context.storageQuarantineDir(), report
                ).preserveAndThrow(failure)
            },
            produceFile = { context.preferencesDataStoreFile("xplayer_prefs") }
        )
    )

    /** Raw read: loading errors cannot be interpreted as defaults or a clean install. */
    internal suspend fun verifyStorage(): AppSettings = settings.first()

    private object Keys {
        val PALETTE = stringPreferencesKey("color_palette")
        val OLED_DARK_MODE = booleanPreferencesKey("oled_dark_mode")
        val AUTO_MATCH_LOCAL_SUBS = booleanPreferencesKey("auto_match_local_subs")
        val LOCAL_SUB_FOLDER_URI = stringPreferencesKey("local_sub_folder_uri")
        val SUBTITLE_LANG = stringPreferencesKey("subtitle_lang")
        val OS_API_KEY = stringPreferencesKey("os_api_key")
        val SUBDL_API_KEY = stringPreferencesKey("subdl_api_key")
        val AUTO_SYNC = booleanPreferencesKey("auto_sync_on_download")
        val AUTO_FETCH_ONLINE_SUBS = booleanPreferencesKey("auto_fetch_online_subs")
        val SUBTITLE_TEXT_SCALE = intPreferencesKey("subtitle_text_scale")
        val SUBTITLE_BG_OPACITY = intPreferencesKey("subtitle_bg_opacity")
        val SUBTITLE_BOTTOM_MARGIN = intPreferencesKey("subtitle_bottom_margin")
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
            autoFetchOnlineSubtitles = prefs[Keys.AUTO_FETCH_ONLINE_SUBS] ?: false,
            subtitleAppearance = SubtitleAppearance(
                prefs[Keys.SUBTITLE_TEXT_SCALE] ?: 100,
                prefs[Keys.SUBTITLE_BG_OPACITY] ?: 0,
                prefs[Keys.SUBTITLE_BOTTOM_MARGIN] ?: 0
            ).normalized(),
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
            it[Keys.AUTO_FETCH_ONLINE_SUBS] = settings.autoFetchOnlineSubtitles
            val subtitles = settings.subtitleAppearance.normalized()
            it[Keys.SUBTITLE_TEXT_SCALE] = subtitles.textScalePct
            it[Keys.SUBTITLE_BG_OPACITY] = subtitles.backgroundOpacityPct
            it[Keys.SUBTITLE_BOTTOM_MARGIN] = subtitles.bottomMarginPx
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
    /** Restores only non-secret portable values; retain grants, provider keys and Vault credentials. */
    internal suspend fun applyPortableSettings(settings: PortableSettings) {
        store.edit {
            it[Keys.OLED_DARK_MODE] = settings.oledDarkMode
            it[Keys.PALETTE] = settings.paletteId
            it[Keys.AUTO_MATCH_LOCAL_SUBS] = settings.autoMatchLocalSubtitles
            it[Keys.SUBTITLE_LANG] = settings.subtitleLanguage
            it[Keys.AUTO_SYNC] = settings.autoSyncOnDownload
            it[Keys.HW_ACCEL] = settings.hardwareAcceleration
            it[Keys.GRID_VIEW] = settings.isGridView
            it[Keys.SORT_ORDER] = settings.sortOrder
            val subtitles = settings.subtitleAppearance.normalized()
            it[Keys.SUBTITLE_TEXT_SCALE] = subtitles.textScalePct
            it[Keys.SUBTITLE_BG_OPACITY] = subtitles.backgroundOpacityPct
            it[Keys.SUBTITLE_BOTTOM_MARGIN] = subtitles.bottomMarginPx
        }
    }

}
