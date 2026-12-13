package com.vlcxplayer.app.data.vault

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import java.security.DigestInputStream
import java.security.DigestOutputStream
import java.security.MessageDigest
import kotlin.coroutines.coroutineContext

data class SharedEncryptOutcome(
    val encryptedCount: Int,
    val deletableMediaStoreUris: List<Uri>,
    val unprotected: Int
)

data class VaultEraseOutcome(val erasedIds: List<String>, val failedCount: Int)

enum class VaultGalleryRestoreFailure(val message: String) {
    LOCKED("Vault locked"),
    SOURCE_MISSING_OR_INVALID("Encrypted source missing or unreadable"),
    PERMISSION_REQUIRED("Gallery write permission required"),
    WRITE_OR_VERIFY_FAILED("Gallery could not write or verify the file")
}

data class VaultGalleryRestoreOutcome(
    val restoredIds: List<String>,
    val failures: Map<String, VaultGalleryRestoreFailure>
)

class VaultRepository internal constructor(
    private val context: Context,
    private val vaultDao: VaultDao,
    private val prefs: UserPreferences,
    private val profile: VaultProfile? = null,
    private val available: () -> Boolean = { true },
    private val onKeyUnavailable: () -> Unit = {}
) {
    private val vaultFileOperations = Mutex()
    internal val backups = VaultBackups(context, vaultDao, profile, readConfig = available()) {
        prefs.settings.first().localSubtitleFolderUri.takeIf(String::isNotBlank)?.let(Uri::parse)
    }

    private var backupJob: Job? = null

    suspend fun manageBackups(folder: Uri?, code: String?, recover: Boolean, trashedIds: Set<String> = emptySet()) {
        withUnlockedBackupJob { key ->
            vaultFileOperations.withLock { backups.run(key, folder, code, recover, trashedIds) }
        }
    }

    suspend fun disconnectBackups() = withUnlockedBackupJob { backups.disconnect() }

    private suspend fun withUnlockedBackupJob(operation: suspend (ByteArray) -> Unit) {
        val job = checkNotNull(currentCoroutineContext()[Job])
        val local = synchronized(this) {
            if (backupJob != null) return
            val key = unlockedMasterKey ?: return
            backupJob = job
            key.copyOf()
        }
        try {
            operation(local)
        } finally {
            local.fill(0)
            synchronized(this) { if (backupJob === job) backupJob = null }
        }
    }

    internal suspend fun auditUnreferencedVaultMedia(): VaultOrphanInventory? = withContext(Dispatchers.IO) {
        val session = unlockedMasterKey ?: return@withContext null
        vaultFileOperations.withLock {
            if (unlockedMasterKey !== session) return@withLock null
            val job = coroutineContext
            try {
                val referenced = vaultDao.observeAll().first().mapTo(hashSetOf()) { File(it.encryptedFilePath).canonicalPath }
                auditUnreferencedVaultMedia(vaultDir, referenced) {
                    job.ensureActive()
                    if (unlockedMasterKey !== session) throw CancellationException("Vault locked")
                }.takeIf { unlockedMasterKey === session }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { null }
        }
    }

    private val vaultDir: File
        get() = (profile?.media ?: File(context.filesDir, "vault")).apply { if (!exists()) mkdirs() }

    @Volatile
    private var unlockedMasterKey: ByteArray? = null

    private val decryptedThumbCache = LruCache<String, Bitmap>(80)

    private val unlocked = MutableStateFlow(false)
    val unlockState = unlocked.asStateFlow()
    @Volatile private var lockGeneration = 0L

    fun isUnlocked(): Boolean = available() && unlockedMasterKey != null
    internal val pinState = prefs.settings.map { it.isVaultPinConfigured }
    internal suspend fun hasConfiguredPin(): Boolean = available() && pinState.first()

    private fun wrapVaultKey(key: ByteArray): String =
        profile?.let { VaultCrypto.wrapMasterKeyWithKeystore(key, it.keyAlias) } ?: VaultCrypto.wrapMasterKeyWithKeystore(key)

    private fun unwrapVaultKey(wrapped: String): ByteArray =
        profile?.let { VaultCrypto.unwrapMasterKeyWithKeystore(wrapped, it.keyAlias) } ?: VaultCrypto.unwrapMasterKeyWithKeystore(wrapped)

    @Synchronized
    private fun finishUnlock(generation: Long, key: ByteArray): Boolean {
        if (!available() || generation != lockGeneration) {
            key.fill(0)
            return false
        }
        unlockedMasterKey = key
        unlocked.value = true
        return true
    }

    suspend fun setupNewPin(pin: String): Boolean = withContext(Dispatchers.Default) {
        if (!available() || !validPin(pin)) return@withContext false
        runCatching {
            val generation = lockGeneration
            val salt = VaultCrypto.generateSaltBase64()
            val hash = VaultCrypto.hashPinBase64(pin, salt)
            val currentSettings = prefs.settings.first()
            // A stale setup dialog must never replace existing credentials.
            check(currentSettings.vaultWrappedMasterKey.isBlank() &&
                currentSettings.vaultPinSalt.isBlank() && currentSettings.vaultPinHash.isBlank())
            val masterKey = VaultCrypto.generateRandomAes256Key()
            val wrapped = wrapVaultKey(masterKey)
            prefs.setVaultCredentials(salt, hash, wrapped)
            finishUnlock(generation, masterKey)
        }.getOrDefault(false)
    }

    private val attempts = context.getSharedPreferences(profile?.attemptsName ?: "vault_attempts", Context.MODE_PRIVATE)
    private val pinMutex = kotlinx.coroutines.sync.Mutex()

    suspend fun verifyAndUnlock(pin: String): Boolean = pinMutex.withLock {
        if (!available()) return@withLock false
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
            unwrapVaultKey(settings.vaultWrappedMasterKey)
        }.getOrNull() ?: run {
            onKeyUnavailable()
            return@withContext false
        }
        finishUnlock(generation, key)
    }

    suspend fun changePin(currentPin: String, newPin: String, confirmedPin: String): Boolean =
        withContext(Dispatchers.Default) {
            pinMutex.withLock {
                val session = unlockedMasterKey ?: return@withLock false
                if (!validPin(newPin) || newPin != confirmedPin || !validPin(currentPin)) return@withLock false
                val settings = prefs.settings.first()
                if (!VaultCrypto.verifyPin(currentPin, settings.vaultPinSalt, settings.vaultPinHash)) {
                    return@withLock false
                }
                val newSalt = VaultCrypto.generateSaltBase64()
                val newHash = VaultCrypto.hashPinBase64(newPin, newSalt)
                if (unlockedMasterKey !== session) return@withLock false
                prefs.updateVaultPinHash(newSalt, newHash)
                true
            }
        }

    private fun validPin(pin: String): Boolean = pin.length == 4 && pin.all { it in '0'..'9' }

    @Synchronized
    fun lock() {
        lockGeneration++
        backupJob?.cancel()
        val old = unlockedMasterKey
        unlockedMasterKey = null
        unlocked.value = false
        old?.fill(0)
        decryptedThumbCache.evictAll()
        VaultStreamServer.clearRegistrations()
    }

    private data class ImportSession(val reference: ByteArray, val key: ByteArray)

    @Synchronized
    private fun captureImportSession(): ImportSession? =
        unlockedMasterKey?.let { ImportSession(it, it.copyOf()) }

    /**
     * Encrypts library videos into private app storage. Gallery originals stay untouched.
     */
    suspend fun encryptVideosToVault(
        videos: List<VideoItem>,
        onProgress: (index: Int, total: Int, name: String) -> Unit
    ): SharedEncryptOutcome = withContext(Dispatchers.IO) {
        vaultFileOperations.withLock {
            val session = captureImportSession() ?: return@withLock SharedEncryptOutcome(0, emptyList(), 0)
            val job = coroutineContext
            fun checkActive() {
                job.ensureActive()
                if (unlockedMasterKey !== session.reference) throw CancellationException("Vault locked")
            }
            try {
                var count = 0
                var unprotected = 0
                videos.forEachIndexed { idx, video ->
                    checkActive()
                    val mime = VaultMediaType.forArchive(video.displayName, video.mimeType)
                        ?.takeIf { it.startsWith("video/") } ?: return@forEachIndexed
                    onProgress(idx + 1, videos.size, video.displayName)
                    val result = importOne(video.uri, video.sizeBytes, session.key, ::checkActive) { id, file, thumb, size ->
                        val thumbPath = storeThumb(extractVideoThumbnail(video.uri), thumb, session.key, 78, ::checkActive)
                        VaultVideoEntity(
                            id, video.displayName, video.durationMs, size, video.width, video.height,
                            mime, file.absolutePath, thumbPath, video.folderName
                        )
                    }
                    if (result != null) {
                        count++
                        checkActive()
                        if (backups.enabled.value) onProgress(idx + 1, videos.size, "Verifying backup")
                        if (!backups.onImport(result.first, session.key, result.second) { checkActive() }) unprotected++
                    }
                }
                SharedEncryptOutcome(count, emptyList(), unprotected)
            } finally {
                session.key.fill(0)
            }
        }
    }

    /** Encrypts shared or selected photos and videos, stopping cooperatively on Vault lock. */
    suspend fun encryptSharedUrisToVault(
        uris: List<Uri>,
        hintMimeType: String? = null,
        onByteProgress: (index: Int, total: Int, copied: Long, expected: Long) -> Unit = { _, _, _, _ -> },
        onProgress: (index: Int, total: Int, name: String) -> Unit
    ): SharedEncryptOutcome = withContext(Dispatchers.IO) {
        vaultFileOperations.withLock {
            val session = captureImportSession() ?: return@withLock SharedEncryptOutcome(0, emptyList(), 0)
            val job = coroutineContext
            fun checkActive() {
                job.ensureActive()
                if (unlockedMasterKey !== session.reference) throw CancellationException("Vault locked")
            }
            try {
                var count = 0
                var unprotected = 0
                uris.forEachIndexed { idx, uri ->
                    checkActive()
                    val meta = runCatching { queryUriMeta(uri, hintMimeType) }.getOrNull() ?: return@forEachIndexed
                    checkActive()
                    onProgress(idx + 1, uris.size, meta.displayName)
                    var lastProgressMs = 0L
                    val result = importOne(uri, meta.sizeBytes, session.key, ::checkActive, onBytes = { copied ->
                        val now = android.os.SystemClock.elapsedRealtime()
                        if (now - lastProgressMs >= 250 || copied == meta.sizeBytes) {
                            lastProgressMs = now
                            onByteProgress(idx + 1, uris.size, copied, meta.sizeBytes)
                        }
                    }) { id, file, thumb, size ->
                        val isImage = meta.mimeType.startsWith("image/")
                        val dimensions = if (isImage) {
                            val (bitmap, sizePx) = extractImageThumbnailAndSize(uri)
                            VideoMetaAndThumb(0L, sizePx.first, sizePx.second, bitmap)
                        } else extractVideoMetaAndThumb(uri)
                        val thumbPath = storeThumb(dimensions.thumb, thumb, session.key, if (isImage) 80 else 78, ::checkActive)
                        VaultVideoEntity(
                            id, meta.displayName, dimensions.durationMs, size, dimensions.width, dimensions.height,
                            meta.mimeType, file.absolutePath, thumbPath, if (isImage) "Shared Photo" else "Shared Video"
                        )
                    }
                    if (result != null) {
                        count++
                        checkActive()
                        if (backups.enabled.value) onProgress(idx + 1, uris.size, "Verifying backup")
                        if (!backups.onImport(result.first, session.key, result.second) { checkActive() }) unprotected++
                    }
                }
                SharedEncryptOutcome(count, emptyList(), unprotected)
            } finally {
                session.key.fill(0)
            }
        }
    }

    private suspend fun importOne(
        uri: Uri,
        size: Long,
        key: ByteArray,
        checkActive: () -> Unit,
        onBytes: (Long) -> Unit = {},
        makeRecord: (String, File, File, Long) -> VaultVideoEntity
    ): Pair<String, ByteArray>? {
        val id = UUID.randomUUID().toString()
        val media = File(vaultDir, "$id.vlt")
        val thumb = File(vaultDir, "$id.tmb")
        val digest = MessageDigest.getInstance("SHA-256")
        var publishing = false
        try {
            val input = context.contentResolver.openInputStream(uri) ?: return null
            val written = input.use { stream ->
                checkActive()
                VaultCrypto.encryptStreamToFile(DigestInputStream(stream, digest), media, key, size) { copied ->
                    checkActive()
                    onBytes(copied)
                }
            }
            checkActive()
            val item = makeRecord(id, media, thumb, written)
            checkActive()
            // After Room accepts the transaction, cancellation is not evidence it rolled back.
            publishing = true
            vaultDao.insert(item)
            return id to digest.digest()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return null
        } finally {
            if (!publishing) {
                media.delete()
                thumb.delete()
            }
        }
    }

    private fun storeThumb(
        bitmap: Bitmap?,
        target: File,
        key: ByteArray,
        quality: Int,
        checkActive: () -> Unit
    ): String? {
        if (bitmap == null) return null
        return try {
            checkActive()
            val encoded = ByteArrayOutputStream()
            if (!bitmap.compress(Bitmap.CompressFormat.JPEG, quality, encoded)) return null
            checkActive()
            target.writeBytes(VaultCrypto.encryptBytes(encoded.toByteArray(), key))
            target.absolutePath
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            target.delete()
            null
        } finally {
            bitmap.recycle()
        }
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
    ): VaultGalleryRestoreOutcome = withContext(Dispatchers.IO) {
        val uniqueItems = items.distinctBy { it.id }
        val session = unlockedMasterKey ?: return@withContext VaultGalleryRestoreOutcome(
            emptyList(), uniqueItems.associate { it.id to VaultGalleryRestoreFailure.LOCKED }
        )
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P &&
            context.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            return@withContext VaultGalleryRestoreOutcome(
                emptyList(), uniqueItems.associate { it.id to VaultGalleryRestoreFailure.PERMISSION_REQUIRED }
            )
        }
        val restoredIds = mutableListOf<String>()
        val failures = linkedMapOf<String, VaultGalleryRestoreFailure>()

        uniqueItems.forEachIndexed { idx, item ->
            coroutineContext.ensureActive()
            onProgress(idx + 1, uniqueItems.size, item.displayName)
            val srcFile = File(item.encryptedFilePath)
            if (session !== unlockedMasterKey) {
                failures[item.id] = VaultGalleryRestoreFailure.LOCKED
                return@forEachIndexed
            }
            if (item.sizeBytes <= 0 || srcFile.length() - VaultCrypto.HEADER_SIZE != item.sizeBytes) {
                failures[item.id] = VaultGalleryRestoreFailure.SOURCE_MISSING_OR_INVALID
                return@forEachIndexed
            }
            val mime = VaultMediaType.resolve(item.displayName, item.mimeType)
                ?: sniffLegacyMime(srcFile, session, item.mimeType)
            if (mime == null) {
                failures[item.id] = VaultGalleryRestoreFailure.SOURCE_MISSING_OR_INVALID
                return@forEachIndexed
            }

            try {
                val isImage = mime.startsWith("image/")
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, item.displayName)
                    put(MediaStore.MediaColumns.MIME_TYPE, mime)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        val folder = if (isImage) Environment.DIRECTORY_PICTURES else Environment.DIRECTORY_MOVIES
                        put(MediaStore.MediaColumns.RELATIVE_PATH, "$folder/Velo Restored")
                        put(MediaStore.MediaColumns.IS_PENDING, 1)
                    }
                }
                val collection = if (isImage) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                    } else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                } else {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                    } else MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                }
                val resolver = context.contentResolver
                val destUri = checkNotNull(resolver.insert(collection, values))
                val job = coroutineContext
                var published = false
                try {
                    val expected = MessageDigest.getInstance("SHA-256")
                    DigestOutputStream(checkNotNull(resolver.openOutputStream(destUri)), expected).use { out ->
                        val written = VaultCrypto.decryptFileToStream(srcFile, out, session) {
                            job.ensureActive()
                            check(unlockedMasterKey === session) { "Vault locked" }
                        }
                        check(written == item.sizeBytes)
                    }
                    val actual = MessageDigest.getInstance("SHA-256")
                    var count = 0L
                    checkNotNull(resolver.openInputStream(destUri)).use { input ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            job.ensureActive()
                            check(unlockedMasterKey === session) { "Vault locked" }
                            val n = input.read(buffer)
                            if (n < 0) break
                            count += n
                            check(count <= item.sizeBytes)
                            actual.update(buffer, 0, n)
                        }
                    }
                    check(count == item.sizeBytes && MessageDigest.isEqual(expected.digest(), actual.digest()))
                    job.ensureActive()
                    check(unlockedMasterKey === session)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        val done = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
                        check(resolver.update(destUri, done, null, null) == 1)
                    }
                    published = true
                    restoredIds.add(item.id)
                } finally {
                    // Only remove the output just created, and never the encrypted original.
                    if (!published) runCatching { resolver.delete(destUri, null, null) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failures[item.id] = when {
                    unlockedMasterKey !== session -> VaultGalleryRestoreFailure.LOCKED
                    e is SecurityException -> VaultGalleryRestoreFailure.PERMISSION_REQUIRED
                    else -> VaultGalleryRestoreFailure.WRITE_OR_VERIFY_FAILED
                }
            }
        }
        VaultGalleryRestoreOutcome(restoredIds, failures)
    }

    suspend fun deleteVaultItemsPermanently(items: List<VaultVideoEntity>): VaultEraseOutcome =
        withContext(Dispatchers.IO) {
            val uniqueItems = items.distinctBy { it.id }
            val session = unlockedMasterKey ?: return@withContext VaultEraseOutcome(emptyList(), uniqueItems.size)
            vaultFileOperations.withLock {
                val erasedIds = mutableListOf<String>()
                for (item in uniqueItems) {
                    coroutineContext.ensureActive()
                    if (unlockedMasterKey !== session) break
                    try {
                        val current = vaultDao.getById(item.id)
                        if (current == null) {
                            // Do not act on stale paths after the current record has gone.
                            continue
                        }
                        if (current.encryptedFilePath != item.encryptedFilePath ||
                            current.encryptedThumbPath != item.encryptedThumbPath) continue
                        if (unlockedMasterKey !== session) break
                        // Remove the preview first; if it can't be removed, don't touch the media.
                        val thumbRemoved = current.encryptedThumbPath?.let { removePrivateVaultFile(vaultDir, File(it)) } ?: true
                        if (!thumbRemoved || !removePrivateVaultFile(vaultDir, File(current.encryptedFilePath))) continue
                        vaultDao.deleteByIds(listOf(current.id))
                        if (vaultDao.getById(current.id) == null) {
                            decryptedThumbCache.remove(current.id)
                            erasedIds += current.id
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        // Keep the row so the user can retry a failed erase.
                    }
                }
                VaultEraseOutcome(erasedIds, uniqueItems.size - erasedIds.size)
            }
        }

    private fun sniffLegacyMime(file: File, key: ByteArray, mimeType: String): String? =
        runCatching {
            VaultCrypto.withDecryptedStream(file, key) { input ->
                val header = ByteArray(512)
                var count = 0
                while (count < header.size) {
                    val read = input.read(header, count, header.size - count)
                    if (read <= 0) break
                    count += read
                }
                VaultMediaType.sniffLegacy(mimeType, header.copyOf(count))
            }
        }.getOrNull()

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
        val bmp = runCatching {
            val raw = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
            if (item.isImage && raw != null) orientPhoto(raw, photoOrientation(File(item.encryptedFilePath), masterKey))
            else raw
        }.getOrNull()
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
            val raw = VaultCrypto.withDecryptedStream(file, masterKey) { BitmapFactory.decodeStream(it, null, options) }
            raw?.let { orientPhoto(it, photoOrientation(file, masterKey)) }
        }.getOrNull()?.takeIf { unlockedMasterKey === masterKey }
    }

    private fun photoOrientation(file: File, key: ByteArray): Int = runCatching {
        VaultCrypto.withDecryptedStream(file, key) { input ->
            ExifInterface(input).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        }
    }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

    /** The encrypted original and exported bytes are never rewritten. */
    private fun orientPhoto(raw: Bitmap, orientation: Int): Bitmap {
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.setScale(-1f, 1f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.setRotate(180f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.setScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.setRotate(90f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.setRotate(90f)
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.setRotate(-90f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.setRotate(-90f)
            else -> return raw
        }
        val oriented = Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, matrix, true)
        if (oriented !== raw) raw.recycle()
        return oriented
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
        val providerType = runCatching { context.contentResolver.getType(uri) }.getOrNull()
        val detectedMime = VaultMediaType.resolve(name, providerType, hintMime)
            ?: sniffMediaMime(uri)
            ?: throw IllegalArgumentException("Unsupported vault media type")
        val finalName = name?.takeIf { it.isNotBlank() } ?: run {
            val ext = if (detectedMime.startsWith("image/")) "jpg" else "mp4"
            "Vault_${System.currentTimeMillis()}.$ext"
        }
        return UriMeta(finalName, size, detectedMime)
    }

    private fun sniffMediaMime(uri: Uri): String? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        runCatching { context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) } }
        VaultMediaType.concreteType(bounds.outMimeType)?.let { return it }
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, uri)
            val hasVideo = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO) == "yes"
            if (hasVideo) VaultMediaType.concreteType(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_MIMETYPE))
            else null
        } catch (_: Exception) {
            null
        } finally {
            runCatching { retriever.release() }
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
