package com.vlcxplayer.app.data.vault

import com.vlcxplayer.app.ui.library.VaultFilter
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

    @Test fun rejectsBrokenHeadersAndOutOfBoundsReads() {
        val key = VaultCrypto.generateRandomAes256Key()
        val file = java.io.File.createTempFile("bad", ".vlt")
        try {
            val encrypted = VaultCrypto.encryptBytes(ByteArray(50), key)
            file.writeBytes(encrypted)
            for ((start, length) in listOf(-1L to 2L, 49L to 2L, 0L to Long.MAX_VALUE)) {
                org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
                    VaultCrypto.streamDecryptedRange(file, key, start, length, java.io.ByteArrayOutputStream())
                }
            }
            encrypted[0] = 0
            file.writeBytes(encrypted)
            org.junit.Assert.assertNull(VaultCrypto.decryptBytes(file, key))
            org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
                VaultCrypto.decryptFileToStream(file, java.io.ByteArrayOutputStream(), key)
            }
        } finally { file.delete() }
    }

    @Test fun randomizedSeeksMatchOriginalAcrossBlocksAndBuffers() {
        val random = kotlin.random.Random(834)
        val data = random.nextBytes(200003)
        val key = VaultCrypto.generateRandomAes256Key()
        val file = java.io.File.createTempFile("seek", ".vlt")
        try {
            VaultCrypto.encryptStreamToFile(data.inputStream(), file, key)
            repeat(300) {
                val start = random.nextInt(data.size)
                val end = random.nextInt(start + 1, data.size + 1)
                val output = java.io.ByteArrayOutputStream()
                VaultCrypto.streamDecryptedRange(file, key, start.toLong(), (end - start).toLong(), output)
                org.junit.Assert.assertArrayEquals(data.copyOfRange(start, end), output.toByteArray())
            }
        } finally { file.delete() }
    }

    @Test fun emptyOrShortImportsCannotSucceed() {
        val key = VaultCrypto.generateRandomAes256Key()
        val file = File.createTempFile("import", ".vlt")
        try {
            for (size in listOf(0, 1, 65535, 65537)) {
                org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
                    VaultCrypto.encryptStreamToFile(ByteArray(size).inputStream(), file, key, 65536)
                }
            }
            assertEquals(65536L, VaultCrypto.encryptStreamToFile(ByteArray(65536).inputStream(), file, key, 65536))
        } finally { file.delete() }
    }

    @Test fun byteRangesIncludeSuffixesAndRejectUnsatisfiableSeeks() {
        for (bad in listOf("100-", "101-102", "9-8", "-0", "-", "x-3", "2--3", "0-999999999999999999999")) {
            org.junit.Assert.assertNull(bad, VaultStreamServer.parseRange(bad, 100))
        }
        assertEquals(0L..99L, VaultStreamServer.parseRange("-200", 100))
        assertEquals(91L..99L, VaultStreamServer.parseRange("-9", 100))
        assertEquals(4L..99L, VaultStreamServer.parseRange("4-", 100))
        assertEquals(4L..99L, VaultStreamServer.parseRange("4-105", 100))
        assertEquals(0L..0L, VaultStreamServer.parseRange("0-0", 100))
    }

    @Test fun filteredSelectionsExcludeHiddenMedia() {
        val photo = com.vlcxplayer.app.data.local.VaultVideoEntity(
            "a", "a.jpg", 0, 32, 1, 1, "image/jpeg", "a.vlt", null, "folder")
        val video = photo.copy(id = "b", mimeType = "video/mp4")
        val items = listOf(photo, video)
        assertEquals(listOf(photo), items.filter(VaultFilter.PHOTOS::includes))
        assertEquals(listOf(video), items.filter(VaultFilter.VIDEOS::includes))
        assertEquals(items, items.filter(VaultFilter.ALL::includes))
    }

    @Test fun loopbackStreamsRealRangesAndRevokesOldUrls() {
        val key = VaultCrypto.generateRandomAes256Key()
        val file = File.createTempFile("http", ".vlt")
        val data = kotlin.random.Random(47).nextBytes(131079)
        fun request(url: String, range: String, status: Int): ByteArray {
            val connection = java.net.URL(url).openConnection(java.net.Proxy.NO_PROXY) as java.net.HttpURLConnection
            try {
                connection.connectTimeout = 3000
                connection.readTimeout = 3000
                connection.setRequestProperty("Range", "bytes=$range")
                assertEquals(status, connection.responseCode)
                return if (status == 206) connection.inputStream.use { it.readBytes() } else byteArrayOf()
            } finally { connection.disconnect() }
        }
        try {
            VaultCrypto.encryptStreamToFile(data.inputStream(), file, key)
            val url = VaultStreamServer.registerAndGetStreamUrl("item", file, "video/mp4", key)
            assertArrayEquals(data.copyOfRange(15, 65540), request(url, "15-65539", 206))
            assertArrayEquals(data.takeLast(7).toByteArray(), request(url, "-7", 206))
            request(url, "131079-", 416)
            VaultStreamServer.clearRegistrations()
            val next = VaultStreamServer.registerAndGetStreamUrl("item", file, "video/mp4", key)
            request(url, "0-1", 403)
            assertArrayEquals(data, request(next, "0-", 206))
        } finally {
            VaultStreamServer.clearRegistrations()
            file.delete()
        }
    }
}
