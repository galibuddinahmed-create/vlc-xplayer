package com.vlcxplayer.app

import android.app.Application
import android.content.Context
import android.database.sqlite.SQLiteDatabaseCorruptException
import androidx.datastore.core.CorruptionException
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.request.crossfade
import coil3.memory.MemoryCache
import com.vlcxplayer.app.data.local.AppDatabase
import com.vlcxplayer.app.data.local.VaultDao
import com.vlcxplayer.app.data.local.PlaybackHistoryStore
import com.vlcxplayer.app.data.local.PortableBackupRepository
import com.vlcxplayer.app.data.local.StorageArea
import com.vlcxplayer.app.data.local.StorageFailure
import com.vlcxplayer.app.data.local.UserPreferences
import com.vlcxplayer.app.data.media.FastVideoThumbFetcher
import com.vlcxplayer.app.data.vault.VaultRepository
import com.vlcxplayer.app.data.vault.DisabledVaultDao
import com.vlcxplayer.app.data.vault.VaultCrypto
import com.vlcxplayer.app.data.subtitle.SubtitleAssetStore
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

class XPlayerApplication : Application(), SingletonImageLoader.Factory {

    private val playlists = android.util.LruCache<String, Pair<List<String>, List<String>>>(3)

    fun storePlaylist(uris: List<String>, titles: List<String>): String {
        val token = java.util.UUID.randomUUID().toString()
        playlists.put(token, uris to titles)
        return token
    }

    fun playlist(token: String) = playlists.get(token)

    private val writes = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)
    internal lateinit var playbackHistory: PlaybackHistoryStore
        private set

    lateinit var database: AppDatabase
        private set

    lateinit var preferences: UserPreferences
        private set

    lateinit var vaultRepository: VaultRepository
        private set

    internal lateinit var vaultDao: VaultDao
        private set

    private val storageCheck = Mutex()
    private var prepared = false
    internal var usingSeparatePublicStorage: Boolean = false
        private set
    private lateinit var legacyDatabase: AppDatabase
    private lateinit var legacyPreferences: UserPreferences
    private var publicFallbackDatabase: AppDatabase? = null
    private var publicFallbackPreferences: UserPreferences? = null
    @Volatile private var vaultEpoch = 0L

    private val _vaultRecoveryRequired = MutableStateFlow(false)
    internal val vaultRecoveryRequired = _vaultRecoveryRequired.asStateFlow()
    private val _storageFailure = MutableStateFlow<StorageFailure?>(null)
    internal val storageFailure = _storageFailure.asStateFlow()

    private fun reportStorageFailure(failure: StorageFailure) {
        _storageFailure.value = failure
    }

    private fun lockVaultForRecovery() {
        _vaultRecoveryRequired.value = true
        if (::vaultRepository.isInitialized) vaultRepository.lock()
    }

    internal fun reportStorageReadFailure(area: StorageArea, error: Exception) {
        if (area == StorageArea.VAULT) {
            lockVaultForRecovery()
            return
        }
        val existing = _storageFailure.value
        if (existing?.corruption != true) {
            reportStorageFailure(StorageFailure(
                area, corruption = error is CorruptionException || error is SQLiteDatabaseCorruptException
            ))
        }
    }

    internal fun <T> monitorStorageReads(flow: Flow<T>, area: StorageArea): Flow<T> =
        flow.catch { failure ->
            if (failure !is Exception || failure is CancellationException) throw failure
            reportStorageReadFailure(area, failure)
            if (area == StorageArea.VAULT) {
                // No fallback Vault records. The Vault tab observes recovery status.
                // Other tabs must keep their independent media/state collectors alive.
                return@catch
            }
            awaitCancellation()
        }

    private suspend inline fun <T> readIfHealthy(block: () -> T): T? =
        try { block() } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { null }

    private fun attachVault(db: AppDatabase?, prefs: UserPreferences) {
        if (::vaultRepository.isInitialized) vaultRepository.lock()
        val epoch = ++vaultEpoch
        _vaultRecoveryRequired.value = db == null
        vaultDao = db?.vaultDao() ?: DisabledVaultDao
        vaultRepository = VaultRepository(this, vaultDao, prefs,
            available = { vaultEpoch == epoch && !vaultRecoveryRequired.value },
            onKeyUnavailable = { if (vaultEpoch == epoch) lockVaultForRecovery() })
    }

    /** A storage failure in the original mixed Vault/public layout never blocks public media. */
    internal suspend fun verifyStorage(): StorageFailure? = storageCheck.withLock {
        if (prepared && _storageFailure.value == null) return@withLock null
        withContext(Dispatchers.IO) {
            val legacySettings = readIfHealthy { legacyPreferences.verifyStorage() }
            val legacyMedia = File(filesDir, "vault")
            val mediaFiles = legacyMedia.listFiles()
            val unreadableMedia = legacyMedia.exists() && mediaFiles == null
            val legacyCiphertext = mediaFiles?.any { it.extension.equals("vlt", true) } == true
            val noLegacyIndex = legacyCiphertext && !getDatabasePath(AppDatabase.DATABASE_NAME).isFile
            val legacyDb = if (noLegacyIndex) null
                else readIfHealthy { legacyDatabase.openHelper.writableDatabase; legacyDatabase }

            // Both fallback paths are separate persistent stores. An unreadable original file
            // is never cleared, rewritten with defaults, or renamed to reopen a blank Vault.
            preferences = if (legacySettings != null) legacyPreferences else
                publicFallbackPreferences ?: UserPreferences(this@XPlayerApplication, "xplayer_public_recovery", ::reportStorageFailure).also { publicFallbackPreferences = it }
            if (readIfHealthy { preferences.verifyStorage() } == null) {
                return@withContext StorageFailure(StorageArea.SETTINGS, corruption = true).also(::reportStorageFailure)
            }
            database = legacyDb ?: publicFallbackDatabase
                ?: AppDatabase.build(this@XPlayerApplication, "vlcxplayer-public-recovery.db", ::reportStorageFailure)
                    .also { publicFallbackDatabase = it }
            if (readIfHealthy { database.openHelper.writableDatabase } == null) {
                return@withContext StorageFailure(StorageArea.DATABASE, corruption = true).also(::reportStorageFailure)
            }
            usingSeparatePublicStorage = preferences !== legacyPreferences || database !== legacyDatabase
            playbackHistory = PlaybackHistoryStore(database.playbackStateDao(), writes)

            val configured = legacySettings?.isVaultPinConfigured == true
            val hasWrappedMaterial = legacySettings?.let {
                it.vaultWrappedMasterKey.isNotBlank() || it.vaultPinHash.isNotBlank() || it.vaultPinSalt.isNotBlank()
            } == true
            val keyAvailable = !configured || readIfHealthy { VaultCrypto.hasWrappingKey() } == true
            val indexReadable = legacyDb?.let { db ->
                readIfHealthy {
                    db.openHelper.writableDatabase.query("SELECT 1 FROM vault_videos LIMIT 1").use { it.moveToFirst() }
                }
            }
            val usable = legacySettings != null && legacyDb != null &&
                indexReadable != null && !unreadableMedia && keyAvailable &&
                (!hasWrappedMaterial || configured) && (!legacyCiphertext || (configured && indexReadable)) &&
                (!indexReadable || configured)
            attachVault(legacyDb.takeIf { usable }, legacyPreferences)

            prepared = true
            _storageFailure.value = null
            val chosenDb = database
            val chosenPrefs = preferences
            writes.launch {
                readIfHealthy {
                    PortableBackupRepository(this@XPlayerApplication, chosenDb.playbackStateDao(), chosenPrefs)
                        .resumePendingImport()
                }
                // Do not prune against a fallback history with missing references to old assets.
                if (legacyDb != null) readIfHealthy {
                    SubtitleAssetStore(filesDir).pruneUnreferencedWorkingFiles(legacyDb.playbackStateDao().savedSubtitlePaths())
                }
            }
            null
        }
    }

    override fun onCreate() {
        super.onCreate()
        legacyDatabase = AppDatabase.build(this, AppDatabase.DATABASE_NAME) { failure ->
            if (prepared && database === legacyDatabase) reportStorageFailure(failure)
        }
        legacyPreferences = UserPreferences(this, { failure ->
            if (prepared && preferences === legacyPreferences) reportStorageFailure(failure)
        })
    }

    override fun newImageLoader(context: Context): ImageLoader {
        return ImageLoader.Builder(context)
            .components {
                add(FastVideoThumbFetcher.Factory(this@XPlayerApplication))
            }
            .memoryCache {
                MemoryCache.Builder()
                    .maxSizePercent(context, 0.28)
                    .build()
            }
            .crossfade(false)
            .build()
    }
}
