package com.vlcxplayer.app.data.local

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertNotNull
import org.junit.Test

class PortableBackupTest {
    private val settings = PortableSettings.from(AppSettings(
        openSubtitlesApiKey = "provider-secret", subDlApiKey = "other-secret",
        vaultPinHash = "pin-secret", vaultWrappedMasterKey = "vault-secret",
        localSubtitleFolderUri = "content://private/folder"
    ))
    private val row = PortablePlayback(PortableMediaKey("Episode 10.mp4", 200L), 45000L, 120000L,
        -600L, 200L, 1.25f, 1750000L, false, true)
    private val sample = PortableBackup(settings = settings, history = listOf(row))

    @Test fun roundTripDoesNotExportSecretsOrUris() {
        val payload = PortableBackupCodec.encode(sample)
        val text = payload.toString(Charsets.UTF_8)
        assertFalse(text.contains("secret"))
        assertFalse(text.contains("content://"))
        assertEquals(sample, PortableBackupCodec.decode(payload.inputStream()))
    }

    @Test fun readsV1AndFullV2AndNeverAcceptsInvalidStreamSchemes() {
        val v1 = sample.copy(version = 1)
        assertEquals(v1, PortableBackupCodec.decode(PortableBackupCodec.encode(v1).inputStream()))
        val validStream = StreamHistoryEntity("https://example.invalid/watch?token=test", "ignored title", 42L)
        val full = sample.copy(extras = PortableExtras("owner-key", "subdl-key",
            "content://provider/tree/subs", listOf(validStream)))
        val extras = assertNotNullAndGet(PortableBackupCodec.decode(PortableBackupCodec.encode(full).inputStream()).extras)
        assertEquals("owner-key", extras.openSubtitlesKey)
        assertEquals("content://provider/tree/subs", extras.subtitleFolderUri)
        assertEquals(validStream.url, extras.streams.single().url)
        assertEquals("https://example.invalid", extras.streams.single().title)
        assertFalse(extras.toString().contains("owner-key"))
        val unsafe = sample.copy(extras = PortableExtras(streams =
            listOf(validStream.copy(url = "file:///private/data"))))
        assertThrows(IllegalArgumentException::class.java) {
            PortableBackupCodec.decode(PortableBackupCodec.encode(unsafe).inputStream())
        }
    }

    private fun <T : Any> assertNotNullAndGet(value: T?): T {
        assertNotNull(value)
        return requireNotNull(value)
    }

    @Test fun rejectsDuplicateMediaAndExcessiveFileSize() {
        assertThrows(IllegalArgumentException::class.java) {
            PortableBackupCodec.decode(PortableBackupCodec.encode(sample.copy(history = listOf(row, row))).inputStream())
        }
        assertThrows(IllegalArgumentException::class.java) {
            PortableBackupCodec.decode(ByteArray(2 * 1024 * 1024 + 1).inputStream())
        }
    }

    @Test fun rejectsUnsupportedVersionsAndInvalidPosition() {
        assertThrows(IllegalArgumentException::class.java) {
            PortableBackupCodec.decode(PortableBackupCodec.encode(sample.copy(version = 3)).inputStream())
        }
        assertThrows(IllegalArgumentException::class.java) {
            val invalid = sample.copy(history = listOf(row.copy(position = 500000L)))
            PortableBackupCodec.decode(PortableBackupCodec.encode(invalid).inputStream())
        }
    }
}
