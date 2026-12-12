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
import android.provider.OpenableColumns
import android.util.LruCache
import android.util.Size
import com.vlcxplayer.app.data.local.UserPreferences
import com.vlcxplayer.app.data.local.VaultDao
import com.vlcxplayer.app.data.local.VaultVideoEntity
import com.vlcxplayer.app.data.media.VideoItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import java.security.DigestInputStream
import java.security.MessageDigest

data class SharedEncryptOutcome(
    val encryptedCount: Int,
    val deletableMediaStoreUris: List<Uri>,
    val unprotected: Int
)

class VaultRepository(
    private val context: Context,
    private val vaultDao: VaultDao,
    private val prefs: UserPreferences
) {
    internal val backups = VaultBackups(context, vaultDao)

    suspend fun manageBackups(folder: Uri?, code: String?, recover: Boolean) {
        val local = synchronized(this) { unlockedMasterKey?.copyOf() } ?: return
        try {
            backups.run(local, folder, code, recover)
        } finally {
            local.fill(0)
        }
    }

    private val vaultDir: File
        get() = File(context.filesDir, "vault").apply { if (!exists()) mkdirs() }

    @Volatile
    private var unlockedMasterKey: ByteArray? = null

    private val decryptedThumbCache = LruCache<String, Bitmap>(80)

    private val unlocked = MutableStateFlow(false)
    val unlockState = unlocked.asStateFlow()
    @Volatile private var lockGeneration = 0L

    fun isUnlocked(): Boolean = unlockedMasterKey != null

    @Synchronized
    private fun finishUnlock(generation: Long, key: ByteArray): Boolean {
        if (generation != lockGeneration) {
            key.fill(0)
            return false
        }
        unlockedMasterKey = key
        unlocked.value = true
        return true
    }

    suspend fun setupNewPin(pin: String): Boolean = withContext(Dispatchers.Default) {
        runCatching {
            val generation = lockGeneration
            val salt = VaultCrypto.generateSaltBase64()
            val hash = VaultCrypto.hashPinBase64(pin, salt)
            val currentSettings = prefs.settings.first()
            // A stale setup dialog must never replace existing credentials.
            check(currentSettings.vaultWrappedMasterKey.isBlank() &&
                currentSettings.vaultPinSalt.isBlank() && currentSettings.vaultPinHash.isBlank())
            val masterKey = VaultCrypto.generateRandomAes256Key()
            val wrapped = VaultCrypto.wrapMasterKeyWithKeystore(masterKey)
            prefs.setVaultCredentials(salt, hash, wrapped)
            finishUnlock(generation, masterKey)
        }.getOrDefault(false)
    }

    private val attempts = context.getSharedPreferences("vault_attempts", Context.MODE_PRIVATE)
    private val pinMutex = kotlinx.coroutines.sync.Mutex()

    suspend fun verifyAndUnlock(pin: String): Boolean = pinMutex.withLock {
        val now = System.currentTimeMillis()
        if (attempts.getLong("until", 0) - now in 1L..60000L) return@withLock false
        val ok = verifyPinAndOpen(pin)
        if (ok) attempts.edit().clear().apply() else {
            val count = attempts.getInt("count", 0) + 1
            attempts.edit().putInt("count", count)
                .putLong("until", if (count >= 5) now + 60000 else 0).apply()
        }
        ok
    }

    private suspend fun verifyPinAndOpen(pin: String): Boolean = withContext(Dispatchers.Default) {
        val generation = lockGeneration
        val settings = prefs.settings.first()
        if (!settings.isVaultPinConfigured) return@withContext false
        val valid = VaultCrypto.verifyPin(pin, settings.vaultPinSalt, settings.vaultPinHash)
        if (!valid) return@withContext false
        val key = runCatching {
            VaultCrypto.unwrapMasterKeyWithKeystore(settings.vaultWrappedMasterKey)
        }.getOrNull() ?: return@withContext false
        finishUnlock(generation, key)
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

    @Synchronized
    fun lock() {
        lockGeneration++
        val old = unlockedMasterKey
        unlockedMasterKey = null
        unlocked.value = false
        old?.fill(0)
        decryptedThumbCache.evictAll()
        VaultStreamServer.clearRegistrations()
    }

    @Synchronized
    private fun resolveMasterKey(): ByteArray? = unlockedMasterKey?.copyOf()

    /**
     * Encrypts library videos into private app storage (AES-256-CTR).
     */
    suspend fun encryptVideosToVault(
        videos: List<VideoItem>,
        onProgress: (index: Int, total: Int, name: String) -> Unit
    ): SharedEncryptOutcome = withContext(Dispatchers.IO) {
        val masterKey = resolveMasterKey() ?: return@withContext SharedEncryptOutcome(0, emptyList(), 0)
        var count = 0
        val succeededOriginalUris = mutableListOf<Uri>()

        videos.forEachIndexed { idx, video ->
            onProgress(idx + 1, videos.size, video.displayName)
            val id = UUID.randomUUID().toString()
            val encVideoFile = File(vaultDir, "$id.vlt")
            val encThumbFile = File(vaultDir, "$id.tmb")

            val digest = MessageDigest.getInstance("SHA-256")
            val encryptedOk = runCatching {
                val input = context.contentResolver.openInputStream(video.uri) ?: return@runCatching false
                val bytesWritten = input.use { stream ->
                    VaultCrypto.encryptStreamToFile(DigestInputStream(stream, digest), encVideoFile, masterKey, video.sizeBytes)
                }

                val thumbPath = runCatching {
                    val bmp = extractVideoThumbnail(video.uri)
                    if (bmp != null) {
                        val baos = ByteArrayOutputStream()
                        bmp.compress(Bitmap.CompressFormat.JPEG, 78, baos)
                        bmp.recycle()
                        encThumbFile.writeBytes(VaultCrypto.encryptBytes(baos.toByteArray(), masterKey))
                        encThumbFile.absolutePath
                    } else null
                }.getOrNull()

                vaultDao.insert(
                    VaultVideoEntity(
                        id = id,
                        displayName = video.displayName,
                        durationMs = video.durationMs,
                        sizeBytes = bytesWritten,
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
                count++
                if (backups.enabled.value) onProgress(idx + 1, videos.size, "Verifying backup")
                if (backups.onImport(id, masterKey, digest.digest()) && video.sizeBytes > 0) succeededOriginalUris.add(video.uri)
            } else {
                runCatching { encVideoFile.delete() }
                runCatching { encThumbFile.delete() }
            }
        }
        masterKey.fill(0)
        SharedEncryptOutcome(count, succeededOriginalUris, count - succeededOriginalUris.size)
    }

    /**
     * Encrypts externally shared or imported Pictures and Videos directly
     * into the AES-256 Vault. Supports Android Share Sheet (Gallery, Google Photos, Chrome, etc.)
     * and the in-Vault "+ Import" picker.
     */
    suspend fun encryptSharedUrisToVault(
        uris: List<Uri>,
        hintMimeType: String? = null,
        onProgress: (index: Int, total: Int, name: String) -> Unit
    ): SharedEncryptOutcome = withContext(Dispatchers.IO) {
        val masterKey = resolveMasterKey() ?: return@withContext SharedEncryptOutcome(0, emptyList(), 0)
        var count = 0
        var unprotected = 0
        val deletableMediaStore = mutableListOf<Uri>()

        uris.forEachIndexed { idx, uri ->
            val meta = runCatching { queryUriMeta(uri, hintMimeType) }.getOrNull() ?: return@forEachIndexed
            onProgress(idx + 1, uris.size, meta.displayName)
            val id = UUID.randomUUID().toString()
            val encFile = File(vaultDir, "$id.vlt")
            val encThumbFile = File(vaultDir, "$id.tmb")

            val digest = MessageDigest.getInstance("SHA-256")
            val ok = runCatching {
                val input = context.contentResolver.openInputStream(uri) ?: return@runCatching false
                val bytesWritten = input.use { stream ->
                    VaultCrypto.encryptStreamToFile(DigestInputStream(stream, digest), encFile, masterKey, meta.sizeBytes)
                }
                if (bytesWritten <= 0L) return@runCatching false

                val isImage = meta.mimeType.startsWith("image/", ignoreCase = true)
                var durationMs = 0L
                var width = 0
                var height = 0

                val thumbPath = if (isImage) {
                    runCatching {
                        val (bmp, dims) = extractImageThumbnailAndSize(uri)
                        width = dims.first
                        height = dims.second
                        if (bmp != null) {
                            val baos = ByteArrayOutputStream()
                            bmp.compress(Bitmap.CompressFormat.JPEG, 80, baos)
                            bmp.recycle()
                            encThumbFile.writeBytes(VaultCrypto.encryptBytes(baos.toByteArray(), masterKey))
                            encThumbFile.absolutePath
                        } else null
                    }.getOrNull()
                } else {
                    val vMeta = extractVideoMetaAndThumb(uri)
                    durationMs = vMeta.durationMs
                    width = vMeta.width
                    height = vMeta.height
                    runCatching {
                        val bmp = vMeta.thumb
                        if (bmp != null) {
                            val baos = ByteArrayOutputStream()
                            bmp.compress(Bitmap.CompressFormat.JPEG, 78, baos)
                            bmp.recycle()
                            encThumbFile.writeBytes(VaultCrypto.encryptBytes(baos.toByteArray(), masterKey))
                            encThumbFile.absolutePath
                        } else null
                    }.getOrNull()
                }

                vaultDao.insert(
                    VaultVideoEntity(
                        id = id,
                        displayName = meta.displayName,
                        durationMs = durationMs,
                        sizeBytes = bytesWritten,
                        width = width,
                        height = height,
                        mimeType = meta.mimeType,
                        encryptedFilePath = encFile.absolutePath,
                        encryptedThumbPath = thumbPath,
                        originalFolderName = if (isImage) "Shared Photo" else "Shared Video",
                        addedAt = System.currentTimeMillis()
                    )
                )
                true
            }.getOrDefault(false)

            if (ok) {
                count++
                if (backups.enabled.value) onProgress(idx + 1, uris.size, "Verifying backup")
                if (!backups.onImport(id, masterKey, digest.digest()) || meta.sizeBytes <= 0) {
                    unprotected++
                } else if (uri.authority == MediaStore.AUTHORITY) {
                    deletableMediaStore.add(uri)
                }
            } else {
                runCatching { encFile.delete() }
                runCatching { encThumbFile.delete() }
            }
        }
        masterKey.fill(0)
        SharedEncryptOutcome(count, deletableMediaStore, unprotected)
    }

    /**
     * Decrypts & restores selected Vault files back into public phone storage so they become normal
     * files again:
     * - Photos -> Pictures/Velo Restored/
     * - Videos -> Movies/Velo Restored/
     * Returns successful IDs for reversible removal to encrypted trash.
     */
    suspend fun restoreItemsToGallery(
        items: List<VaultVideoEntity>,
        onProgress: (index: Int, total: Int, name: String) -> Unit
    ): List<String> = withContext(Dispatchers.IO) {
        val session = unlockedMasterKey ?: return@withContext emptyList()
        val restoredIds = mutableListOf<String>()

        items.forEachIndexed { idx, item ->
            onProgress(idx + 1, items.size, item.displayName)
            val srcFile = File(item.encryptedFilePath)
            if (session !== unlockedMasterKey) return@forEachIndexed
            if (item.sizeBytes <= 0 || srcFile.length() - VaultCrypto.HEADER_SIZE != item.sizeBytes) {
                return@forEachIndexed
            }

            val ok = runCatching {
                val isImage = item.isImage
                val mime = item.mimeType.ifBlank { if (isImage) "image/jpeg" else "video/mp4" }
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, item.displayName)
                    put(MediaStore.MediaColumns.MIME_TYPE, mime)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        val relDir = if (isImage) {
                            "${Environment.DIRECTORY_PICTURES}/Velo Restored"
                        } else {
                            "${Environment.DIRECTORY_MOVIES}/Velo Restored"
                        }
                        put(MediaStore.MediaColumns.RELATIVE_PATH, relDir)
                        put(MediaStore.MediaColumns.IS_PENDING, 1)
                    }
                }
                val collection = if (isImage) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                    } else {
                        MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                    }
                } else {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                    } else {
                        MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                    }
                }

                val destUri = context.contentResolver.insert(collection, values) ?: return@runCatching false
                var published = false
                try {
                    val outStream = checkNotNull(context.contentResolver.openOutputStream(destUri))
                    outStream.use { out ->
                        val written = VaultCrypto.decryptFileToStream(srcFile, out, session) {
                            check(unlockedMasterKey === session) { "Vault locked" }
                        }
                        check(written == item.sizeBytes)
                    }
                    check(unlockedMasterKey === session)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        val done = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
                        check(context.contentResolver.update(destUri, done, null, null) == 1)
                    }
                    published = true
                    true
                } finally {
                    if (!published) runCatching { context.contentResolver.delete(destUri, null, null) }
                }
            }.getOrDefault(false)

            if (ok) {
                restoredIds.add(item.id)
            }
        }
        restoredIds
    }

    suspend fun deleteVaultItemsPermanently(items: List<VaultVideoEntity>) = withContext(Dispatchers.IO) {
        if (!isUnlocked()) return@withContext
        items.forEach { item ->
            runCatching { File(item.encryptedFilePath).delete() }
            item.encryptedThumbPath?.let { runCatching { File(it).delete() } }
            decryptedThumbCache.remove(item.id)
        }
        vaultDao.deleteByIds(items.map { it.id })
    }

    @Synchronized
    fun getPlayableStreamUrl(item: VaultVideoEntity): String? {
        val masterKey = unlockedMasterKey ?: return null
        val file = File(item.encryptedFilePath)
        if (!file.exists()) return null
        return VaultStreamServer.registerAndGetStreamUrl(item.id, file, item.mimeType, masterKey)
    }

    suspend fun loadDecryptedThumbnail(item: VaultVideoEntity): Bitmap? = withContext(Dispatchers.IO) {
        val masterKey = unlockedMasterKey ?: return@withContext null
        decryptedThumbCache.get(item.id)?.takeIf { !it.isRecycled }?.let { return@withContext it }
        val thumbPath = item.encryptedThumbPath ?: return@withContext null
        val bytes = runCatching { VaultCrypto.decryptBytes(File(thumbPath), masterKey) }.getOrNull() ?: return@withContext null
        val opts = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.RGB_565 }
        val bmp = runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) }.getOrNull()
        synchronized(this@VaultRepository) {
            if (unlockedMasterKey !== masterKey) return@withContext null
            if (bmp != null) decryptedThumbCache.put(item.id, bmp)
            bmp
        }
    }

    /**
     * Decrypts a full-resolution photo straight into memory (never writes plaintext to disk)
     * for the OLED full-screen zoomable photo viewer.
     */
    suspend fun loadDecryptedFullPhoto(item: VaultVideoEntity): Bitmap? = withContext(Dispatchers.IO) {
        val masterKey = unlockedMasterKey ?: return@withContext null
        val file = File(item.encryptedFilePath)
        if (!file.exists()) return@withContext null
        runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            VaultCrypto.withDecryptedStream(file, masterKey) { BitmapFactory.decodeStream(it, null, bounds) }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0 || unlockedMasterKey !== masterKey) return@withContext null
            var sample = 1
            while (bounds.outWidth / sample > 2048 || bounds.outHeight / sample > 2048) sample *= 2
            val options = BitmapFactory.Options().apply { inSampleSize = sample }
            VaultCrypto.withDecryptedStream(file, masterKey) { BitmapFactory.decodeStream(it, null, options) }
        }.getOrNull()?.takeIf { unlockedMasterKey === masterKey }
    }

    private data class UriMeta(val displayName: String, val sizeBytes: Long, val mimeType: String)

    private fun queryUriMeta(uri: Uri, hintMime: String?): UriMeta {
        var name: String? = null
        var size = 0L
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val nIdx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sIdx = c.getColumnIndex(OpenableColumns.SIZE)
                    if (nIdx >= 0) name = c.getString(nIdx)
                    if (sIdx >= 0) size = c.getLong(sIdx)
                }
            }
        }
        val detectedMime = context.contentResolver.getType(uri)
            ?: hintMime?.takeIf { !it.endsWith("/*") }
            ?: guessMimeFromName(name)
            ?: if (hintMime?.startsWith("image/") == true) "image/jpeg" else "video/mp4"

        val finalName = name?.takeIf { it.isNotBlank() } ?: run {
            val ext = if (detectedMime.startsWith("image/")) "jpg" else "mp4"
            "Vault_${System.currentTimeMillis()}.$ext"
        }
        return UriMeta(finalName, size, detectedMime)
    }

    private fun guessMimeFromName(name: String?): String? {
        val ext = name?.substringAfterLast('.', "")?.lowercase() ?: return null
        return when (ext) {
            "jpg", "jpeg" -> "image/jpeg"
            "png" -> "image/png"
            "webp" -> "image/webp"
            "gif" -> "image/gif"
            "heic", "heif" -> "image/heic"
            "mp4", "m4v" -> "video/mp4"
            "mkv" -> "video/x-matroska"
            "webm" -> "video/webm"
            "mov" -> "video/quicktime"
            "avi" -> "video/x-msvideo"
            else -> null
        }
    }

    private fun extractImageThumbnailAndSize(uri: Uri): Pair<Bitmap?, Pair<Int, Int>> {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        val origW = bounds.outWidth.coerceAtLeast(0)
        val origH = bounds.outHeight.coerceAtLeast(0)

        var sample = 1
        while (origW / sample > 480 || origH / sample > 480) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.RGB_565
        }
        val bmp = context.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, opts)
        }
        return bmp to (origW to origH)
    }

    private data class VideoMetaAndThumb(val durationMs: Long, val width: Int, val height: Int, val thumb: Bitmap?)

    private fun extractVideoMetaAndThumb(uri: Uri): VideoMetaAndThumb {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, uri)
            val dur = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            val w = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            val h = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            val thumb = extractVideoThumbnail(uri)
            VideoMetaAndThumb(dur, w, h, thumb)
        } catch (_: Throwable) {
            VideoMetaAndThumb(0L, 0, 0, extractVideoThumbnail(uri))
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun extractVideoThumbnail(uri: Uri): Bitmap? {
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
