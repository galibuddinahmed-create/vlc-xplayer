package com.vlcxplayer.app.data.vault

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import androidx.datastore.preferences.preferencesDataStoreFile
import com.vlcxplayer.app.XPlayerApplication
import com.vlcxplayer.app.data.local.AppDatabase
import com.vlcxplayer.app.data.local.PlaybackStateEntity
import com.vlcxplayer.app.data.local.VaultVideoEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode
import org.robolectric.shadows.ShadowContentResolver
import java.io.File
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE, application = XPlayerApplication::class)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class SameDeviceVaultRecoveryTest {
    private val app: XPlayerApplication get() = RuntimeEnvironment.getApplication() as XPlayerApplication

    @Test fun loneOldCiphertextDoesNotBlockPublicLibraryAndCannotCreateNewKey() = runBlocking {
        val oldFile = orphan()
        val oldIndex = app.getDatabasePath(AppDatabase.DATABASE_NAME)
        assertFalse(oldIndex.exists())

        assertNull(app.verifyStorage())
        assertTrue(app.vaultRecoveryRequired.value)
        assertTrue(app.usingSeparatePublicStorage)
        assertTrue(app.vaultDao.observeAll().first().isEmpty())
        assertFalse(app.vaultRepository.setupNewPin("1234"))
        assertFalse(app.vaultRepository.verifyAndUnlock("1234"))
        val dao = app.database.playbackStateDao()
        dao.upsert(PlaybackStateEntity("content://public/movie", "Public movie", positionMs = 1000, durationMs = 10_000))
        assertNotNull(dao.getState("content://public/movie"))
        assertFalse(oldIndex.exists())
        assertArrayEquals(byteArrayOf(1, 2, 3), oldFile.readBytes())
    }

    @Test fun corruptPreferencesAndRoomIndexUseIndependentPublicStores() = runBlocking {
        val prefs = app.preferencesDataStoreFile("xplayer_prefs")
        val db = app.getDatabasePath(AppDatabase.DATABASE_NAME)
        prefs.parentFile!!.mkdirs()
        db.parentFile!!.mkdirs()
        val privatePrefs = byteArrayOf(0x80.toByte())
        val privateIndex = ByteArray(4096) { 86 }
        prefs.writeBytes(privatePrefs)
        db.writeBytes(privateIndex)
        val oldFile = orphan()

        assertNull(app.verifyStorage())
        assertTrue(app.vaultRecoveryRequired.value)
        assertTrue(app.usingSeparatePublicStorage)
        app.preferences.setSortOrder(com.vlcxplayer.app.data.local.SortOrder.NAME_ASC)
        assertEquals(com.vlcxplayer.app.data.local.SortOrder.NAME_ASC, app.preferences.verifyStorage().sortOrder)
        app.database.playbackStateDao().upsert(PlaybackStateEntity("content://public/video", "Public"))
        assertArrayEquals(privatePrefs, prefs.readBytes())
        assertArrayEquals(privateIndex, db.readBytes())
        assertArrayEquals(byteArrayOf(1, 2, 3), oldFile.readBytes())
    }

    @Test fun wrongBackupCodeLeavesNoPublishedProfileAndPreservesAllOriginalBytes() = runBlocking {
        val oldFile = orphan()
        assertNull(app.verifyStorage())
        val fixture = backup()
        val snapshot = fixture.file.readBytes()
        assertNull(app.recoverVaultOnDevice(fixture.folder, "2468", VaultArchive.newCode()))
        val profiles = VaultRecoveryProfiles(app)
        assertNull(profiles.selected())
        assertTrue(app.vaultRecoveryRequired.value)
        val root = File(app.noBackupFilesDir, "vault-recovery-profiles")
        assertTrue(root.list().orEmpty().isEmpty())
        assertArrayEquals(snapshot, fixture.file.readBytes())
        assertArrayEquals(byteArrayOf(1, 2, 3), oldFile.readBytes())
    }

    @Test fun authenticatedTreeRestoresIntoPrivateNewDatabaseAndPointerIsSeparate() = runBlocking {
        val oldFile = orphan()
        val fixture = backup()
        val snapshot = fixture.file.readBytes()
        val profiles = VaultRecoveryProfiles(app)
        val earlier = profiles.stage()
        val oldState = File(earlier.root, "preserved").apply { writeText("older profile") }
        profiles.activate(earlier)
        val profile = profiles.stage()
        val db = AppDatabase.build(app, profile.database.absolutePath) { error("Unexpected corruption") }
        val local = VaultCrypto.generateRandomAes256Key()
        val secret = VaultArchive.parseCode(fixture.code)
        try {
            assertEquals(1 to 0, VaultBackups(app, db.vaultDao(), profile) { null }
                .restoreIntoFreshProfile(fixture.folder, local, secret))
            assertEquals(earlier, profiles.selected())
            val restored = requireNotNull(db.vaultDao().getById(fixture.id))
            val recoveredMedia = File(restored.encryptedFilePath)
            assertEquals(profile.media.canonicalFile, recoveredMedia.parentFile?.canonicalFile)
            assertArrayEquals(fixture.clearBytes, VaultCrypto.decryptBytes(recoveredMedia, local))
            profiles.activate(profile)
            assertEquals(profile, VaultRecoveryProfiles(app).selected())
            assertEquals("older profile", oldState.readText())
            assertArrayEquals(snapshot, fixture.file.readBytes())
            assertArrayEquals(byteArrayOf(1, 2, 3), oldFile.readBytes())
        } finally {
            secret.fill(0)
            local.fill(0)
            db.close()
        }
    }

    private fun orphan(): File = File(app.filesDir, "vault").apply { mkdirs() }
        .resolve("orphan.vlt").apply { writeBytes(byteArrayOf(1, 2, 3)) }

    private data class Fixture(val file: File, val code: String, val folder: Uri, val id: String, val clearBytes: ByteArray)

    private fun backup(): Fixture {
        val key = VaultCrypto.generateRandomAes256Key()
        val code = VaultArchive.newCode()
        val secret = VaultArchive.parseCode(code)
        val clear = ByteArray(1024) { it.toByte() }
        val source = File(app.cacheDir, "synthetic.vlt")
        val archive = File(app.cacheDir, "backup.velo")
        val id = UUID.randomUUID().toString()
        try {
            VaultCrypto.encryptStreamToFile(clear.inputStream(), source, key)
            val item = VaultVideoEntity(id, "Video", 1000, clear.size.toLong(), 640, 320,
                "video/mp4", source.absolutePath, null, "Test")
            archive.outputStream().use { VaultArchive.write(item, key, secret, it) }
        } finally {
            source.delete()
            key.fill(0)
            secret.fill(0)
        }
        val authority = "test.velo.archive"
        ShadowContentResolver.registerProviderInternal(authority, object : ContentProvider() {
            override fun onCreate(): Boolean = true
            override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
                check(mode == "r")
                return ParcelFileDescriptor.open(archive, ParcelFileDescriptor.MODE_READ_ONLY)
            }
            override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
                selectionArgs: Array<out String>?, sortOrder: String?): Cursor =
                MatrixCursor(arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME))
                    .apply { addRow(arrayOf("backup", "backup.velo")) }
            override fun getType(uri: Uri): String? = "application/octet-stream"
            override fun insert(uri: Uri, values: ContentValues?): Uri? = error("read only")
            override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = error("read only")
            override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = error("read only")
        })
        val folder = Uri.parse("content://$authority/tree/folder")
        val doc = DocumentsContract.buildDocumentUriUsingTree(folder, "backup")
        // Robolectric's ContentResolver only simulates ParcelFileDescriptor-backed
        // content streams when this supplier is registered. Each open is independent.
        shadowOf(app.contentResolver).registerInputStreamSupplier(doc) { archive.inputStream() }
        return Fixture(archive, code, folder, id, clear)
    }
}
