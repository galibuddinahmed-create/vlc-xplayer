package com.vlcxplayer.app.data.vault

import com.vlcxplayer.app.data.local.VaultDao
import com.vlcxplayer.app.data.local.VaultVideoEntity
import kotlinx.coroutines.flow.flowOf

/** Vault-only fail-closed state; never routes operations to the public replacement store. */
internal object DisabledVaultDao : VaultDao {
    override fun observeAll() = flowOf(emptyList<VaultVideoEntity>())
    override suspend fun getById(id: String): VaultVideoEntity? = null
    override suspend fun insert(video: VaultVideoEntity): Unit = error("Vault is locked for recovery")
    override suspend fun deleteByIds(ids: List<String>): Unit = error("Vault is locked for recovery")
}
