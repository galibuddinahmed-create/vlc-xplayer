package com.vlcxplayer.app

import android.app.Application
import kotlinx.coroutines.launch
import android.graphics.Bitmap
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.memory.MemoryCache
import com.vlcxplayer.app.data.local.AppDatabase
import com.vlcxplayer.app.data.local.UserPreferences
import com.vlcxplayer.app.data.media.FastVideoThumbFetcher
import com.vlcxplayer.app.data.vault.VaultRepository

class XPlayerApplication : Application(), ImageLoaderFactory {

    private val playlists = android.util.LruCache<String, Pair<List<String>, List<String>>>(3)

    fun storePlaylist(uris: List<String>, titles: List<String>): String {
        val token = java.util.UUID.randomUUID().toString()
        playlists.put(token, uris to titles)
        return token
    }

    fun playlist(token: String) = playlists.get(token)

    private val writes = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)
    private var lastSave: kotlinx.coroutines.Job? = null

    @Synchronized
    fun enqueuePlaybackSave(save: suspend () -> Unit) {
        val previous = lastSave
        lastSave = writes.launch {
            previous?.join()
            save()
        }
    }

    lateinit var database: AppDatabase
        private set

    lateinit var preferences: UserPreferences
        private set

    lateinit var vaultRepository: VaultRepository
        private set

    override fun onCreate() {
        super.onCreate()
        database = AppDatabase.getInstance(this)
        preferences = UserPreferences(this)
        vaultRepository = VaultRepository(this, database.vaultDao(), preferences)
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
