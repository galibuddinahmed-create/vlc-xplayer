package com.vlcxplayer.app.data.vault

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.LruCache
import android.util.Size
import com.vlcxplayer.app.data.local.UserPreferences
import com.vlcxplayer.app.data.local.VaultDao
import com.vlcxplayer.app.data.local.VaultVideoEntity
import com.vlcxplayer.app.data.media.VideoItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID

class VaultRepository(
    private val context: Context,
    private val vaultDao: VaultDao,
    private val prefs: UserPreferences
) {
    private val vaultDir: File
        get() = File(context.filesDir, "vault").apply { if (!exists()) mkdirs() }

    @Volatile
    private var unlockedMasterKey: ByteArray? = null

    private val decryptedThumbCache = LruCache<String, Bitmap>(64)

    fun isUnlocked(): Boolean = unlockedMasterKey != null

    fun getUnlockedMasterKey(): ByteArray? = unlockedMasterKey

    suspend fun setupNewPin(pin: String): Boolean = withContext(Dispatchers.Default) {
        runCatching {
            val salt = VaultCrypto.generateSaltBase64()
            val hash = VaultCrypto.hashPinBase64(pin, salt)
            val currentSettings = prefs.settings.first()
            val masterKey = if (currentSettings.vaultWrappedMasterKey.isNotBlank()) {
                VaultCrypto.unwrapMasterKeyWithKeystore(currentSettings.vaultWrappedMasterKey)
            } else {
                VaultCrypto.generateRandomAes256Key()
            }
            val wrapped = VaultCrypto.wrapMasterKeyWithKeystore(masterKey)
            prefs.setVaultCredentials(salt, hash, wrapped)
            unlockedMasterKey = masterKey
            true
        }.getOrDefault(false)
    }

    suspend fun verifyAndUnlock(pin: String): Boolean = withContext(Dispatchers.Default) {
        val settings = prefs.settings.first()
        if (!settings.isVaultPinConfigured) return@withContext false
        val valid = VaultCrypto.verifyPin(pin, settings.vaultPinSalt, settings.vaultPinHash)
        if (!valid) return@withContext false
        val key = runCatching {
            VaultCrypto.unwrapMasterKeyWithKeystore(settings.vaultWrappedMasterKey)
        }.getOrNull() ?: return@withContext false
        unlockedMasterKey = key
        true
    }

    suspend fun changePin(currentPin: String, newPin: String): Boolean = withContext(Dispatchers.Default) {
        val settings = prefs.settings.first()
        if (!VaultCrypto.verifyPin(currentPin, settings.vaultPinSalt, settings.vaultPinHash)) {
            return@withContext false
        }
        val newSalt = VaultCrypto.generateSaltBase64()
        val newHash = VaultCrypto.hashPinBase64(newPin, newSalt)
        prefs.updateVaultPinHash(newSalt, newHash)
        true
    }

    fun lock() {
        unlockedMasterKey?.fill(0)
        unlockedMasterKey = null
        decryptedThumbCache.evictAll()
        VaultStreamServer.clearRegistrations()
    }

    /**
     * Encrypts one or more videos into private app storage (AES-256-CTR) along with their encrypted
     * thumbnail JPEGs. Returns the list of original URIs that succeeded so the caller can invoke
     * Android's MediaStore.createDeleteRequest to remove the plaintext originals from public storage.
     */
    suspend fun encryptVideosToVault(
        videos: List<VideoItem>,
        onProgress: (index: Int, total: Int, name: String) -> Unit
    ): List<Uri> = withContext(Dispatchers.IO) {
        val settings = prefs.settings.first()
        val masterKey = unlockedMasterKey ?: runCatching {
            if (settings.vaultWrappedMasterKey.isNotBlank()) {
                VaultCrypto.unwrapMasterKeyWithKeystore(settings.vaultWrappedMasterKey)
            } else null
        }.getOrNull() ?: return@withContext emptyList()

        val succeededOriginalUris = mutableListOf<Uri>()
        videos.forEachIndexed { idx, video ->
            onProgress(idx + 1, videos.size, video.displayName)
            val id = UUID.randomUUID().toString()
            val encVideoFile = File(vaultDir, "$id.vlt")
            val encThumbFile = File(vaultDir, "$id.tmb")

            val encryptedOk = runCatching {
                val input = context.contentResolver.openInputStream(video.uri) ?: return@runCatching false
                input.use { stream ->
                    VaultCrypto.encryptStreamToFile(stream, encVideoFile, masterKey)
                }

                // Generate and encrypt thumbnail so Vault gallery stays fast & completely private
                val thumbPath = runCatching {
                    val bmp = extractThumbnailForVault(video.uri)
                    if (bmp != null) {
                        val baos = ByteArrayOutputStream()
                        bmp.compress(Bitmap.CompressFormat.JPEG, 78, baos)
                        bmp.recycle()
                        val encThumbBytes = VaultCrypto.encryptBytes(baos.toByteArray(), masterKey)
                        encThumbFile.writeBytes(encThumbBytes)
                        encThumbFile.absolutePath
                    } else null
                }.getOrNull()

                vaultDao.insert(
                    VaultVideoEntity(
                        id = id,
                        displayName = video.displayName,
                        durationMs = video.durationMs,
                        sizeBytes = video.sizeBytes,
                        width = video.width,
                        height = video.height,
                        mimeType = video.mimeType.ifBlank { "video/mp4" },
                        encryptedFilePath = encVideoFile.absolutePath,
                        encryptedThumbPath = thumbPath,
                        originalFolderName = video.folderName,
                        addedAt = System.currentTimeMillis()
                    )
                )
                true
            }.getOrDefault(false)

            if (encryptedOk) {
                succeededOriginalUris.add(video.uri)
            } else {
                runCatching { encVideoFile.delete() }
                runCatching { encThumbFile.delete() }
            }
        }
        succeededOriginalUris
    }

    /**
     * Decrypts selected Vault videos back to public MediaStore (Movies/Velo Restored/) and deletes
     * the encrypted .vlt copies once restored cleanly.
     */
    suspend fun restoreVideosToGallery(
        items: List<VaultVideoEntity>,
        onProgress: (index: Int, total: Int, name: String) -> Unit
    ): Int = withContext(Dispatchers.IO) {
        val masterKey = unlockedMasterKey ?: return@withContext 0
        var restored = 0
        val restoredIds = mutableListOf<String>()

        items.forEachIndexed { idx, item ->
            onProgress(idx + 1, items.size, item.displayName)
            val srcFile = File(item.encryptedFilePath)
            if (!srcFile.exists()) return@forEachIndexed

            val ok = runCatching {
                val values = ContentValues().apply {
                    put(MediaStore.Video.Media.DISPLAY_NAME, item.displayName)
                    put(MediaStore.Video.Media.MIME_TYPE, item.mimeType.ifBlank { "video/mp4" })
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/Velo Restored")
                        put(MediaStore.Video.Media.IS_PENDING, 1)
                    }
                }
                val collection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                } else {
                    MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                }
                val destUri = context.contentResolver.insert(collection, values) ?: return@runCatching false

                val outStream = context.contentResolver.openOutputStream(destUri) ?: return@runCatching false
                outStream.use { out ->
                    VaultCrypto.decryptFileToStream(srcFile, out, masterKey)
                }

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val doneValues = ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }
                    context.contentResolver.update(destUri, doneValues, null, null)
                }
                true
            }.getOrDefault(false)

            if (ok) {
                restored++
                restoredIds.add(item.id)
                runCatching { srcFile.delete() }
                item.encryptedThumbPath?.let { runCatching { File(it).delete() } }
                decryptedThumbCache.remove(item.id)
            }
        }

        if (restoredIds.isNotEmpty()) {
            vaultDao.deleteByIds(restoredIds)
        }
        restored
    }

    suspend fun deleteVaultVideosPermanently(items: List<VaultVideoEntity>) = withContext(Dispatchers.IO) {
        items.forEach { item ->
            runCatching { File(item.encryptedFilePath).delete() }
            item.encryptedThumbPath?.let { runCatching { File(it).delete() } }
            decryptedThumbCache.remove(item.id)
        }
        vaultDao.deleteByIds(items.map { it.id })
    }

    fun getPlayableStreamUrl(item: VaultVideoEntity): String? {
        val masterKey = unlockedMasterKey ?: return null
        val file = File(item.encryptedFilePath)
        if (!file.exists()) return null
        return VaultStreamServer.registerAndGetStreamUrl(item.id, file, item.mimeType, masterKey)
    }

    suspend fun loadDecryptedThumbnail(item: VaultVideoEntity): Bitmap? = withContext(Dispatchers.IO) {
        decryptedThumbCache.get(item.id)?.takeIf { !it.isRecycled }?.let { return@withContext it }
        val masterKey = unlockedMasterKey ?: return@withContext null
        val thumbPath = item.encryptedThumbPath ?: return@withContext null
        val bytes = runCatching { VaultCrypto.decryptBytes(File(thumbPath), masterKey) }.getOrNull() ?: return@withContext null
        val opts = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.RGB_565 }
        val bmp = runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) }.getOrNull()
        if (bmp != null) decryptedThumbCache.put(item.id, bmp)
        bmp
    }

    private fun extractThumbnailForVault(uri: Uri): Bitmap? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val osThumb = runCatching {
                context.contentResolver.loadThumbnail(uri, Size(320, 192), null)
            }.getOrNull()
            if (osThumb != null) return osThumb
        }
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, uri)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                retriever.getScaledFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 320, 192)
            } else {
                retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            }
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { retriever.release() }
        }
    }
}
