package com.vlcxplayer.app

import android.app.Application
import android.content.Context
import android.net.Uri
import android.database.sqlite.SQLiteDatabaseCorruptException
import androidx.datastore.core.CorruptionException
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.request.crossfade
import coil3.memory.MemoryCache
import com.vlcxplayer.app.data.local.AppDatabase
import com.vlcxplayer.app.data.local.AppSettings
import com.vlcxplayer.app.data.local.VaultDao
import com.vlcxplayer.app.data.local.PlaybackHistoryStore
import com.vlcxplayer.app.data.local.PortableBackupRepository
import com.vlcxplayer.app.data.local.StorageArea
import com.vlcxplayer.app.data.local.StorageFailure
import com.vlcxplayer.app.data.local.UserPreferences
import com.vlcxplayer.app.data.media.FastVideoThumbFetcher
import com.vlcxplayer.app.data.vault.VaultRepository
import com.vlcxplayer.app.data.vault.DisabledVaultDao
import com.vlcxplayer.app.data.vault.VaultArchive
import com.vlcxplayer.app.data.vault.VaultBackups
import com.vlcxplayer.app.data.vault.VaultCrypto
import com.vlcxplayer.app.data.vault.VaultProfile
import com.vlcxplayer.app.data.vault.VaultRecoveryProfiles
import com.vlcxplayer.app.data.subtitle.SubtitleAssetStore
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap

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
    internal var vaultTrashPreferencesName: String = "vault_bin"
        private set

    private val storageCheck = Mutex()
    private val vaultRestore = Mutex()
    private var prepared = false
    internal var usingSeparatePublicStorage: Boolean = false
        private set
    private lateinit var legacyDatabase: AppDatabase
    private lateinit var legacyPreferences: UserPreferences
    private var publicFallbackDatabase: AppDatabase? = null
    private var publicFallbackPreferences: UserPreferences? = null
    private lateinit var profiles: VaultRecoveryProfiles
    private val profileDbs = ConcurrentHashMap<String, AppDatabase>()
    private val profilePrefs = ConcurrentHashMap<String, UserPreferences>()
    @Volatile private var activeProfileId: String? = null
    @Volatile private var vaultEpoch = 0L
    private val _vaultRecoveryReceipt = MutableStateFlow<VaultRecoveryResult?>(null)
    internal val vaultRecoveryReceipt = _vaultRecoveryReceipt.asStateFlow()
    internal fun consumeVaultRecoveryReceipt(result: VaultRecoveryResult): Boolean =
        _vaultRecoveryReceipt.compareAndSet(result, null)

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

    private fun attachVault(db: AppDatabase?, prefs: UserPreferences, profile: VaultProfile?) {
        if (::vaultRepository.isInitialized) vaultRepository.lock()
        val epoch = ++vaultEpoch
        _vaultRecoveryRequired.value = db == null
        activeProfileId = profile?.id
        vaultDao = db?.vaultDao() ?: DisabledVaultDao
        vaultTrashPreferencesName = profile?.trashName ?: "vault_bin"
        vaultRepository = VaultRepository(this, vaultDao, prefs, profile,
            available = { vaultEpoch == epoch && !vaultRecoveryRequired.value },
            onKeyUnavailable = { if (vaultEpoch == epoch) lockVaultForRecovery() })
    }

    private fun dbForProfile(profile: VaultProfile): AppDatabase =
        profileDbs.computeIfAbsent(profile.id) {
            AppDatabase.build(this, profile.database.absolutePath) {
                if (activeProfileId == profile.id) lockVaultForRecovery()
            }
        }

    private fun prefsForProfile(profile: VaultProfile): UserPreferences =
        profilePrefs.computeIfAbsent(profile.id) {
            UserPreferences(profile.preferences, File(profile.root, "quarantine")) {
                if (activeProfileId == profile.id) lockVaultForRecovery()
            }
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

            val selection = readIfHealthy { profiles.selected() to true }
            val profile = selection?.first
            if (profile != null) {
                val recoveredPrefs = prefsForProfile(profile)
                val configured = profile.preferences.isFile && profile.database.isFile &&
                    readIfHealthy { recoveredPrefs.verifyStorage().isVaultPinConfigured } == true &&
                    readIfHealthy { VaultCrypto.hasWrappingKey(profile.keyAlias) } == true
                val recoveredDb = if (configured)
                    readIfHealthy { dbForProfile(profile).also { it.openHelper.writableDatabase } } else null
                attachVault(recoveredDb, recoveredPrefs, profile)
            } else {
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
                val usable = selection != null && legacySettings != null && legacyDb != null &&
                    indexReadable != null && !unreadableMedia && keyAvailable &&
                    (!hasWrappedMaterial || configured) && (!legacyCiphertext || (configured && indexReadable)) &&
                    (!indexReadable || configured)
                attachVault(legacyDb.takeIf { usable }, legacyPreferences, null)
            }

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

    internal data class VaultRecoveryResult(val restored: Int, val unreadable: Int)

    internal suspend fun recoverVaultOnDevice(folder: Uri, newPin: String, code: String): VaultRecoveryResult? =
        vaultRestore.withLock {
            if (!::vaultRepository.isInitialized || vaultRepository.isUnlocked() || newPin.length != 4 || newPin.any { it !in '0'..'9' }) return@withLock null
            withContext(Dispatchers.IO) {
                val secret = readIfHealthy { VaultArchive.parseCode(code) } ?: return@withContext null
                val local = VaultCrypto.generateRandomAes256Key()
                var profile: VaultProfile? = null
                var selected = false
                var selecting = false
                try {
                    val staged = profiles.stage().also { profile = it }
                    val db = dbForProfile(staged)
                    val backups = VaultBackups(this@XPlayerApplication, db.vaultDao(), staged) { null }
                    val (restored, unreadable) = backups.restoreIntoFreshProfile(folder, local, secret)
                    if (restored == 0) return@withContext null
                    val salt = VaultCrypto.generateSaltBase64()
                    val hash = VaultCrypto.hashPinBase64(newPin, salt)
                    val prefs = prefsForProfile(staged)
                    prefs.setVaultCredentials(salt, hash, VaultCrypto.wrapMasterKeyWithKeystore(local, staged.keyAlias))
                    val readback = prefs.verifyStorage()
                    check(readback.isVaultPinConfigured)
                    val verifiedKey = VaultCrypto.unwrapMasterKeyWithKeystore(readback.vaultWrappedMasterKey, staged.keyAlias)
                    try { check(verifiedKey.contentEquals(local)) } finally { verifiedKey.fill(0) }
                    coroutineContext.ensureActive()

                    // This pointer is the sole activation step. Never delete an attempted
                    // generation once pointer publication might have committed.
                    val result = VaultRecoveryResult(restored, unreadable)
                    withContext(NonCancellable) {
                        selecting = true
                        storageCheck.withLock {
                            profiles.activate(staged)
                            attachVault(db, prefs, staged)
                            selected = true
                            _vaultRecoveryReceipt.value = result
                        }
                    }
                    result
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    null
                } finally {
                    secret.fill(0)
                    local.fill(0)
                    profile?.takeUnless { selected || selecting }?.let { rejected ->
                        readIfHealthy { profileDbs.remove(rejected.id)?.close() }
                        profilePrefs.remove(rejected.id)
                        readIfHealthy { rejected.root.deleteRecursively() }
                    }
                }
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
        profiles = VaultRecoveryProfiles(this)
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
