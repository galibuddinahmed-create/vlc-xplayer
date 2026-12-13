package com.vlcxplayer.app

import android.app.Application
import android.graphics.Bitmap
import android.database.sqlite.SQLiteDatabaseCorruptException
import androidx.datastore.core.CorruptionException
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.memory.MemoryCache
import com.vlcxplayer.app.data.local.AppDatabase
import com.vlcxplayer.app.data.local.PlaybackHistoryStore
import com.vlcxplayer.app.data.local.StorageArea
import com.vlcxplayer.app.data.local.StorageFailure
import com.vlcxplayer.app.data.local.UserPreferences
import com.vlcxplayer.app.data.media.FastVideoThumbFetcher
import com.vlcxplayer.app.data.vault.VaultRepository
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

class XPlayerApplication : Application(), ImageLoaderFactory {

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

    private val storageCheck = Mutex()
    private val _storageFailure = MutableStateFlow<StorageFailure?>(null)
    internal val storageFailure = _storageFailure.asStateFlow()

    private fun reportStorageFailure(failure: StorageFailure) {
        _storageFailure.value = failure
    }

    internal fun reportStorageReadFailure(area: StorageArea, error: Exception) {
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
            // Stop the collector pending the recovery screen; do not emit fictitious defaults.
            awaitCancellation()
        }

    internal suspend fun verifyStorage(): StorageFailure? = storageCheck.withLock {
        _storageFailure.value?.takeIf { it.corruption }?.let { return@withLock it }
        _storageFailure.value = null
        withContext(Dispatchers.IO) {
            val settings = try {
                preferences.verifyStorage()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                val problem = _storageFailure.value ?: StorageFailure(
                    StorageArea.SETTINGS, corruption = failure is CorruptionException
                )
                reportStorageFailure(problem)
                return@withContext problem
            }
            // A missing file or missing credentials with existing ciphertext is not
            // a first launch. Neither a blank database nor a new key can recover it.
            val vaultDir = File(filesDir, "vault")
            val vaultFiles = vaultDir.listFiles()
            if (vaultDir.exists() && vaultFiles == null) {
                return@withContext StorageFailure(StorageArea.DATABASE, corruption = false).also(::reportStorageFailure)
            }
            val existingVaultMedia = vaultFiles?.any { it.extension == "vlt" } == true
            if (existingVaultMedia && !settings.isVaultPinConfigured) {
                return@withContext StorageFailure(StorageArea.SETTINGS, corruption = true).also(::reportStorageFailure)
            }
            if (existingVaultMedia && !getDatabasePath(AppDatabase.DATABASE_NAME).isFile) {
                return@withContext StorageFailure(StorageArea.DATABASE, corruption = true).also(::reportStorageFailure)
            }
            try {
                // Opening triggers Room's migration and schema identity validation;
                // no destructive fallback is registered.
                database.openHelper.writableDatabase
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                val problem = _storageFailure.value ?: StorageFailure(StorageArea.DATABASE, corruption = false)
                reportStorageFailure(problem)
                return@withContext problem
            }
            _storageFailure.value
        }
    }

    override fun onCreate() {
        super.onCreate()
        database = AppDatabase.getInstance(this, ::reportStorageFailure)
        playbackHistory = PlaybackHistoryStore(database.playbackStateDao(), writes)
        preferences = UserPreferences(this, ::reportStorageFailure)
        vaultRepository = VaultRepository(this, database.vaultDao(), preferences)
        writes.launch {
            // Never open a separate Room path or prune subtitle data until the storage gate passes.
            if (verifyStorage() == null) {
                runCatching {
                    SubtitleAssetStore(filesDir).pruneUnreferencedWorkingFiles(database.playbackStateDao().savedSubtitlePaths())
                }
            }
        }
    }

    override fun newImageLoader(): ImageLoader {
        return ImageLoader.Builder(this)
            .components {
                add(FastVideoThumbFetcher.Factory(this@XPlayerApplication))
            }
            .memoryCache {
                MemoryCache.Builder(this)
                    .maxSizePercent(0.28)
                    .build()
            }
            .bitmapConfig(Bitmap.Config.RGB_565)
            .allowHardware(true)
            .crossfade(false)
            .build()
    }
}
