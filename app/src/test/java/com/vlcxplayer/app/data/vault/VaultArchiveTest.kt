package com.vlcxplayer.app.data.vault

import com.vlcxplayer.app.data.local.VaultVideoEntity
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream
import java.util.UUID

class VaultArchiveTest {
    private val code = VaultArchive.newCode()
    private val secret = VaultArchive.parseCode(code)
    private val local = VaultCrypto.generateRandomAes256Key()

    private fun media(bytes: ByteArray, test: (VaultVideoEntity) -> Unit) {
        val file = File.createTempFile("archive", ".vlt")
        val thumb = File.createTempFile("preview", ".tmb")
        try {
            VaultCrypto.encryptStreamToFile(bytes.inputStream(), file, local)
            thumb.writeBytes(VaultCrypto.encryptBytes(byteArrayOf(1, 2, 3), local))
            val item = VaultVideoEntity(UUID.randomUUID().toString(), "Private film.mp4",
                5000, bytes.size.toLong(), 1280, 720, "video/mp4", file.path, thumb.path, "Movies")
            test(item)
        } finally {
            file.delete()
            thumb.delete()
        }
    }

    private fun encode(item: VaultVideoEntity) = ByteArrayOutputStream().apply {
        VaultArchive.write(item, local, secret, this)
    }.toByteArray()

    private fun reject(bytes: ByteArray, key: ByteArray = secret) {
        assertThrows(Exception::class.java) { VaultArchive.verify(bytes.inputStream(), key) }
    }

    @Test fun recoveryCodeRoundTripsAndDetectsTypos() {
        repeat(100) {
            val value = VaultArchive.newCode()
            val compact = value.lowercase().replace("-", " ")
            assertArrayEquals(VaultArchive.parseCode(value), VaultArchive.parseCode(compact))
            val altered = value.dropLast(1) + if (value.last() == '1') "0" else "1"
            assertThrows(IllegalArgumentException::class.java) { VaultArchive.parseCode(altered) }
        }
        assertThrows(IllegalArgumentException::class.java) { VaultArchive.parseCode("1234") }
    }

    @Test fun restoresToDifferentDeviceKeyAndSeeksWithoutOriginalFiles() {
        val block = VaultArchive.BLOCK
        for (size in listOf(1, 15, 16, 17, 65535, 65536, 65537, block - 1, block, block + 1, 3 * block + 37)) {
            val bytes = kotlin.random.Random(size).nextBytes(size)
            media(bytes) { item ->
                val copy = encode(item)
                File(item.encryptedFilePath).delete()
                File(item.encryptedThumbPath!!).delete()
                val next = VaultCrypto.generateRandomAes256Key()
                val dest = File.createTempFile("newphone", ".vlt")
                try {
                    val metadata = VaultArchive.read(copy.inputStream(), VaultArchive.parseCode(code)) { meta, thumb, input ->
                        assertArrayEquals(byteArrayOf(1, 2, 3), thumb)
                        VaultCrypto.encryptStreamToFile(input, dest, next, meta.sizeBytes)
                    }
                    assertEquals(item.copy(encryptedFilePath = "", encryptedThumbPath = null), metadata)
                    assertArrayEquals(bytes, VaultCrypto.decryptBytes(dest, next))
                    val start = size / 3
                    val output = ByteArrayOutputStream()
                    VaultCrypto.streamDecryptedRange(dest, next, start.toLong(), (size - start).toLong(), output)
                    assertArrayEquals(bytes.copyOfRange(start, size), output.toByteArray())
                } finally { dest.delete() }
            }
        }
    }

    @Test fun wrongCodeOrAlteredContentNeverVerifies() = media(ByteArray(4097)) { item ->
        val copy = encode(item)
        reject(copy, VaultArchive.parseCode(VaultArchive.newCode()))
        for (i in listOf(0, 3, 4, 35, 36, 39, 40, 99, copy.size / 2, copy.lastIndex)) {
            reject(copy.clone().apply { this[i] = (this[i].toInt() xor 1).toByte() })
        }
        reject(copy + 0.toByte())
        assertEquals(item.id, VaultArchive.verify(copy.inputStream(), secret).id)
    }

    @Test fun everyTruncationFailsClosed() = media(ByteArray(17)) { item ->
        val copy = encode(item)
        for (n in 0 until copy.size) reject(copy.copyOf(n))
    }

    @Test fun photosAndUnicodeNamesSurviveWithoutThumbnail() = media(ByteArray(99)) { item ->
        val photo = item.copy(mimeType = "image/jpeg", displayName = "\u0635\u0648\u0631\u0629.jpg", encryptedThumbPath = null)
        val data = encode(photo)
        val meta = VaultArchive.verify(data.inputStream(), secret)
        assertTrue(meta.isImage)
        assertEquals(photo.displayName, meta.displayName)
        assertFalse(data.toString(Charsets.ISO_8859_1).contains("Movies"))
    }

    @Test fun interruptedWritesPreserveSourceAndPreviousBackup() = media(ByteArray(10000)) { item ->
        val good = encode(item)
        val partial = ByteArrayOutputStream()
        val interrupted = object : OutputStream() {
            override fun write(b: Int) {
                if (partial.size() == 300) throw java.io.IOException("Device full")
                partial.write(b)
            }
        }
        assertThrows(java.io.IOException::class.java) { VaultArchive.write(item, local, secret, interrupted) }
        reject(partial.toByteArray())
        assertEquals(item.id, VaultArchive.verify(good.inputStream(), secret).id)
        assertArrayEquals(ByteArray(10000), VaultCrypto.decryptBytes(File(item.encryptedFilePath), local))
    }

    @Test fun freshEncryptionAndNoPlaintext() = media("Private film.mp4".repeat(80).toByteArray()) { item ->
        val a = encode(item)
        val b = encode(item)
        assertFalse(a.contentEquals(b))
        assertFalse(a.toString(Charsets.ISO_8859_1).contains("Private film.mp4"))
        reject(a.copyOfRange(0, a.size / 2) + b.copyOfRange(b.size / 2, b.size))
    }

    @Test fun invalidLocalSizePreventsBackup() = media(ByteArray(57)) { item ->
        assertThrows(IllegalArgumentException::class.java) { encode(item.copy(sizeBytes = 56)) }
    }

    @Test fun localVerificationCanAbortBeforeConsumingAnEntireMediaFile() = media(ByteArray(512 * 1024)) { item ->
        var reads = 0
        org.junit.Assert.assertThrows(java.util.concurrent.CancellationException::class.java) {
            VaultArchive.mediaDigest(item, local) {
                if (++reads == 2) throw java.util.concurrent.CancellationException("Vault locked")
            }
        }
        assertEquals(2, reads)
        assertTrue(File(item.encryptedFilePath).isFile)
    }

    @Test fun detectsSameLengthCorruptionInExistingVaultMedia() = media(ByteArray(70000)) { item ->
        val hash = VaultArchive.mediaDigest(item, local)
        val file = File(item.encryptedFilePath)
        val data = file.readBytes()
        data[322] = (data[322].toInt() xor 1).toByte()
        file.writeBytes(data)
        assertEquals(item.sizeBytes + VaultCrypto.HEADER_SIZE, file.length())
        assertFalse(hash.contentEquals(VaultArchive.mediaDigest(item, local)))
    }

    @Test fun streamingPhotoReadMatchesOriginal() = media(ByteArray(131073) { it.toByte() }) { item ->
        val bytes = VaultCrypto.withDecryptedStream(File(item.encryptedFilePath), local) { it.readBytes() }
        assertArrayEquals(ByteArray(131073) { it.toByte() }, bytes)
    }
}
