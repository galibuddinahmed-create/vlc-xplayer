package com.vlcxplayer.app.data.vault

/** Names are an inventory hint only. Contents still require archive authentication. */
internal object VaultBackupDocuments {
    private val staged = Regex(
        """Velo-[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}\.velo-pending(?:\..+)?""",
        RegexOption.IGNORE_CASE
    )

    enum class Kind { ARCHIVE, STAGED }

    fun classify(name: String): Kind? = when {
        staged.matches(name) -> Kind.STAGED
        name.endsWith(".velo", true) || name.contains(".velo.", true) -> Kind.ARCHIVE
        else -> null
    }

    fun needsExistingCode(kind: Kind, sizeBytes: Long?): Boolean =
        kind != Kind.STAGED || sizeBytes != 0L

    fun canSkipTruncation(kind: Kind, metadataAuthenticated: Boolean): Boolean =
        metadataAuthenticated || kind == Kind.STAGED
}
