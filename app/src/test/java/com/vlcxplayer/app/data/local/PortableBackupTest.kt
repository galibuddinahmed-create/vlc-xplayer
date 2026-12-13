package com.vlcxplayer.app.data.local

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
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
            PortableBackupCodec.decode(PortableBackupCodec.encode(sample.copy(version = 2)).inputStream())
        }
        assertThrows(IllegalArgumentException::class.java) {
            val invalid = sample.copy(history = listOf(row.copy(position = 500000L)))
            PortableBackupCodec.decode(PortableBackupCodec.encode(invalid).inputStream())
        }
    }
}
