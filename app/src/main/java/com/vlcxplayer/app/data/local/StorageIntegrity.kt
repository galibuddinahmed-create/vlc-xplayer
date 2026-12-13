package com.vlcxplayer.app.data.local

import android.content.Context
import android.util.AtomicFile
import androidx.datastore.core.CorruptionException
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import java.io.File

internal enum class StorageArea { SETTINGS, DATABASE, VAULT }

internal data class StorageFailure(val area: StorageArea, val corruption: Boolean)

internal class PreservePreferencesCorruption(
    private val source: File,
    private val quarantineDir: File,
    private val report: (StorageFailure) -> Unit
) {
    /** Never returns replacement preferences to DataStore. */
    fun preserveAndThrow(ex: CorruptionException): Nothing {
        // Keep the active file at its original path; a missing file could be
        // mistaken for a new install and allow an unrelated Vault key.
        // Keep one private diagnostic copy, never in Android backup or sharing.
        runCatching {
            if (source.isFile && (quarantineDir.isDirectory || quarantineDir.mkdirs())) {
                val copy = File(quarantineDir, "settings-original.preferences_pb")
                if (!copy.isFile) {
                    val destination = AtomicFile(copy)
                    val out = destination.startWrite()
                    try {
                        source.inputStream().use { it.copyTo(out) }
                        destination.finishWrite(out)
                    } catch (failure: Exception) {
                        destination.failWrite(out)
                        throw failure
                    }
                }
            }
        }
        report(StorageFailure(StorageArea.SETTINGS, corruption = true))
        throw ex
    }
}

internal fun Context.storageQuarantineDir(): File = File(noBackupFilesDir, "storage-quarantine")

/** AndroidX's default corruption callback deletes the database and sidecars. Never do that to the Vault index. */
internal class PreserveDatabaseOnCorruption(
    private val report: (StorageFailure) -> Unit
) : SupportSQLiteOpenHelper.Factory {
    override fun create(configuration: SupportSQLiteOpenHelper.Configuration): SupportSQLiteOpenHelper {
        val original = configuration.callback
        val callback = object : SupportSQLiteOpenHelper.Callback(original.version) {
            override fun onConfigure(db: SupportSQLiteDatabase) = original.onConfigure(db)
            override fun onCreate(db: SupportSQLiteDatabase) = original.onCreate(db)
            override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) =
                original.onUpgrade(db, oldVersion, newVersion)
            override fun onDowngrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) =
                original.onDowngrade(db, oldVersion, newVersion)
            override fun onOpen(db: SupportSQLiteDatabase) = original.onOpen(db)
            override fun onCorruption(db: SupportSQLiteDatabase) {
                report(StorageFailure(StorageArea.DATABASE, corruption = true))
                // The live SQLite file, WAL, and SHM are a set. Do not move or remove
                // them, or copy a potentially inconsistent mix from a live connection.
                // Deliberately do not call super or Room's default delegate here.
            }
        }
        return FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(configuration.context)
                .name(configuration.name)
                .callback(callback)
                .noBackupDirectory(configuration.useNoBackupDirectory)
                .allowDataLossOnRecovery(false)
                .build()
        )
    }
}
