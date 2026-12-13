package com.vlcxplayer.app.data.vault

import android.content.Context
import android.util.AtomicFile
import java.io.File
import java.util.UUID

/** Previously-active generations are never overwritten or removed by recovery. */
internal class VaultRecoveryProfiles(context: Context) {
    private val root = File(context.noBackupFilesDir, "vault-recovery-profiles")
    private val selectionFile = File(root, "active")
    private val selection = AtomicFile(selectionFile)

    fun selected(): VaultProfile? {
        if (!selectionFile.exists() && !File(root, "active.bak").exists()) return null
        val id = selection.readFully().decodeToString()
        require(UUID.fromString(id).toString() == id) { "Invalid Vault profile selection" }
        return VaultProfile(id, File(root, id))
    }

    fun stage(): VaultProfile {
        val id = UUID.randomUUID().toString()
        val profile = VaultProfile(id, File(root, id))
        root.mkdirs()
        check(profile.root.mkdir()) { "Cannot prepare a separate Vault" }
        return profile
    }

    fun activate(profile: VaultProfile) {
        check(profile.root.parentFile == root && profile.root.isDirectory)
        val output = selection.startWrite()
        try {
            output.write(profile.id.toByteArray(Charsets.UTF_8))
            selection.finishWrite(output)
        } catch (failure: Exception) {
            selection.failWrite(output)
            throw failure
        }
        // AtomicFile may only log certain I/O failures. Confirm selection rather
        // than claiming success until the newly written pointer reads back.
        check(selected() == profile) { "Recovered Vault selection was not saved" }
    }
}

internal data class VaultProfile(val id: String, val root: File) {
    val database: File get() = File(root, "index.db")
    val media: File get() = File(root, "media")
    val preferences: File get() = File(root, "pin.preferences_pb")
    val backupConfig: File get() = File(root, "backup")
    val keyAlias: String get() = "velo.recovered.$id"
    val attemptsName: String get() = "vault_attempts_$id"
    val trashName: String get() = "vault_bin_$id"
}
