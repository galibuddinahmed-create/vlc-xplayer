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
class VaultMergeRestoreTest {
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

    @Test fun wrongBackupCodeKeepsCurrentVaultAndBackupBytesUnchanged() = runBlocking {
        assertNull(app.verifyStorage())
        val local = VaultCrypto.generateRandomAes256Key()
        try {
            val current = addLocal(local, UUID.randomUUID().toString(), byteArrayOf(10, 20))
            val localSnapshot = File(current.encryptedFilePath).readBytes()
            val fixture = backup()
            val snapshot = fixture.file.readBytes()
            val backups = VaultBackups(app, app.vaultDao) { null }
            backups.run(local, fixture.folder, VaultArchive.newCode(), recover = true, trashedIds = emptySet())
            assertTrue(backups.message.value.orEmpty().contains("Nothing changed"))
            assertEquals(listOf(current), app.vaultDao.observeAll().first())
            assertArrayEquals(localSnapshot, File(current.encryptedFilePath).readBytes())
            assertArrayEquals(snapshot, fixture.file.readBytes())
        } finally { local.fill(0) }
    }

    @Test fun restoreMergesIntoCurrentVaultAndPreservesConflictingIdAndName() = runBlocking {
        assertNull(app.verifyStorage())
        val local = VaultCrypto.generateRandomAes256Key()
        try {
            val original = addLocal(local, UUID.randomUUID().toString(), byteArrayOf(10, 20))
            val originalFile = File(original.encryptedFilePath)
            val localSnapshot = originalFile.readBytes()
            val fixture = backup(id = original.id)
            val snapshot = fixture.file.readBytes()
            val backups = VaultBackups(app, app.vaultDao) { null }
            repeat(2) { backups.run(local, fixture.folder, fixture.code, recover = true, trashedIds = emptySet()) }
            val merged = app.vaultDao.observeAll().first()
            assertEquals(2, merged.size)
            assertEquals(original, app.vaultDao.getById(original.id))
            assertArrayEquals(localSnapshot, originalFile.readBytes())
            val restored = merged.single { it.id != original.id }
            val restoredFile = File(restored.encryptedFilePath)
            assertEquals(originalFile.parentFile, restoredFile.parentFile)
            assertArrayEquals(fixture.clearBytes, VaultCrypto.decryptBytes(restoredFile, local))
            assertArrayEquals(snapshot, fixture.file.readBytes())
        } finally { local.fill(0) }
    }

    @Test fun sameBytesOnDifferentPhoneDoNotCreateDuplicateRows() = runBlocking {
        assertNull(app.verifyStorage())
        val fixture = backup()
        val local = VaultCrypto.generateRandomAes256Key()
        try {
            val original = addLocal(local, UUID.randomUUID().toString(), fixture.clearBytes)
            val backups = VaultBackups(app, app.vaultDao) { null }
            backups.run(local, fixture.folder, fixture.code, recover = true, trashedIds = emptySet())
            assertNotEquals(original.id, fixture.id)
            assertEquals(listOf(original), app.vaultDao.observeAll().first())
            assertTrue(backups.message.value.orEmpty().contains("1 already present"))
        } finally { local.fill(0) }
    }

    private suspend fun addLocal(key: ByteArray, id: String, source: ByteArray): VaultVideoEntity {
        val directory = File(app.filesDir, "vault").apply { mkdirs() }
        val encrypted = File(directory, "$id.vlt")
        VaultCrypto.encryptStreamToFile(source.inputStream(), encrypted, key)
        return VaultVideoEntity(id, "Video", 1000, source.size.toLong(), 640, 320,
            "video/mp4", encrypted.absolutePath, null, "Test").also { app.vaultDao.insert(it) }
    }

    private fun orphan(): File = File(app.filesDir, "vault").apply { mkdirs() }
        .resolve("orphan.vlt").apply { writeBytes(byteArrayOf(1, 2, 3)) }

    private data class Fixture(val file: File, val code: String, val folder: Uri, val id: String, val clearBytes: ByteArray)

    private fun backup(id: String = UUID.randomUUID().toString()): Fixture {
        val key = VaultCrypto.generateRandomAes256Key()
        val code = VaultArchive.newCode()
        val secret = VaultArchive.parseCode(code)
        val clear = ByteArray(1024) { it.toByte() }
        val source = File(app.cacheDir, "synthetic.vlt")
        val archive = File(app.cacheDir, "backup.velo")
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
