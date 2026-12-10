package com.vlcxplayer.app.data.vault

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Random

class VaultCryptoTest {

    @Test
    fun aesCtrEncryptDecryptAndRandomAccessRangeMatchExactly() {
        val key = VaultCrypto.generateRandomAes256Key()
        val plaintext = ByteArray(200_000)
        Random(42L).nextBytes(plaintext)

        val temp = File.createTempFile("vault_test", ".vlt")
        try {
            val written = VaultCrypto.encryptStreamToFile(ByteArrayInputStream(plaintext), temp, key)
            assertEquals(plaintext.size.toLong(), written)
            assertEquals(plaintext.size.toLong() + VaultCrypto.HEADER_SIZE, temp.length())

            // Full sequential decrypt
            val fullOut = ByteArrayOutputStream()
            VaultCrypto.decryptFileToStream(temp, fullOut, key)
            assertArrayEquals(plaintext, fullOut.toByteArray())

            // Unaligned mid-file random-access range #1 (bytes 17..1024)
            val range1 = ByteArrayOutputStream()
            VaultCrypto.streamDecryptedRange(temp, key, startOffset = 17L, length = 1007L, output = range1)
            assertArrayEquals(plaintext.copyOfRange(17, 17 + 1007), range1.toByteArray())

            // Unaligned mid-file random-access range #2 across 64KB chunks (bytes 65539..131100)
            val range2 = ByteArrayOutputStream()
            val len2 = 131100 - 65539
            VaultCrypto.streamDecryptedRange(temp, key, startOffset = 65539L, length = len2.toLong(), output = range2)
            assertArrayEquals(plaintext.copyOfRange(65539, 131100), range2.toByteArray())

            // Tail range
            val tailStart = plaintext.size - 123
            val tailOut = ByteArrayOutputStream()
            VaultCrypto.streamDecryptedRange(temp, key, startOffset = tailStart.toLong(), length = 123L, output = tailOut)
            assertArrayEquals(plaintext.copyOfRange(tailStart, plaintext.size), tailOut.toByteArray())
        } finally {
            temp.delete()
        }
    }

    @Test
    fun encryptAndDecryptThumbnailBytesRoundTrip() {
        val key = VaultCrypto.generateRandomAes256Key()
        val raw = "FAKE_JPEG_THUMBNAIL_PAYLOAD_1234567890".toByteArray()
        val enc = VaultCrypto.encryptBytes(raw, key)
        val temp = File.createTempFile("vault_thumb", ".tmb")
        try {
            temp.writeBytes(enc)
            val dec = VaultCrypto.decryptBytes(temp, key)
            assertArrayEquals(raw, dec)
        } finally {
            temp.delete()
        }
    }
}
