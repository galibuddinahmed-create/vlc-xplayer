package com.vlcxplayer.app.data.vault

import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.attribute.BasicFileAttributes

/** Success means verified absent, not a failed/inaccessible lookup or an unexpected path. */
internal fun removePrivateVaultFile(vaultDir: File, file: File): Boolean {
    val path = file.toPath()
    val canonicalDir = vaultDir.canonicalFile
    if (file.parentFile?.canonicalFile != canonicalDir || file.canonicalFile != File(canonicalDir, file.name) ||
        !file.name.matches(Regex("[0-9a-f]{8}-([0-9a-f]{4}-){3}[0-9a-f]{12}\\.(vlt|tmb)"))) return false
    val isRegular = try {
        Files.readAttributes(path, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS).isRegularFile
    } catch (_: NoSuchFileException) {
        return true
    }
    if (!isRegular) return false
    Files.deleteIfExists(path)
    return try {
        Files.readAttributes(path, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
        false
    } catch (_: NoSuchFileException) {
        true
    }
}

internal data class VaultOrphanInventory(val count: Int, val encryptedBytes: Long)

/** A read-only, count/bytes-only audit. Never follows links or removes any bytes. */
internal fun auditUnreferencedVaultMedia(
    directory: File,
    referencedMedia: Set<String>,
    checkActive: () -> Unit = {}
): VaultOrphanInventory {
    val canonical = directory.canonicalFile
    var count = 0
    var bytes = 0L
    for (file in canonical.listFiles().orEmpty()) {
        checkActive()
        if (!file.name.endsWith(".vlt", ignoreCase = true) || file.path in referencedMedia) continue
        val attributes = try {
            Files.readAttributes(file.toPath(), BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
        } catch (_: NoSuchFileException) {
            continue
        }
        if (attributes.isRegularFile) {
            count++
            bytes += attributes.size().coerceAtMost(Long.MAX_VALUE - bytes)
        }
    }
    return VaultOrphanInventory(count, bytes)
}
