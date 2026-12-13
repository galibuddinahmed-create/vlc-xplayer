package com.vlcxplayer.app.data.vault

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

internal data class VaultBackupConfig(
    val tree: String,
    val wrappedKey: String,
    val managedFlags: Int,
    val copies: Map<String, String> = emptyMap(),
    val verifiedIds: Set<String> = copies.keys,
    val lastVerifiedAtMs: Long = 0
)

/** One app-private, atomic snapshot. A null snapshot is an explicit disconnect, not legacy fallback. */
internal class VaultBackupConfigStore(private val file: File) {
    fun read(legacy: () -> VaultBackupConfig?): VaultBackupConfig? {
        if (Files.notExists(file.toPath())) return legacy()
        return DataInputStream(file.inputStream().buffered()).use { input ->
            check(input.readInt() == MAGIC)
            if (!input.readBoolean()) {
                check(input.read() == -1)
                null
            } else {
                val tree = input.readUTF()
                val key = input.readUTF()
                val flags = input.readInt()
                val count = input.readInt()
                require(count in 0..MAX_COPIES)
                val copies = buildMap {
                    repeat(count) { put(input.readUTF(), input.readUTF()) }
                }
                val verifiedCount = input.readInt()
                require(verifiedCount in 0..count)
                val verified = buildSet {
                    repeat(verifiedCount) { add(input.readUTF().also { check(copies.containsKey(it)) }) }
                }
                // Older VBC1 snapshots end after verified IDs; retain their backup config.
                val first = input.read()
                val lastVerifiedAt = if (first < 0) 0L else {
                    val tail = ByteArray(Long.SIZE_BYTES)
                    tail[0] = first.toByte()
                    input.readFully(tail, 1, tail.size - 1)
                    check(input.read() == -1)
                    java.nio.ByteBuffer.wrap(tail).long
                }
                VaultBackupConfig(tree, key, flags, copies, verified, lastVerifiedAt)
            }
        }
    }

    fun commit(snapshot: VaultBackupConfig?) {
        val parent = checkNotNull(file.parentFile)
        require(parent.isDirectory || parent.mkdirs())
        val temp = File.createTempFile(".backup-config-", ".stage", parent)
        try {
            FileOutputStream(temp).use { stream ->
                DataOutputStream(stream.buffered()).use { output ->
                    output.writeInt(MAGIC)
                    output.writeBoolean(snapshot != null)
                    if (snapshot != null) {
                        require(snapshot.copies.size <= MAX_COPIES && snapshot.copies.keys.containsAll(snapshot.verifiedIds))
                        output.writeUTF(snapshot.tree)
                        output.writeUTF(snapshot.wrappedKey)
                        output.writeInt(snapshot.managedFlags)
                        output.writeInt(snapshot.copies.size)
                        snapshot.copies.forEach { (id, location) ->
                            output.writeUTF(id)
                            output.writeUTF(location)
                        }
                        output.writeInt(snapshot.verifiedIds.size)
                        snapshot.verifiedIds.forEach(output::writeUTF)
                        output.writeLong(snapshot.lastVerifiedAtMs)
                    }
                    output.flush()
                    stream.fd.sync()
                }
            }
            // Never fall back to an unlink/copy sequence and expose a partial active config.
            Files.move(temp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            temp.delete()
        }
    }

    private companion object {
        const val MAGIC = 0x56424331 // VBC1, app-local config, separate from VBB1 archives.
        const val MAX_COPIES = 1_000_000
    }
}
