package com.vlcxplayer.app.data.vault

import java.util.Locale

internal object VaultMediaType {
    private val concrete = Regex("(image|video)/[a-z0-9.+_-]+")
    private val extensions = mapOf(
        "jpg" to "image/jpeg", "jpeg" to "image/jpeg", "jpe" to "image/jpeg",
        "png" to "image/png", "webp" to "image/webp", "gif" to "image/gif",
        "heic" to "image/heic", "heif" to "image/heif", "avif" to "image/avif",
        "bmp" to "image/bmp", "tif" to "image/tiff", "tiff" to "image/tiff",
        "mp4" to "video/mp4", "m4v" to "video/mp4", "mkv" to "video/x-matroska",
        "webm" to "video/webm", "mov" to "video/quicktime", "avi" to "video/x-msvideo",
        "3gp" to "video/3gpp", "3g2" to "video/3gpp2", "ts" to "video/mp2t",
        "m2ts" to "video/mp2t", "mts" to "video/mp2t", "mpeg" to "video/mpeg",
        "mpg" to "video/mpeg", "wmv" to "video/x-ms-wmv", "flv" to "video/x-flv",
        "ogv" to "video/ogg"
    )

    fun concreteType(value: String?): String? =
        value?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT)?.takeIf(concrete::matches)
            ?.takeIf { it != "image/octet-stream" && it != "video/octet-stream" }

    fun resolve(name: String?, provider: String?, hint: String? = null): String? =
        concreteType(provider)
            ?: extensions[name?.substringAfterLast('.', "")?.lowercase(Locale.ROOT)]
            ?: concreteType(hint)
}
