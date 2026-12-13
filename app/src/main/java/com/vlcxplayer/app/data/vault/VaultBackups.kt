package com.vlcxplayer.app.data.vault

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract as Docs
import com.vlcxplayer.app.data.local.VaultDao
import com.vlcxplayer.app.data.local.VaultVideoEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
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
import javax.crypto.AEADBadTagException
import kotlin.coroutines.coroutineContext

internal data class VaultFolderProbe(val containsBackups: Boolean, val appearsLocal: Boolean, val readable: Boolean = true)

internal data class VaultBackupHealth(
    val lastVerifiedAtMs: Long = 0,
    val folderName: String? = null,
    val available: Boolean? = null,
    val missingVerifiedCopies: Int = 0
)

/** Append-only document tree. Deletion in Velo never propagates to this folder. */
internal class VaultBackups(
    context: Context,
    private val dao: VaultDao,
    readConfig: Boolean = true,
    private val subtitleTree: suspend () -> Uri?
) {
    private val resolver = context.contentResolver
    private val legacy = context.getSharedPreferences("vault_backup_v1", Context.MODE_PRIVATE)
    private val dir = File(context.filesDir, "vault")
    private val store = VaultBackupConfigStore(File(context.noBackupFilesDir, "vault-backup-v2"))
    private var legacyNeedsMigration = false
    private val mutex = Mutex()
    private val grantFlags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
    private val recoveryMarker = Regex("[0-9a-f-]{36}\\.recovery-pending")
    private val initialConfig = runCatching {
        if (!readConfig) return@runCatching null
        store.read {
            val tree = legacy.getString("tree", null) ?: return@read null
            val key = checkNotNull(legacy.getString("key", null))
            legacyNeedsMigration = true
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
    private val needsBackup = MutableStateFlow(false)
    val restoreNeedsBackup = needsBackup.asStateFlow()
    val enabled = MutableStateFlow(current != null)
    val checkedIds = MutableStateFlow(current?.verifiedIds.orEmpty())
    private val folderHealth = MutableStateFlow(VaultBackupHealth(current?.lastVerifiedAtMs ?: 0L))
    val health = folderHealth.asStateFlow()

    private fun wrapBackupKey(key: ByteArray): String = VaultCrypto.wrapMasterKeyWithKeystore(key)
    private fun unwrapBackupKey(key: String): ByteArray = VaultCrypto.unwrapMasterKeyWithKeystore(key)

    suspend fun refreshHealth() = withContext(Dispatchers.IO) {
        mutex.withLock {
            migrateLegacyIfNeeded()
            inspectHealth(current)
        }
    }

    fun dismissRestoreReminder() { needsBackup.value = false }

    private fun migrateLegacyIfNeeded() {
        val oldPrefs = legacy
        if (initialConfig.isFailure || !oldPrefs.contains("tree")) return
        try {
            if (legacyNeedsMigration) store.commit(current)
            legacyNeedsMigration = false
            oldPrefs.edit().clear().commit()
        } catch (_: Exception) {
            // Don't erase the only known config if its durable replacement failed.
        }
    }

    suspend fun probeFolder(folder: Uri): VaultFolderProbe = withContext(Dispatchers.IO) {
        val appearsLocal = folder.authority in setOf(
            "com.android.externalstorage.documents", "com.android.providers.downloads.documents",
            "com.android.providers.media.documents", "com.google.android.documentsui"
        )
        try {
            // Query the contents before displaying a new code. A metadata-only root
            // would give a false fresh-folder result when the provider is unavailable.
            VaultFolderProbe(listArchives(folder).any { VaultBackupDocuments.needsExistingCode(it.kind, it.sizeBytes) }, appearsLocal)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            VaultFolderProbe(containsBackups = false, appearsLocal = appearsLocal, readable = false)
        }
    }

    private fun inspectHealth(config: VaultBackupConfig?) {
        if (config == null) {
            folderHealth.value = VaultBackupHealth()
            return
        }
        val tree = Uri.parse(config.tree)
        try {
            check((permissions(tree) and grantFlags) == grantFlags)
            val entry = Docs.buildDocumentUriUsingTree(tree, Docs.getTreeDocumentId(tree))
            val name = checkNotNull(resolver.query(entry, arrayOf(Docs.Document.COLUMN_DISPLAY_NAME), null, null, null))
                .use { cursor ->
                    check(cursor.moveToFirst())
                    cursor.getString(0)?.ifBlank { "Selected folder" } ?: "Selected folder"
                }
            val documents = listArchives(tree).map { Docs.getDocumentId(it.uri) }.toHashSet()
            val missing = config.verifiedIds.count { id ->
                val indexed = config.copies[id]?.let(Uri::parse)
                indexed == null || Docs.getDocumentId(indexed) !in documents
            }
            folderHealth.value = VaultBackupHealth(config.lastVerifiedAtMs, name, true, missing)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            folderHealth.value = VaultBackupHealth(config.lastVerifiedAtMs, folderHealth.value.folderName, false)
        }
    }

    fun sameFolder(first: Uri, second: Uri): Boolean = sameTree(first, second)

    fun configuredFolderMatches(folder: Uri): Boolean =
        current?.tree?.let { sameTree(Uri.parse(it), folder) } == true

    private fun commit(config: VaultBackupConfig?, verifiedIds: Set<String> = config?.verifiedIds.orEmpty()) {
        val next = config?.copy(verifiedIds = verifiedIds.toSet())
        val changedFolder = current?.tree != next?.tree
        store.commit(next)
        current = next
        legacyNeedsMigration = false
        legacy.takeIf { it.contains("tree") }?.let { oldPrefs -> runCatching { oldPrefs.edit().clear().commit() } }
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
                coroutineContext.ensureActive()
                commit(null)
                inTrash.value = emptySet()
                if (old != null) withContext(NonCancellable) {
                    runCatching { releaseObsoleteTree(Uri.parse(old.tree), old.managedFlags) }
                }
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
            "Velo-" + UUID.randomUUID() + ".velo-pending"))
        // A close or read-back failure can be transient even after a complete remote write.
        // Never delete candidate archives. A later authenticated scan can reuse them.
        checkNotNull(resolver.openOutputStream(target, "w")).use {
            VaultArchive.write(item.copy(mimeType = mime), local, secret, it) {
                job.ensureActive()
                checkActive()
            }
        }
        check(isCopy(readCopy(target, secret, checkActive = checkActive), item, expected))
        checkActive()
        job.ensureActive()
        // Some providers cannot rename. The authenticated .velo-pending file is still portable.
        return try {
            val parentName = queryBackupName(target)
            if (parentName?.endsWith(".velo-pending", true) == true) {
                Docs.renameDocument(resolver, target, parentName.removeSuffix("-pending")) ?: target
            } else target
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) { target }
    }

    suspend fun onImport(
        id: String, local: ByteArray, expected: ByteArray, checkActive: () -> Unit = {}
    ): Boolean = mutex.withLock {
        val active = current ?: return@withLock false
        val tree = Uri.parse(active.tree)
        try {
            checkActive()
            val item = checkNotNull(dao.getById(id))
            val secret = unwrapBackupKey(active.wrappedKey)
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

    private fun queryBackupName(uri: Uri): String? =
        resolver.query(uri, arrayOf(Docs.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        }

    private class CandidateArchiveUnreadable(cause: Exception) : Exception(cause)

    private data class CandidateScan(val copies: Map<String, List<ArchiveCopy>>, val interrupted: Int)

    private suspend fun scanCandidate(
        folder: Uri, secret: ByteArray, strict: Boolean = true
    ): CandidateScan {
        val files = listArchives(folder)
        val copies = mutableMapOf<String, MutableList<ArchiveCopy>>()
        var interrupted = 0
        for ((index, archive) in files.withIndex()) {
            progress.value = "Checking existing backup ${index + 1} of ${files.size}"
            var metadataAuthenticated = false
            try {
                val copy = readCopy(archive.uri, secret, metadataVerified = { metadataAuthenticated = true })
                copies.getOrPut(copy.meta.id) { mutableListOf() }.add(copy)
            } catch (e: CancellationException) {
                throw e
            } catch (e: EOFException) {
                // A truncated payload is retryable only after its authenticated header
                // proves it belongs to this recovery code. Never guess from a name or EOF.
                if (strict && !VaultBackupDocuments.canSkipTruncation(archive.kind, metadataAuthenticated)) {
                    throw CandidateArchiveUnreadable(e)
                }
                interrupted++
            } catch (e: Exception) {
                // Wrong code (including a mixed folder), corruption or provider failure.
                // Do not append to this folder unless every usable archive authenticates.
                if (strict) throw CandidateArchiveUnreadable(e)
            }
        }
        // Keep interrupted files; count them separately so a valid retry can go forward.
        return CandidateScan(copies, interrupted)
    }

    private suspend fun stageAndActivate(folder: Uri, secret: ByteArray, local: ByteArray) {
        val old = current
        val existing = scanCandidate(folder, secret)
        val items = dao.observeAll().first()
        val copies = linkedMapOf<String, String>()
        for ((index, item) in items.withIndex()) {
            coroutineContext.ensureActive()
            progress.value = "Backing up and verifying ${index + 1} of ${items.size}"
            val job = coroutineContext
            val expected = VaultArchive.mediaDigest(item, local) { job.ensureActive() }
            val chosen = existing.copies[item.id]?.firstOrNull { isCopy(it, item, expected) }?.uri
                ?: writeVerified(folder, item, local, secret, expected)
            copies[item.id] = chosen.toString()
        }

        // Imports can add items during slow provider I/O. Never activate a stale snapshot.
        check(dao.observeAll().first() == items) { "Vault changed during backup verification" }
        val wrapped = wrapBackupKey(secret)
        val before = permissions(folder)
        var activated = false
        try {
            coroutineContext.ensureActive()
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
            withContext(NonCancellable) {
                // This is reached only after the new config and index were committed atomically.
                try { releaseObsoleteTree(Uri.parse(old.tree), old.managedFlags) } catch (_: Exception) { }
            }
        }
        val summary = if (items.isEmpty()) "Automatic backup enabled. Import your first file to verify storage."
            else "Backup folder active. Verified all ${items.size} vault copies."
        message.value = summary + if (existing.interrupted > 0)
            " ${existing.interrupted} interrupted backup files were skipped and kept." else ""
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
                val job = coroutineContext
                val expected = VaultArchive.mediaDigest(item, local) { job.ensureActive() }
                // An I/O failure reading a known file is not evidence that it disappeared.
                val prior = try {
                    updated[item.id]?.let { readCopy(Uri.parse(it), secret) }
                } catch (_: FileNotFoundException) {
                    // Provider no longer has this index entry; verified replacement can be appended.
                    null
                }
                val result = prior?.takeIf { isCopy(it, item, expected) }?.uri ?: run {
                    // Reuse fully written copies from earlier interrupted attempts, if possible.
                    val scanned = recoveredCopies ?: scanCandidate(tree, secret, strict = false).copies.also { recoveredCopies = it }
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
        coroutineContext.ensureActive()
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
                coroutineContext.ensureActive()
                migrateLegacyIfNeeded()
                progress.value = "Opening backup folder"
                message.value = null
                needsBackup.value = false
                inTrash.value = emptySet()
                val old = current
                val changing = !recover && folder != null && !configuredFolderMatches(folder)
                val unchanged = if (old != null) " Previous automatic backup stays active." else ""
                try {
                    val tree = folder ?: Uri.parse(checkNotNull(old).tree)
                    val secret = if (recover || changing) VaultArchive.parseCode(checkNotNull(code))
                        else unwrapBackupKey(checkNotNull(old).wrappedKey)
                    try {
                        when {
                            recover -> restore(tree, local, secret, trashedIds)
                            changing -> stageAndActivate(tree, secret, local)
                            else -> {
                                var active = checkNotNull(old)
                                if (folder != null) {
                                    val before = permissions(tree)
                                    try {
                                        coroutineContext.ensureActive()
                                        resolver.takePersistableUriPermission(tree, grantFlags)
                                        coroutineContext.ensureActive()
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
                    message.value = "Vault operation stopped. Any completed copies were kept."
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

    private data class BackupDocument(val uri: Uri, val kind: VaultBackupDocuments.Kind, val sizeBytes: Long?)

    private fun listArchives(tree: Uri): List<BackupDocument> {
        val children = Docs.buildChildDocumentsUriUsingTree(tree, Docs.getTreeDocumentId(tree))
        val projection = arrayOf(Docs.Document.COLUMN_DOCUMENT_ID, Docs.Document.COLUMN_DISPLAY_NAME,
            Docs.Document.COLUMN_SIZE, Docs.Document.COLUMN_MIME_TYPE)
        val uris = mutableListOf<BackupDocument>()
        checkNotNull(resolver.query(children, projection, null, null, null)).use { rows ->
            val idColumn = rows.getColumnIndexOrThrow(Docs.Document.COLUMN_DOCUMENT_ID)
            val nameColumn = rows.getColumnIndexOrThrow(Docs.Document.COLUMN_DISPLAY_NAME)
            val sizeColumn = rows.getColumnIndex(Docs.Document.COLUMN_SIZE)
            val mimeColumn = rows.getColumnIndex(Docs.Document.COLUMN_MIME_TYPE)
            while (rows.moveToNext()) {
                val id = rows.getString(idColumn) ?: continue
                val name = rows.getString(nameColumn) ?: continue
                if (mimeColumn >= 0 && rows.getString(mimeColumn) == Docs.Document.MIME_TYPE_DIR) continue
                val kind = VaultBackupDocuments.classify(name) ?: continue
                val size = sizeColumn.takeIf { it >= 0 && !rows.isNull(it) }?.let(rows::getLong)
                uris.add(BackupDocument(Docs.buildDocumentUriUsingTree(tree, id), kind, size))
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
        var rejectedCodes = 0
        val trashMatches = mutableSetOf<String>()
        var indexedBySize: MutableMap<Long, MutableList<VaultVideoEntity>>? = null
        val localDigests = mutableMapOf<String, ByteArray?>()
        for ((index, document) in uris.withIndex()) {
            val uri = document.uri
            var metadataAuthenticated = false
            coroutineContext.ensureActive()
            progress.value = "Checking backup ${index + 1} of ${uris.size}"
            try {
                // Authenticate the complete archive before reserving space for any encrypted copy.
                val (item, expected) = checkNotNull(resolver.openInputStream(uri)).use {
                    val job = coroutineContext
                    VaultArchive.authenticatedMediaDigest(it, secret, metadataVerified = { metadataAuthenticated = true }) {
                        job.ensureActive()
                    }
                }
                coroutineContext.ensureActive()
                val previous = dao.getById(item.id)
                val job = coroutineContext
                fun matches(candidate: VaultVideoEntity): Boolean {
                    if (candidate.sizeBytes != item.sizeBytes) return false
                    if (!localDigests.containsKey(candidate.id)) {
                        localDigests[candidate.id] = try {
                            VaultArchive.mediaDigest(candidate, local) { job.ensureActive() }
                        } catch (e: CancellationException) { throw e }
                        catch (_: Exception) { null }
                    }
                    return localDigests[candidate.id]?.let { MessageDigest.isEqual(it, expected) } == true
                }
                // Different phones can assign different IDs to the same bytes.
                // Never use a filename, size alone, or metadata as proof of a duplicate.
                val bySize = indexedBySize ?: dao.observeAll().first()
                    .groupBy { it.sizeBytes }.mapValues { it.value.toMutableList() }.toMutableMap()
                    .also { indexedBySize = it }
                val duplicate = if (previous != null && matches(previous)) previous.id
                    else bySize[item.sizeBytes].orEmpty().firstOrNull(::matches)?.id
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
                    check(MessageDigest.isEqual(expected, VaultArchive.mediaDigest(alternate, local) { job.ensureActive() }))
                    if (targetId in trashedIds) trashMatches += targetId else existing++
                    continue
                }
                dir.mkdirs()
                val recovered = persistRecovered(uri, item, targetId, local, secret, expected, conflict)
                val bucket = bySize.getOrPut(recovered.sizeBytes, ::mutableListOf)
                bucket.removeAll { it.id == recovered.id }
                bucket.add(recovered)
                localDigests[recovered.id] = expected
                restored++
                needsBackup.value = true
                // If a missing trashed file was rebuilt, retain the user's trash choice.
                if (targetId in trashedIds) trashMatches += targetId
            } catch (e: CancellationException) {
                throw e
            } catch (_: AEADBadTagException) {
                if (!metadataAuthenticated) rejectedCodes++
                failed++
            } catch (_: Exception) {
                failed++
            }
        }
        if (restored > 0) reconcileRecoveryMarkers()
        inTrash.value = trashMatches
        message.value = when {
            uris.isEmpty() -> "No .velo backups found. Select the folder containing the files."
            rejectedCodes > 0 && failed == uris.size && restored == 0 ->
                "This code did not open any backups in the folder. Check its original recovery code. Nothing changed."
            failed == uris.size -> "No files restored. Check the recovery code, free space and backup integrity."
            else -> buildString {
                append("$restored added to this Vault, $existing already present, $failed unreadable. Backups unchanged.")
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
    ): VaultVideoEntity {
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
            check(MessageDigest.isEqual(expected, VaultArchive.mediaDigest(entity, local) { context.ensureActive() }))
            coroutineContext.ensureActive()
            publishing = true
            dao.insert(entity)
            marker.delete()
            return entity
        } finally {
            // If the DB insert was interrupted, a later healthy read reconciles this marker.
            if (!publishing && video.length() - VaultCrypto.HEADER_SIZE != original.sizeBytes &&
                stagingFileRemoved(thumb) && stagingFileRemoved(video)) marker.delete()
        }
    }
}
