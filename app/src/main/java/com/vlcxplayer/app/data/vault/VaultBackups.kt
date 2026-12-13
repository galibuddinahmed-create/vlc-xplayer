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
import java.io.EOFException
import java.io.File
import java.io.FileNotFoundException
import java.nio.file.Files
import java.util.UUID
import java.security.DigestInputStream
import java.security.MessageDigest
import kotlin.coroutines.coroutineContext

internal data class VaultBackupHealth(
    val lastVerifiedAtMs: Long = 0,
    val folderName: String? = null,
    val available: Boolean? = null
)

/** Append-only document tree. Deletion in Velo never propagates to this folder. */
internal class VaultBackups(
    context: Context,
    private val dao: VaultDao,
    private val subtitleTree: suspend () -> Uri?
) {
    private val resolver = context.contentResolver
    private val legacy = context.getSharedPreferences("vault_backup_v1", Context.MODE_PRIVATE)
    private val dir = File(context.filesDir, "vault")
    private val store = VaultBackupConfigStore(File(context.noBackupFilesDir, "vault-backup-v2"))
    private val mutex = Mutex()
    private val grantFlags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
    private val recoveryMarker = Regex("[0-9a-f-]{36}\\.recovery-pending")
    private val initialConfig = runCatching {
        store.read {
            val tree = legacy.getString("tree", null) ?: return@read null
            val key = checkNotNull(legacy.getString("key", null))
            val copies = legacy.all.mapNotNull { (name, value) ->
                if (name.startsWith("copy:") && value is String) name.drop(5) to value else null
            }.toMap()
            VaultBackupConfig(tree, key, legacy.getInt("managed_flags", grantFlags), copies)
        }
    }
    @Volatile private var current = initialConfig.getOrNull()
    val progress = MutableStateFlow<String?>(null)
    val message = MutableStateFlow<String?>(
        if (initialConfig.isFailure) "Could not read local backup settings. Your backup documents were kept." else null
    )
    private val inTrash = MutableStateFlow<Set<String>>(emptySet())
    val alreadyInTrashIds = inTrash.asStateFlow()
    val enabled = MutableStateFlow(current != null)
    val checkedIds = MutableStateFlow(current?.verifiedIds.orEmpty())
    private val folderHealth = MutableStateFlow(VaultBackupHealth(current?.lastVerifiedAtMs ?: 0L))
    val health = folderHealth.asStateFlow()

    suspend fun refreshHealth() = withContext(Dispatchers.IO) {
        mutex.withLock { inspectHealth(current) }
    }

    private fun inspectHealth(config: VaultBackupConfig?) {
        if (config == null) {
            folderHealth.value = VaultBackupHealth()
            return
        }
        val tree = Uri.parse(config.tree)
        val name = runCatching {
            if ((permissions(tree) and grantFlags) != grantFlags) return@runCatching null
            val entry = Docs.buildDocumentUriUsingTree(tree, Docs.getTreeDocumentId(tree))
            resolver.query(entry, arrayOf(Docs.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0)?.ifBlank { "Selected folder" } ?: "Selected folder"
                else null
            }
        }.getOrNull()
        folderHealth.value = VaultBackupHealth(config.lastVerifiedAtMs, name ?: folderHealth.value.folderName, name != null)
    }


    fun configuredFolderMatches(folder: Uri): Boolean =
        current?.tree?.let { sameTree(Uri.parse(it), folder) } == true

    private fun commit(config: VaultBackupConfig?, verifiedIds: Set<String> = config?.verifiedIds.orEmpty()) {
        val next = config?.copy(verifiedIds = verifiedIds.toSet())
        val changedFolder = current?.tree != next?.tree
        store.commit(next)
        current = next
        enabled.value = next != null
        checkedIds.value = verifiedIds
        folderHealth.value = if (next == null) VaultBackupHealth()
            else if (changedFolder) VaultBackupHealth(next.lastVerifiedAtMs)
            else folderHealth.value.copy(lastVerifiedAtMs = next.lastVerifiedAtMs)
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
            val old = current
            try {
                commit(null)
                inTrash.value = emptySet()
                if (old != null) runCatching { releaseObsoleteTree(Uri.parse(old.tree), old.managedFlags) }
                message.value = "Automatic backup off. Existing copies still need your saved code."
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                message.value = "Could not turn off automatic backup. Existing backup documents were kept."
            }
        }
    }

    private data class ArchiveCopy(val uri: Uri, val meta: VaultVideoEntity, val sha256: ByteArray)

    private suspend fun readCopy(
        uri: Uri, secret: ByteArray, metadataVerified: () -> Unit = {}, checkActive: () -> Unit = {}
    ): ArchiveCopy {
        val job = coroutineContext
        val (saved, hash) = checkNotNull(resolver.openInputStream(uri)).use {
            VaultArchive.authenticatedMediaDigest(it, secret, metadataVerified) {
                job.ensureActive()
                checkActive()
            }
        }
        return ArchiveCopy(uri, saved, hash)
    }

    private fun isCopy(copy: ArchiveCopy, item: VaultVideoEntity, expected: ByteArray): Boolean =
        copy.meta.id == item.id && copy.meta.sizeBytes == item.sizeBytes &&
            MessageDigest.isEqual(expected, copy.sha256)

    private suspend fun writeVerified(
        tree: Uri,
        item: VaultVideoEntity,
        local: ByteArray,
        secret: ByteArray,
        expected: ByteArray,
        checkActive: () -> Unit = {}
    ): Uri {
        coroutineContext.ensureActive()
        val job = coroutineContext
        checkActive()
        val mime = requireNotNull(VaultMediaType.forArchive(item.displayName, item.mimeType))
        val parent = Docs.buildDocumentUriUsingTree(tree, Docs.getTreeDocumentId(tree))
        val target = checkNotNull(Docs.createDocument(resolver, parent, "application/octet-stream",
            "Velo-" + UUID.randomUUID() + ".velo"))
        // A close or read-back failure can be transient even after a complete remote write.
        // Never delete candidate archives. A later authenticated scan can reuse them.
        checkNotNull(resolver.openOutputStream(target, "w")).use {
            VaultArchive.write(item.copy(mimeType = mime), local, secret, it) {
                job.ensureActive()
                checkActive()
            }
        }
        check(isCopy(readCopy(target, secret, checkActive = checkActive), item, expected))
        return target
    }

    suspend fun onImport(
        id: String, local: ByteArray, expected: ByteArray, checkActive: () -> Unit = {}
    ): Boolean = mutex.withLock {
        val active = current ?: return@withLock false
        val tree = Uri.parse(active.tree)
        try {
            checkActive()
            val item = checkNotNull(dao.getById(id))
            val secret = VaultCrypto.unwrapMasterKeyWithKeystore(active.wrappedKey)
            try {
                val prior = active.copies[id]?.let { readCopy(Uri.parse(it), secret, checkActive = checkActive) }
                val match = prior?.takeIf { isCopy(it, item, expected) }?.uri
                    ?: writeVerified(tree, item, local, secret, expected, checkActive)
                checkActive()
                if (active.copies[id] != match.toString() || id !in active.verifiedIds) {
                    commit(active.copy(copies = active.copies + (id to match.toString()),
                        lastVerifiedAtMs = System.currentTimeMillis()), checkedIds.value + id)
                }
            } finally { secret.fill(0) }
            true
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            checkedIds.value = checkedIds.value - id
            message.value = "Backup could not be verified. Originals and backup documents were kept."
            false
        }
    }

    private class CandidateArchiveUnreadable(cause: Exception) : Exception(cause)

    private suspend fun scanCandidate(
        folder: Uri, secret: ByteArray, strict: Boolean = true
    ): Map<String, List<ArchiveCopy>> {
        val files = listArchives(folder)
        val copies = mutableMapOf<String, MutableList<ArchiveCopy>>()
        for ((index, uri) in files.withIndex()) {
            progress.value = "Checking existing backup ${index + 1} of ${files.size}"
            var metadataAuthenticated = false
            try {
                val copy = readCopy(uri, secret, metadataVerified = { metadataAuthenticated = true })
                copies.getOrPut(copy.meta.id) { mutableListOf() }.add(copy)
            } catch (e: CancellationException) {
                throw e
            } catch (e: EOFException) {
                // A truncated payload is retryable only after its authenticated header
                // proves it belongs to this recovery code. Never guess from a name or EOF.
                if (strict && !metadataAuthenticated) throw CandidateArchiveUnreadable(e)
            } catch (e: Exception) {
                // Wrong code (including a mixed folder), corruption or provider failure.
                // Do not append to this folder unless every usable archive authenticates.
                if (strict) throw CandidateArchiveUnreadable(e)
            }
        }
        // Clear a stale truncated archive only through an explicit file-manager action.
        return copies
    }

    private suspend fun stageAndActivate(folder: Uri, secret: ByteArray, local: ByteArray) {
        val old = current
        val existing = scanCandidate(folder, secret)
        val items = dao.observeAll().first()
        val copies = linkedMapOf<String, String>()
        for ((index, item) in items.withIndex()) {
            coroutineContext.ensureActive()
            progress.value = "Backing up and verifying ${index + 1} of ${items.size}"
            val expected = VaultArchive.mediaDigest(item, local)
            val chosen = existing[item.id]?.firstOrNull { isCopy(it, item, expected) }?.uri
                ?: writeVerified(folder, item, local, secret, expected)
            copies[item.id] = chosen.toString()
        }

        // Imports can add items during slow provider I/O. Never activate a stale snapshot.
        check(dao.observeAll().first() == items) { "Vault changed during backup verification" }
        val wrapped = VaultCrypto.wrapMasterKeyWithKeystore(secret)
        val before = permissions(folder)
        var activated = false
        try {
            resolver.takePersistableUriPermission(folder, grantFlags)
            check((permissions(folder) and grantFlags) == grantFlags)
            coroutineContext.ensureActive()
            // Only this durable atomic commit replaces the old configuration and copy index.
            commit(VaultBackupConfig(folder.toString(), wrapped, grantFlags and before.inv(), copies,
                lastVerifiedAtMs = if (copies.isEmpty()) 0L else System.currentTimeMillis()))
            activated = true
        } finally {
            if (!activated) release(folder, grantFlags and before.inv())
        }
        if (old != null && !sameTree(Uri.parse(old.tree), folder)) {
            runCatching { releaseObsoleteTree(Uri.parse(old.tree), old.managedFlags) }
        }
        message.value = if (items.isEmpty()) "Automatic backup enabled. Import your first file to verify storage."
            else "Backup folder active. Verified all ${items.size} vault copies."
    }

    private suspend fun verifyCurrent(active: VaultBackupConfig, local: ByteArray, secret: ByteArray) {
        val tree = Uri.parse(active.tree)
        val items = dao.observeAll().first()
        val currentIds = items.asSequence().map { it.id }.toHashSet()
        val updated = active.copies.filterKeys { it in currentIds }.toMutableMap()
        val verified = mutableSetOf<String>()
        var recoveredCopies: Map<String, List<ArchiveCopy>>? = null
        for ((index, item) in items.withIndex()) {
            coroutineContext.ensureActive()
            progress.value = "Backing up and verifying ${index + 1} of ${items.size}"
            try {
                val expected = VaultArchive.mediaDigest(item, local)
                // An I/O failure reading a known file is not evidence that it disappeared.
                val prior = try {
                    updated[item.id]?.let { readCopy(Uri.parse(it), secret) }
                } catch (_: FileNotFoundException) {
                    // Provider no longer has this index entry; verified replacement can be appended.
                    null
                }
                val result = prior?.takeIf { isCopy(it, item, expected) }?.uri ?: run {
                    // Reuse fully written copies from earlier interrupted attempts, if possible.
                    val scanned = recoveredCopies ?: scanCandidate(tree, secret, strict = false).also { recoveredCopies = it }
                    scanned[item.id]?.firstOrNull { isCopy(it, item, expected) }?.uri
                        ?: writeVerified(tree, item, local, secret, expected)
                }
                updated[item.id] = result.toString()
                verified += item.id
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Keep the existing index available for a later recheck.
            }
        }
        val copyIndex = updated.toMap()
        val checkedAt = if (verified.isNotEmpty()) System.currentTimeMillis() else active.lastVerifiedAtMs
        if (copyIndex != active.copies || verified != active.verifiedIds || checkedAt != active.lastVerifiedAtMs) {
            commit(active.copy(copies = copyIndex, lastVerifiedAtMs = checkedAt), verified)
        } else checkedIds.value = verified
        message.value = when {
            items.isEmpty() -> "Automatic backup enabled. Import your first file to verify storage."
            verified.size == items.size -> "Verified all ${verified.size} backups. Keep an off-device copy and your code."
            else -> "Verified ${verified.size} of ${items.size}. Retry after checking folder access and free space. No backup documents were removed."
        }
    }

    suspend fun run(local: ByteArray, folder: Uri?, code: String?, recover: Boolean, trashedIds: Set<String>) =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                progress.value = "Opening backup folder"
                message.value = null
                inTrash.value = emptySet()
                val old = current
                val changing = !recover && folder != null && !configuredFolderMatches(folder)
                val unchanged = if (old != null) " Previous automatic backup stays active." else ""
                try {
                    val tree = folder ?: Uri.parse(checkNotNull(old).tree)
                    val secret = if (recover || changing) VaultArchive.parseCode(checkNotNull(code))
                        else VaultCrypto.unwrapMasterKeyWithKeystore(checkNotNull(old).wrappedKey)
                    try {
                        when {
                            recover -> {
                                reconcileRecoveryMarkers()
                                restore(tree, local, secret, trashedIds)
                            }
                            changing -> stageAndActivate(tree, secret, local)
                            else -> {
                                var active = checkNotNull(old)
                                if (folder != null) {
                                    val before = permissions(tree)
                                    try {
                                        resolver.takePersistableUriPermission(tree, grantFlags)
                                        val managed = active.managedFlags or (grantFlags and before.inv())
                                        val refreshed = active.copy(tree = tree.toString(), managedFlags = managed)
                                        if (refreshed != active) commit(refreshed, checkedIds.value)
                                        active = refreshed
                                    } catch (e: Exception) {
                                        release(tree, grantFlags and before.inv())
                                        throw e
                                    }
                                }
                                verifyCurrent(active, local, secret)
                            }
                        }
                    } finally { secret.fill(0) }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: CandidateArchiveUnreadable) {
                    message.value = "Some backup documents could not be authenticated. Check the original code or select a different folder. No documents were removed.$unchanged"
                } catch (_: Exception) {
                    message.value = when {
                        recover -> "Could not open this backup. Check the code, storage and folder access."
                        changing -> "Folder not switched. Check the code, storage and access, then retry with the same code.$unchanged"
                        else -> "Could not verify this backup. Check folder access and retry. Existing documents were kept."
                    }
                } finally {
                    progress.value = null
                }
                inspectHealth(current)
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

    private suspend fun reconcileRecoveryMarkers() {
        val candidates = dir.listFiles().orEmpty().filter { it.name.matches(recoveryMarker) && it.isFile }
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
            } else if (Files.notExists(thumb.toPath()) && Files.notExists(media.toPath())) {
                marker.delete()
            }
            // Even after 24 hours, an unreferenced payload can be the only recovered copy.
            // Reconcile markers, never automatically erase their encrypted media.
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
                    val job = coroutineContext
                    VaultArchive.authenticatedMediaDigest(it, secret) { job.ensureActive() }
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
            if (!publishing && video.length() - VaultCrypto.HEADER_SIZE != original.sizeBytes &&
                stagingFileRemoved(thumb) && stagingFileRemoved(video)) marker.delete()
        }
    }
}
