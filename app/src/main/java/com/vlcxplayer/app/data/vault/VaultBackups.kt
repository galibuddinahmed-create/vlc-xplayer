package com.vlcxplayer.app.data.vault

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract as Docs
import com.vlcxplayer.app.data.local.VaultDao
import com.vlcxplayer.app.data.local.VaultVideoEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import java.security.DigestInputStream
import java.security.MessageDigest

/** Append-only document tree. Deletion in Velo never propagates to this folder. */
internal class VaultBackups(context: Context, private val dao: VaultDao) {
    private val resolver = context.contentResolver
    private val config = context.getSharedPreferences("vault_backup_v1", Context.MODE_PRIVATE)
    private val dir = File(context.filesDir, "vault")
    private val mutex = Mutex()
    val progress = MutableStateFlow<String?>(null)
    val message = MutableStateFlow<String?>(null)
    val enabled = MutableStateFlow(config.contains("tree"))
    val checkedIds = MutableStateFlow(config.all.keys.filter { it.startsWith("copy:") }.map { it.drop(5) }.toSet())

    suspend fun disconnect() = withContext(Dispatchers.IO) {
        mutex.withLock {
            val tree = config.getString("tree", null)
            if (config.edit().clear().commit()) {
                checkedIds.value = emptySet()
                enabled.value = false
                if (tree != null) runCatching {
                    resolver.releasePersistableUriPermission(Uri.parse(tree),
                        Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                }
                message.value = "Automatic backup off. Existing copies still need your saved code."
            }
        }
    }

    private fun rememberCopy(id: String, uri: Uri) {
        check(config.edit().putString("copy:$id", uri.toString()).commit())
        checkedIds.value = checkedIds.value + id
    }

    private fun verify(uri: Uri, secret: ByteArray, item: VaultVideoEntity, expected: ByteArray?) {
        val hash = MessageDigest.getInstance("SHA-256")
        val saved = checkNotNull(resolver.openInputStream(uri)).use { stream ->
            VaultArchive.read(stream, secret) { _, _, media ->
                val bytes = ByteArray(65536)
                while (true) {
                    val n = media.read(bytes)
                    if (n < 0) break
                    hash.update(bytes, 0, n)
                }
            }
        }
        if (expected != null) check(MessageDigest.isEqual(expected, hash.digest()))
        check(saved.id == item.id && saved.sizeBytes == item.sizeBytes)
    }

    private fun save(tree: Uri, item: VaultVideoEntity, local: ByteArray, secret: ByteArray, expected: ByteArray? = null) {
        val previous = config.getString("copy:" + item.id, null)
        if (previous != null && runCatching { verify(Uri.parse(previous), secret, item, expected) }.isSuccess) return
        checkedIds.value = checkedIds.value - item.id
        config.edit().remove("copy:" + item.id).apply()
        val parent = Docs.buildDocumentUriUsingTree(tree, Docs.getTreeDocumentId(tree))
        val target = checkNotNull(Docs.createDocument(resolver, parent, "application/octet-stream",
            "Velo-" + UUID.randomUUID() + ".velo"))
        checkNotNull(resolver.openOutputStream(target, "w")).use { VaultArchive.write(item, local, secret, it) }
        // Reopen through the provider. A successful close alone is insufficient.
        verify(target, secret, item, expected)
        rememberCopy(item.id, target)
    }

    suspend fun onImport(id: String, local: ByteArray, expected: ByteArray): Boolean = mutex.withLock {
        val path = config.getString("tree", null) ?: return@withLock false
        runCatching {
            val secret = VaultCrypto.unwrapMasterKeyWithKeystore(checkNotNull(config.getString("key", null)))
            try {
                save(Uri.parse(path), checkNotNull(dao.getById(id)), local, secret, expected)
            } finally { secret.fill(0) }
        }.onFailure { message.value = "Backup failed. Originals kept. Reconnect the folder or retry." }.isSuccess
    }

    suspend fun run(local: ByteArray, folder: Uri?, code: String?, recover: Boolean) = withContext(Dispatchers.IO) {
        mutex.withLock {
            progress.value = "Opening backup folder"
            try {
                val tree = folder ?: Uri.parse(checkNotNull(config.getString("tree", null)))
                val secret = if (code != null) VaultArchive.parseCode(code)
                    else VaultCrypto.unwrapMasterKeyWithKeystore(checkNotNull(config.getString("key", null)))
                try {
                    if (recover) {
                        restore(tree, local, secret)
                    } else {
                        if (folder != null) {
                            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                            resolver.takePersistableUriPermission(folder, flags)
                            val wrapped = VaultCrypto.wrapMasterKeyWithKeystore(secret)
                            check(config.edit().clear().putString("tree", tree.toString()).putString("key", wrapped).commit())
                            enabled.value = true
                            checkedIds.value = emptySet()
                        }
                        val items = dao.observeAll().first()
                        var ok = 0
                        items.forEachIndexed { i, item ->
                            progress.value = "Backing up and verifying ${i + 1} of ${items.size}"
                            if (runCatching { save(tree, item, local, secret) }.isSuccess) ok++
                        }
                        message.value = when {
                            items.isEmpty() -> "Automatic backup enabled. Import your first file to verify storage."
                            ok == items.size -> "Verified all $ok backups. Keep an off-device copy and your code."
                            else -> "Verified $ok of ${items.size}. Check space and folder access, then retry."
                        }
                    }
                } finally { secret.fill(0) }
            } catch (e: Exception) {
                message.value = "Could not open this backup. Check the code, storage and folder access."
            } finally {
                progress.value = null
            }
        }
    }

    private suspend fun restore(tree: Uri, local: ByteArray, secret: ByteArray) {
        val children = Docs.buildChildDocumentsUriUsingTree(tree, Docs.getTreeDocumentId(tree))
        val projection = arrayOf(Docs.Document.COLUMN_DOCUMENT_ID, Docs.Document.COLUMN_DISPLAY_NAME)
        val uris = mutableListOf<Uri>()
        checkNotNull(resolver.query(children, projection, null, null, null)).use { rows ->
            while (rows.moveToNext()) {
                val name = rows.getString(1) ?: continue
                if (name.endsWith(".velo", true) || name.contains(".velo.", true)) {
                    uris.add(Docs.buildDocumentUriUsingTree(tree, rows.getString(0)))
                }
            }
        }
        var restored = 0
        var existing = 0
        var failed = 0
        dir.mkdirs()
        for ((index, uri) in uris.withIndex()) {
            progress.value = "Checking backup ${index + 1} of ${uris.size}"
            val unique = UUID.randomUUID().toString()
            val video = File(dir, "$unique.vlt")
            val thumb = File(dir, "$unique.tmb")
            var published = false
            try {
                val digest = MessageDigest.getInstance("SHA-256")
                val item = checkNotNull(resolver.openInputStream(uri)).use { input ->
                    VaultArchive.read(input, secret) { meta, preview, media ->
                        VaultCrypto.encryptStreamToFile(DigestInputStream(media, digest), video, local, meta.sizeBytes)
                        if (preview.isNotEmpty()) thumb.writeBytes(VaultCrypto.encryptBytes(preview, local))
                    }
                }
                val entity = item.copy(encryptedFilePath = video.absolutePath,
                    encryptedThumbPath = thumb.takeIf { it.exists() }?.absolutePath)
                val expected = digest.digest()
                check(MessageDigest.isEqual(expected, VaultArchive.mediaDigest(entity, local)))
                val previous = dao.getById(item.id)
                val oldHash = previous?.let { runCatching { VaultArchive.mediaDigest(it, local) }.getOrNull() }
                if (oldHash != null && MessageDigest.isEqual(oldHash, expected)) {
                    existing++
                    continue
                }
                // Keep conflicting local data. A stable alternate ID avoids duplicates on repeated recovery.
                val restoredEntity = if (previous != null && File(previous.encryptedFilePath).exists()) {
                    val alternate = UUID.nameUUIDFromBytes(item.id.toByteArray() + expected).toString()
                    val other = dao.getById(alternate)
                    if (other != null) {
                        check(MessageDigest.isEqual(expected, VaultArchive.mediaDigest(other, local)))
                        existing++
                        continue
                    }
                    entity.copy(id = alternate, displayName = "Recovered " + entity.displayName)
                } else entity
                // Never remove a file once a database commit may have started.
                published = true
                dao.insert(restoredEntity)
                restored++
            } catch (e: Exception) {
                failed++
            } finally {
                if (!published) {
                    video.delete()
                    thumb.delete()
                }
            }
        }
        message.value = when {
            uris.isEmpty() -> "No .velo backups found. Select the folder containing the files."
            failed == uris.size -> "No files restored. Check the recovery code, free space and backup integrity."
            else -> "$restored recovered, $existing already present, $failed unreadable. Backups unchanged."
        }
    }
}
