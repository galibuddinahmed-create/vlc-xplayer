package com.vlcxplayer.app.data.vault

import com.vlcxplayer.app.data.local.VaultVideoEntity
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.UUID

class VaultBackupSwitchTest {
    @Test fun failedSnapshotWriteLeavesPreviousCopyIndexAndCredentialAndDisconnectIsDurable() {
        val dir = Files.createTempDirectory("backup_config_test").toFile()
        try {
            val file = File(dir, "active-backup")
            val store = VaultBackupConfigStore(file)
            val old = VaultBackupConfig("content://old/folder", "wrapped-old", 3,
                mapOf("id1" to "content://old/id1", "id2" to "content://old/id2"), setOf("id1"))
            assertEquals(old, store.read { old })
            store.commit(old)
            val damagedCandidate = VaultBackupConfig("content://new/folder", "x".repeat(70_000), 3)
            assertThrows(IOException::class.java) { store.commit(damagedCandidate) }
            assertEquals(old, VaultBackupConfigStore(file).read { error("unexpected legacy fallback") })
            assertEquals(listOf("active-backup"), dir.list().orEmpty().toList())

            val new = VaultBackupConfig("content://new/folder", "wrapped-new", 2,
                mapOf("id1" to "content://new/id1", "id2" to "content://new/id2"))
            store.commit(new)
            assertEquals(new, VaultBackupConfigStore(file).read { old })
            store.commit(null)
            assertNull(VaultBackupConfigStore(file).read { old })
        } finally { dir.deleteRecursively() }
    }

    @Test fun oldVbc1ConfigWithoutTimestampStillLoadsAndNewTimeRoundTrips() {
        val dir = Files.createTempDirectory("backup_compat_test").toFile()
        try {
            val file = File(dir, "active-backup")
            java.io.DataOutputStream(file.outputStream()).use {
                it.writeInt(0x56424331)
                it.writeBoolean(true)
                it.writeUTF("content://folder")
                it.writeUTF("wrapped-key")
                it.writeInt(3)
                it.writeInt(1)
                it.writeUTF("id")
                it.writeUTF("content://copy")
                it.writeInt(1)
                it.writeUTF("id")
            }
            val store = VaultBackupConfigStore(file)
            val legacy = checkNotNull(store.read { null })
            assertEquals(0L, legacy.lastVerifiedAtMs)
            assertEquals(setOf("id"), legacy.verifiedIds)
            val timed = legacy.copy(lastVerifiedAtMs = 17_975L)
            store.commit(timed)
            assertEquals(timed, store.read { null })
        } finally { dir.deleteRecursively() }
    }

    @Test fun interruptedOwnStagesCanRetryWithoutTreatingFinishedArchivesAsEmpty() {
        val standard = checkNotNull(VaultBackupDocuments.classify("copy.veLO"))
        val stage = checkNotNull(VaultBackupDocuments.classify("Velo-99111111-1111-1111-1111-111111111111.velo-pending"))
        assertNull(VaultBackupDocuments.classify("just-a-name.velo-pending"))
        assertEquals(standard, VaultBackupDocuments.classify("document.velo.bin"))
        assertTrue(VaultBackupDocuments.needsExistingCode(standard, 0L))
        assertTrue(VaultBackupDocuments.needsExistingCode(stage, null))
        assertTrue(VaultBackupDocuments.needsExistingCode(stage, 40L))
        assertFalse(VaultBackupDocuments.needsExistingCode(stage, 0L))
        assertTrue(VaultBackupDocuments.canSkipTruncation(stage, false))
        assertTrue(VaultBackupDocuments.canSkipTruncation(standard, true))
        assertFalse(VaultBackupDocuments.canSkipTruncation(standard, false))
    }

    @Test fun unknownLegacyVideoWildcardCanStillBeBackedUpWithoutInventingAFormat() {
        val data = byteArrayOf(0, 0, 0, 24) + "ftypisom".toByteArray() + ByteArray(300)
        val source = File.createTempFile("vault_legacy", ".vlt")
        val local = VaultCrypto.generateRandomAes256Key()
        val key = VaultArchive.parseCode(VaultArchive.newCode())
        val wrongKey = VaultArchive.parseCode(VaultArchive.newCode())
        try {
            VaultCrypto.encryptStreamToFile(data.inputStream(), source, local)
            val item = VaultVideoEntity(UUID.randomUUID().toString(), "Untitled", 0, data.size.toLong(), 0, 0,
                "video/*", source.path, null, "Movies")
            val encoded = ByteArrayOutputStream().apply { VaultArchive.write(item, local, key, this) }.toByteArray()
            val verified = VaultArchive.verify(encoded.inputStream(), key)
            assertEquals("video/*", verified.mimeType)
            assertEquals("video/mp4", VaultMediaType.sniffLegacy(verified.mimeType, data))
            assertNull(VaultMediaType.sniffLegacy("image/*", data))
            assertEquals("image/*", VaultMediaType.forArchive("wrong.mp4", "image/*"))
            assertNull(VaultMediaType.forArchive("unknown", "application/octet-stream"))

            var metadataAuthenticated = false
            assertThrows(Exception::class.java) {
                VaultArchive.authenticatedMediaDigest(encoded.inputStream(), wrongKey,
                    metadataVerified = { metadataAuthenticated = true })
            }
            assertFalse(metadataAuthenticated)
            assertThrows(java.io.EOFException::class.java) {
                VaultArchive.authenticatedMediaDigest(encoded.copyOf(encoded.size - 5).inputStream(), key,
                    metadataVerified = { metadataAuthenticated = true })
            }
            assertTrue(metadataAuthenticated)
        } finally {
            key.fill(0)
            wrongKey.fill(0)
            local.fill(0)
            source.delete()
        }
    }
}
