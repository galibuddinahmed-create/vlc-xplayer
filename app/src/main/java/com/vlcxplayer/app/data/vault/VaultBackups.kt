package com.vlcxplayer.app.data.vault

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract as Docs
import com.vlcxplayer.app.data.local.VaultDao
import com.vlcxplayer.app.data.local.VaultVideoEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import java.security.DigestInputStream
import java.security.MessageDigest
import kotlin.coroutines.coroutineContext

/** Append-only document tree. Deletion in Velo never propagates to this folder. */
internal class VaultBackups(
    context: Context,
    private val dao: VaultDao,
    private val subtitleTree: suspend () -> Uri?
) {
    private val resolver = context.contentResolver
    private val config = context.getSharedPreferences("vault_backup_v1", Context.MODE_PRIVATE)
    private val dir = File(context.filesDir, "vault")
    private val mutex = Mutex()
    private val grantFlags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
    private val recoveryMarker = Regex("[0-9a-f-]{36}\\.recovery-pending")
    private val recoveryGraceMs = 24 * 60 * 60 * 1000L
    val progress = MutableStateFlow<String?>(null)
    val message = MutableStateFlow<String?>(null)
    private val inTrash = MutableStateFlow<Set<String>>(emptySet())
    val alreadyInTrashIds = inTrash.asStateFlow()
    val enabled = MutableStateFlow(config.contains("tree"))
    val checkedIds = MutableStateFlow(config.all.keys.filter { it.startsWith("copy:") }.map { it.drop(5) }.toSet())

    fun configuredFolderMatches(folder: Uri): Boolean {
        val configured = config.getString("tree", null)?.let(Uri::parse) ?: return false
        return sameTree(configured, folder)
    }

    private fun sameTree(a: Uri, b: Uri): Boolean = a == b || (a.authority == b.authority &&
        runCatching { Docs.getTreeDocumentId(a) == Docs.getTreeDocumentId(b) }.getOrDefault(false))

    private fun permissions(tree: Uri): Int = resolver.persistedUriPermissions
        .filter { sameTree(it.uri, tree) }.fold(0) { flags, permission ->
            flags or (if (permission.isReadPermission) Intent.FLAG_GRANT_READ_URI_PERMISSION else 0) or
                (if (permission.isWritePermission) Intent.FLAG_GRANT_WRITE_URI_PERMISSION else 0)
        }

    private fun release(tree: Uri, flags: Int = grantFlags) {
        if (flags != 0) runCatching { resolver.releasePersistableUriPermission(tree, flags) }
    }

    private suspend fun releaseObsoleteTree(tree: Uri, managedFlags: Int) {
        var flags = permissions(tree) and managedFlags
        // The subtitle picker may use the same SAF tree; its read access is independent of Vault.
        val otherUses = runCatching { subtitleTree()?.let { sameTree(it, tree) } == true }.getOrDefault(true)
        if (otherUses) flags = flags and Intent.FLAG_GRANT_READ_URI_PERMISSION.inv()
        release(tree, flags)
    }

    suspend fun disconnect() = withContext(Dispatchers.IO) {
        mutex.withLock {
            val tree = config.getString("tree", null)
            val managedFlags = config.getInt("managed_flags", grantFlags)
            if (config.edit().clear().commit()) {
                checkedIds.value = emptySet()
                inTrash.value = emptySet()
                enabled.value = false
                if (tree != null) releaseObsoleteTree(Uri.parse(tree), managedFlags)
                message.value = "Automatic backup off. Existing copies still need your saved code."
            } else {
                message.value = "Could not turn off automatic backup. Try again."
            }
        }
    }

    private fun rememberCopy(id: String, uri: Uri) {
        check(config.edit().putString("copy:$id", uri.toString()).commit())
        checkedIds.value = checkedIds.value + id
    }

    private fun verify(uri: Uri, secret: ByteArray, item: VaultVideoEntity, expected: ByteArray?) {
        val (saved, hash) = checkNotNull(resolver.openInputStream(uri)).use {
            VaultArchive.authenticatedMediaDigest(it, secret)
        }
        if (expected != null) check(MessageDigest.isEqual(expected, hash))
        check(saved.id == item.id && saved.sizeBytes == item.sizeBytes)
    }

    private fun save(tree: Uri, original: VaultVideoEntity, local: ByteArray, secret: ByteArray, expected: ByteArray? = null) {
        val item = original.copy(mimeType = requireNotNull(VaultMediaType.resolve(original.displayName, original.mimeType)))
        val previous = config.getString("copy:" + item.id, null)
        if (previous != null && runCatching { verify(Uri.parse(previous), secret, item, expected) }.isSuccess) return
        checkedIds.value = checkedIds.value - item.id
        config.edit().remove("copy:" + item.id).apply()
        val parent = Docs.buildDocumentUriUsingTree(tree, Docs.getTreeDocumentId(tree))
        val target = checkNotNull(Docs.createDocument(resolver, parent, "application/octet-stream",
            "Velo-" + UUID.randomUUID() + ".velo"))
        // Some providers don't support rename. Only remove this newly created attempt if
        // write/read-back fails. Previously verified documents never get touched.
        var verified = false
        try {
            checkNotNull(resolver.openOutputStream(target, "w")).use { VaultArchive.write(item, local, secret, it) }
            verify(target, secret, item, expected)
            verified = true
            rememberCopy(item.id, target)
        } finally {
            if (!verified) runCatching { Docs.deleteDocument(resolver, target) }
        }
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

    private suspend fun configureFolder(folder: Uri, secret: ByteArray) {
        val old = config.getString("tree", null)?.let(Uri::parse)
        val oldManagedFlags = config.getInt("managed_flags", grantFlags)
        // An old/reselected folder with existing archives must not silently mix recovery codes.
        require(listArchives(folder).isEmpty()) { "Choose an empty backup folder" }
        val alreadyGranted = permissions(folder)
        resolver.takePersistableUriPermission(folder, grantFlags)
        var committed = false
        try {
            val wrapped = VaultCrypto.wrapMasterKeyWithKeystore(secret)
            check(config.edit().clear().putString("tree", folder.toString()).putString("key", wrapped)
                .putInt("managed_flags", grantFlags and alreadyGranted.inv()).commit())
            committed = true
            enabled.value = true
            checkedIds.value = emptySet()
        } finally {
            if (!committed) release(folder, grantFlags and alreadyGranted.inv())
        }
        if (old != null && !sameTree(old, folder)) releaseObsoleteTree(old, oldManagedFlags)
    }

    suspend fun run(local: ByteArray, folder: Uri?, code: String?, recover: Boolean, trashedIds: Set<String>) =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                progress.value = "Opening backup folder"
                message.value = null
                inTrash.value = emptySet()
                try {
                    val current = config.getString("tree", null)?.let(Uri::parse)
                    val sameFolder = folder != null && current != null && sameTree(current, folder)
                    val tree = folder ?: checkNotNull(current)
                    val changingFolder = !recover && folder != null && !sameFolder
                    if (changingFolder && listArchives(tree).isNotEmpty()) {
                        message.value = "Choose an empty folder for a new recovery code. Use Recover for an existing backup folder."
                        return@withLock
                    }
                    val secret = if (recover || changingFolder) VaultArchive.parseCode(checkNotNull(code))
                        else VaultCrypto.unwrapMasterKeyWithKeystore(checkNotNull(config.getString("key", null)))
                    try {
                        if (recover) {
                            reconcileRecoveryStaging()
                            restore(tree, local, secret, trashedIds)
                        } else {
                            if (changingFolder) configureFolder(tree, secret)
                            if (sameFolder) {
                                val before = permissions(tree)
                                resolver.takePersistableUriPermission(tree, grantFlags)
                                val managed = config.getInt("managed_flags", grantFlags) or (grantFlags and before.inv())
                                check(config.edit().putString("tree", tree.toString()).putInt("managed_flags", managed).commit())
                            }
                            val items = dao.observeAll().first()
                            var ok = 0
                            items.forEachIndexed { i, item ->
                                coroutineContext.ensureActive()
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
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    message.value = "Could not open this backup. Check the code, storage and folder access."
                } finally {
                    progress.value = null
                }
            }
        }

    private fun listArchives(tree: Uri): List<Uri> {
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
        return uris
    }

    private suspend fun reconcileRecoveryStaging() {
        val now = System.currentTimeMillis()
        val candidates = dir.listFiles().orEmpty().filter {
            it.name.matches(recoveryMarker) && it.isFile && it.lastModified() in 1..(now - recoveryGraceMs)
        }
        if (candidates.isEmpty()) return
        // If the read is cancelled or cannot establish a healthy database, keep every file.
        val referenced = dao.observeAll().first().flatMap {
            listOfNotNull(File(it.encryptedFilePath).canonicalPath, it.encryptedThumbPath?.let { p -> File(p).canonicalPath })
        }.toSet()
        for (marker in candidates) {
            coroutineContext.ensureActive()
            val uuid = marker.name.removeSuffix(".recovery-pending")
            if (runCatching { UUID.fromString(uuid).toString() }.getOrNull() != uuid) continue
            val media = File(dir, "$uuid.vlt")
            val thumb = File(dir, "$uuid.tmb")
            if (listOf(marker, media, thumb).any { it.canonicalFile != File(dir.canonicalFile, it.name) }) continue
            if (media.canonicalPath in referenced || thumb.canonicalPath in referenced) {
                marker.delete()
            } else if (stagingFileRemoved(thumb) && stagingFileRemoved(media)) {
                marker.delete()
            }
        }
    }

    private fun stagingFileRemoved(file: File): Boolean = runCatching { removePrivateVaultFile(dir, file) }.getOrDefault(false)

    private suspend fun restore(tree: Uri, local: ByteArray, secret: ByteArray, trashedIds: Set<String>) {
        val uris = listArchives(tree)
        var restored = 0
        var existing = 0
        var failed = 0
        val trashMatches = mutableSetOf<String>()
        dir.mkdirs()
        for ((index, uri) in uris.withIndex()) {
            coroutineContext.ensureActive()
            progress.value = "Checking backup ${index + 1} of ${uris.size}"
            try {
                // Authenticate the complete archive before reserving space for any encrypted copy.
                val (item, expected) = checkNotNull(resolver.openInputStream(uri)).use {
                    VaultArchive.authenticatedMediaDigest(it, secret)
                }
                coroutineContext.ensureActive()
                val previous = dao.getById(item.id)
                val oldHash = previous?.let { runCatching { VaultArchive.mediaDigest(it, local) }.getOrNull() }
                val duplicate = when {
                    oldHash != null && MessageDigest.isEqual(oldHash, expected) -> item.id
                    else -> null
                }
                if (duplicate != null) {
                    if (duplicate in trashedIds) trashMatches += duplicate else existing++
                    continue
                }
                val conflict = previous != null && File(previous.encryptedFilePath).exists()
                val targetId = if (conflict) {
                    // Never replace conflicting local data; repeated imports use the same alternate ID.
                    UUID.nameUUIDFromBytes(item.id.toByteArray(Charsets.UTF_8) + expected).toString()
                } else item.id
                val alternate = if (conflict) dao.getById(targetId) else null
                if (alternate != null && File(alternate.encryptedFilePath).exists()) {
                    check(MessageDigest.isEqual(expected, VaultArchive.mediaDigest(alternate, local)))
                    if (targetId in trashedIds) trashMatches += targetId else existing++
                    continue
                }
                persistRecovered(uri, item, targetId, local, secret, expected, conflict)
                restored++
                // If a missing trashed file was rebuilt, retain the user's trash choice.
                if (targetId in trashedIds) trashMatches += targetId
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                failed++
            }
        }
        inTrash.value = trashMatches
        message.value = when {
            uris.isEmpty() -> "No .velo backups found. Select the folder containing the files."
            failed == uris.size -> "No files restored. Check the recovery code, free space and backup integrity."
            else -> buildString {
                append("$restored recovered, $existing already present, $failed unreadable. Backups unchanged.")
                if (trashMatches.isNotEmpty()) {
                    append(" ${trashMatches.size} in Vault trash. Open Trash and choose Restore to vault to show them again.")
                }
            }
        }
    }

    private suspend fun persistRecovered(
        uri: Uri,
        original: VaultVideoEntity,
        targetId: String,
        local: ByteArray,
        secret: ByteArray,
        expected: ByteArray,
        conflict: Boolean
    ) {
        val unique = UUID.randomUUID().toString()
        val marker = File(dir, "$unique.recovery-pending")
        val video = File(dir, "$unique.vlt")
        val thumb = File(dir, "$unique.tmb")
        var publishing = false
        check(marker.createNewFile())
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            val context = coroutineContext
            val item = checkNotNull(resolver.openInputStream(uri)).use { input ->
                VaultArchive.read(input, secret) { meta, preview, media ->
                    check(meta == original) { "Backup changed during recovery" }
                    VaultCrypto.encryptStreamToFile(DigestInputStream(media, digest), video, local, meta.sizeBytes) {
                        context.ensureActive()
                    }
                    if (preview.isNotEmpty()) thumb.writeBytes(VaultCrypto.encryptBytes(preview, local))
                }
            }
            check(MessageDigest.isEqual(expected, digest.digest())) { "Backup changed during recovery" }
            val entity = item.copy(
                id = targetId,
                displayName = if (conflict) "Recovered " + item.displayName else item.displayName,
                encryptedFilePath = video.absolutePath,
                encryptedThumbPath = thumb.takeIf { it.exists() }?.absolutePath
            )
            check(MessageDigest.isEqual(expected, VaultArchive.mediaDigest(entity, local)))
            coroutineContext.ensureActive()
            publishing = true
            dao.insert(entity)
            marker.delete()
        } finally {
            // If the DB insert was interrupted, a later healthy read reconciles this marker.
            if (!publishing && stagingFileRemoved(thumb) && stagingFileRemoved(video)) marker.delete()
        }
    }
}
