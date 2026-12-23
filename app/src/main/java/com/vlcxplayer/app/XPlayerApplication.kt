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
import com.vlcxplayer.app.data.local.PlaybackHistoryStore
import com.vlcxplayer.app.data.local.PortableBackupRepository
import com.vlcxplayer.app.data.local.StorageArea
import com.vlcxplayer.app.data.local.StorageFailure
import com.vlcxplayer.app.data.local.UserPreferences
import com.vlcxplayer.app.data.media.FastVideoThumbFetcher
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

    private val storageCheck = Mutex()
    private var prepared = false
    internal var usingSeparatePublicStorage: Boolean = false
        private set
    private lateinit var legacyDatabase: AppDatabase
    private lateinit var legacyPreferences: UserPreferences
    private var publicFallbackDatabase: AppDatabase? = null
    private var publicFallbackPreferences: UserPreferences? = null
    private val _storageFailure = MutableStateFlow<StorageFailure?>(null)
    internal val storageFailure = _storageFailure.asStateFlow()

    private fun reportStorageFailure(failure: StorageFailure) {
        _storageFailure.value = failure
    }

    private fun isCorruption(error: Throwable): Boolean {
        var current: Throwable? = error
        while (current != null) {
            when (current) {
                is CorruptionException,
                is SQLiteDatabaseCorruptException -> return true
                is IllegalStateException -> {
                    val msg = current.message
                    if (msg != null && (
                            msg.contains("Room", ignoreCase = true) ||
                            msg.contains("schema", ignoreCase = true) ||
                            msg.contains("migration", ignoreCase = true) ||
                            msg.contains("integrity", ignoreCase = true)
                        )
                    ) return true
                }
            }
            current = current.cause
        }
        return false
    }

    internal fun reportStorageReadFailure(area: StorageArea, error: Throwable) {
        val existing = _storageFailure.value
        if (existing?.corruption != true) {
            reportStorageFailure(StorageFailure(area, corruption = isCorruption(error)))
        }
    }

    internal fun <T> monitorStorageReads(flow: Flow<T>, area: StorageArea): Flow<T> =
        flow.catch { failure ->
            if (failure !is Exception || failure is CancellationException) throw failure
            reportStorageReadFailure(area, failure)
            awaitCancellation()
        }

    private suspend inline fun <T> attemptRead(block: () -> T): Result<T> =
        try {
            Result.success(block())
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Result.failure(error)
        }

    private suspend inline fun <T> readIfHealthy(block: () -> T): T? =
        attemptRead(block).getOrNull()

    internal suspend fun verifyStorage(): StorageFailure? = storageCheck.withLock {
        if (prepared && _storageFailure.value == null) return@withLock null
        withContext(Dispatchers.IO) {
            // Both fallback paths are separate persistent stores. An unreadable original file
            // is never cleared or rewritten with defaults.
            val legacySettingsResult = attemptRead { legacyPreferences.verifyStorage() }
            val legacySettingsError = legacySettingsResult.exceptionOrNull()
            val legacySettingsHealthy = legacySettingsResult.isSuccess
            if (legacySettingsError != null && !isCorruption(legacySettingsError)) {
                return@withContext StorageFailure(StorageArea.SETTINGS, corruption = false).also(::reportStorageFailure)
            }
            val chosenPrefs = if (legacySettingsHealthy) {
                legacyPreferences
            } else {
                val fallback = publicFallbackPreferences
                    ?: UserPreferences(this@XPlayerApplication, "xplayer_public_recovery", ::reportStorageFailure)
                        .also { publicFallbackPreferences = it }
                val fallbackError = attemptRead { fallback.verifyStorage() }.exceptionOrNull()
                if (fallbackError != null) {
                    return@withContext StorageFailure(StorageArea.SETTINGS, corruption = isCorruption(fallbackError))
                        .also(::reportStorageFailure)
                }
                fallback
            }

            val legacyDbResult = attemptRead { legacyDatabase.openHelper.writableDatabase }
            val legacyDbError = legacyDbResult.exceptionOrNull()
            val legacyDbHealthy = legacyDbResult.isSuccess
            if (legacyDbError != null && !isCorruption(legacyDbError)) {
                return@withContext StorageFailure(StorageArea.DATABASE, corruption = false).also(::reportStorageFailure)
            }
            val chosenDb = if (legacyDbHealthy) {
                legacyDatabase
            } else {
                val fallback = publicFallbackDatabase
                    ?: AppDatabase.build(this@XPlayerApplication, "vlcxplayer-public-recovery.db", ::reportStorageFailure)
                        .also { publicFallbackDatabase = it }
                val fallbackError = attemptRead { fallback.openHelper.writableDatabase }.exceptionOrNull()
                if (fallbackError != null) {
                    return@withContext StorageFailure(StorageArea.DATABASE, corruption = isCorruption(fallbackError))
                        .also(::reportStorageFailure)
                }
                fallback
            }

            val databaseChanged = !::database.isInitialized || !::playbackHistory.isInitialized || database !== chosenDb
            preferences = chosenPrefs
            database = chosenDb
            usingSeparatePublicStorage = preferences !== legacyPreferences || database !== legacyDatabase
            if (databaseChanged) {
                playbackHistory = PlaybackHistoryStore(
                    database.playbackStateDao(),
                    writes,
                    onStorageError = { error -> reportStorageReadFailure(StorageArea.DATABASE, error) }
                )
            }

            prepared = true
            _storageFailure.value = null
            // Never merge a pending backup import from one store pair into the other.
            val matchingPair = (legacyDbHealthy && legacySettingsHealthy) || (!legacyDbHealthy && !legacySettingsHealthy)
            writes.launch {
                if (matchingPair) {
                    readIfHealthy {
                        PortableBackupRepository(this@XPlayerApplication, chosenDb.playbackStateDao(), chosenPrefs)
                            .resumePendingImport()
                    }
                }
                // Do not prune against a fallback history with missing references to old assets.
                if (legacyDbHealthy) readIfHealthy {
                    SubtitleAssetStore(filesDir).pruneUnreferencedWorkingFiles(legacyDatabase.playbackStateDao().savedSubtitlePaths())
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
