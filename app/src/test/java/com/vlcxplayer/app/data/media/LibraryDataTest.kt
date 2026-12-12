package com.vlcxplayer.app.data.media

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class LibraryDataTest {
    @Test fun resolutionLabelDoesNotDependOnOrientationOrUltrawideSpan() {
        for ((w, h, label) in listOf(
            Triple(1920, 1080, "1080P"), Triple(1080, 1920, "1080P"),
            Triple(2560, 1080, "1080P"), Triple(5120, 1440, "2K"),
            Triple(3840, 2160, "4K"), Triple(2160, 4096, "4K"),
            Triple(1280, 720, "720P"), Triple(854, 480, "480P"),
            Triple(1920, 0, null)
        )) assertEquals(label, resolutionBadgeFor(w, h))
    }

    @Test fun streamValidationSeparatesAddressFromOriginLabel() {
        val input = "https://user:password@example.org:8443/signed/token/manifest.m3u8?access=secret#private"
        val parsed = StreamAddress.parse(" $input ")!!
        assertEquals(input, parsed.url)
        assertEquals("https://example.org:8443", parsed.label)
        assertEquals(parsed.label, parsed.toString())
        assertEquals("rtsp://[2001:db8::10]:8554", StreamAddress.redactedLabel("rtsp://[2001:db8::10]:8554/media"))
        assertEquals("Network stream", StreamAddress.redactedLabel("provider token"))
        for (bad in listOf("example.org", "https:///file.m3u8", "https://", "https://example.org:0",
            "https://example.org:65536", "https://one host/file", "https://example.org/a\nb", "content://storage/item")) {
            assertNull(bad, StreamAddress.parse(bad))
        }
    }

    @Test fun diskCacheDoesNotUseSameUriForDifferentMediaRevisions() {
        val dir = Files.createTempDirectory("velo-thumb-test").toFile()
        try {
            val cache = ThumbnailDiskCache(dir, maxBytes = 100)
            val uri = "content://media/external/video/media/7"
            val first = thumbnailRevision(10, 1, 5)!!
            val second = thumbnailRevision(10, 2, 5)!!
            val bytes = byteArrayOf(1, 2, 3)
            cache.write(uri, first) { it.write(bytes); true }
            assertArrayEquals(bytes, cache.read(uri, first)!!.readBytes())
            assertNull(cache.read(uri, second))
            assertNull(thumbnailRevision(0, 0, 10))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun incompleteWritesLeaveTheOldEntryAndEvictionKeepsDiskBounded() {
        val dir = Files.createTempDirectory("velo-thumb-cache").toFile()
        try {
            val cache = ThumbnailDiskCache(dir, maxBytes = 10)
            val original = ByteArray(7) { 7 }
            cache.write("original", "1") { it.write(original); true }
            cache.write("original", "1") { it.write(ByteArray(8)); false }
            assertArrayEquals(original, cache.read("original", "1")!!.readBytes())
            assertTrue(dir.listFiles()!!.none { it.extension == "tmp" })
            cache.read("original", "1")!!.setLastModified(1L)
            cache.write("next", "1") { it.write(ByteArray(8)); true }
            assertNull(cache.read("original", "1"))
            assertTrue(dir.listFiles()!!.sumOf(File::length) <= 10L)
        } finally {
            dir.deleteRecursively()
        }
    }
}
