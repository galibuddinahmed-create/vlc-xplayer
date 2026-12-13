package com.vlcxplayer.app.data.vault

import com.vlcxplayer.app.data.local.VaultVideoEntity
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.util.UUID

class VaultRepositorySafetyTest {
    @Test fun normalizesGenericProviderMimeBeforeBackupAndRoundTrips() {
        val bytes = ByteArray(8193) { it.toByte() }
        val local = VaultCrypto.generateRandomAes256Key()
        val secret = VaultArchive.parseCode(VaultArchive.newCode())
        val file = File.createTempFile("generic_media", ".vlt")
        try {
            VaultCrypto.encryptStreamToFile(bytes.inputStream(), file, local)
            val item = VaultVideoEntity(
                UUID.randomUUID().toString(), "CLIP.MP4", 0, bytes.size.toLong(), 0, 0,
                "application/octet-stream", file.path, null, "Downloads"
            )
            val out = ByteArrayOutputStream()
            assertThrows(IllegalArgumentException::class.java) { VaultArchive.write(item, local, secret, out) }
            assertEquals(0, out.size())
            val mime = VaultMediaType.resolve(item.displayName, item.mimeType, "video/*")
            assertEquals("video/mp4", mime)
            assertEquals("image/jpeg", VaultMediaType.resolve("photo", " Image/JPEG; q=1 "))
            assertNull(VaultMediaType.resolve("unknown", "video/*", "application/octet-stream"))
            VaultArchive.write(item.copy(mimeType = mime!!), local, secret, out)

            val (meta, hash) = VaultArchive.authenticatedMediaDigest(out.toByteArray().inputStream(), secret)
            assertEquals("video/mp4", meta.mimeType)
            assertArrayEquals(MessageDigest.getInstance("SHA-256").digest(bytes), hash)
            assertArrayEquals(VaultArchive.mediaDigest(item, local), hash)
            // Matching the digest doesn't require a second encrypted local copy.
            assertEquals(bytes.size.toLong() + VaultCrypto.HEADER_SIZE, file.length())
        } finally {
            file.delete()
        }
    }

    @Test fun privateEraseOnlyClaimsAnExpectedRegularVaultFileOrVerifiedAbsence() {
        val folder = Files.createTempDirectory("vault-erase-test").toFile()
        try {
            val privateDir = File(folder, "vault").apply { mkdir() }
            val fixture = File(privateDir, "${UUID.randomUUID()}.vlt").apply { writeText("ciphertext") }
            assertTrue(removePrivateVaultFile(privateDir, fixture))
            assertFalse(fixture.exists())
            assertTrue(removePrivateVaultFile(privateDir, fixture))
            val unexpected = File(privateDir, "preferences.vlt").apply { writeText("unrelated") }
            assertFalse(removePrivateVaultFile(privateDir, unexpected))
            assertEquals("unrelated", unexpected.readText())
            val other = File(folder, "${UUID.randomUUID()}.vlt").apply { writeText("outside") }
            assertFalse(removePrivateVaultFile(privateDir, other))
            assertEquals("outside", other.readText())
            val directory = File(privateDir, "${UUID.randomUUID()}.vlt").apply { mkdir() }
            assertFalse(removePrivateVaultFile(privateDir, directory))
            assertTrue(directory.isDirectory)
        } finally {
            folder.deleteRecursively()
        }
    }
    @Test fun orphanInventoryCountsOnlyUnreferencedMediaWithoutRemovingFiles() {
        val folder = java.nio.file.Files.createTempDirectory("vault_orphan_test").toFile()
        try {
            val known = File(folder, "known.vlt").apply { writeBytes(ByteArray(10)) }
            val unknown = File(folder, "unreferenced.vlt").apply { writeBytes(ByteArray(28)) }
            File(folder, "preview.tmb").writeBytes(ByteArray(37))
            File(folder, "not-a-file.vlt").mkdir()
            val result = auditUnreferencedVaultMedia(folder, setOf(known.canonicalPath))
            assertEquals(VaultOrphanInventory(1, 28L), result)
            assertTrue(known.exists())
            assertTrue(unknown.exists())
        } finally { folder.deleteRecursively() }
    }
}
