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

    private fun wildcardKind(value: String?): String? =
        value?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT)?.takeIf { it == "image/*" || it == "video/*" }

    fun resolve(name: String?, provider: String?, hint: String? = null): String? {
        val wildcard = wildcardKind(provider)
        return concreteType(provider)
            ?: extensions[name?.substringAfterLast('.', "")?.lowercase(Locale.ROOT)]
                ?.takeIf { wildcard == null || it.substringBefore('/') == wildcard.substringBefore('/') }
            ?: concreteType(hint)?.takeIf { wildcard == null || it.substringBefore('/') == wildcard.substringBefore('/') }
    }

    /** Older versions could store a wildcard with no useful filename; retain its authentic media kind in archives. */
    fun forArchive(name: String?, value: String?): String? = resolve(name, value) ?: wildcardKind(value)

    fun sniffLegacy(value: String?, bytes: ByteArray): String? {
        val kind = wildcardKind(value)?.substringBefore('/') ?: return null
        fun isAt(offset: Int, ascii: String): Boolean = ascii.indices.all { i ->
            bytes.getOrNull(offset + i)?.toInt() == ascii[i].code
        }
        fun starts(vararg prefix: Int): Boolean = prefix.indices.all { i ->
            bytes.getOrNull(i)?.toInt()?.and(0xff) == prefix[i]
        }
        return when (kind) {
            "image" -> when {
                starts(0xff, 0xd8, 0xff) -> "image/jpeg"
                starts(0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a) -> "image/png"
                isAt(0, "GIF87a") || isAt(0, "GIF89a") -> "image/gif"
                isAt(0, "RIFF") && isAt(8, "WEBP") -> "image/webp"
                isAt(0, "BM") -> "image/bmp"
                starts(0x49, 0x49, 0x2a, 0) || starts(0x4d, 0x4d, 0, 0x2a) -> "image/tiff"
                isAt(4, "ftyp") && (isAt(8, "avif") || isAt(8, "avis")) -> "image/avif"
                isAt(4, "ftyp") && listOf("heic", "heix", "hevc", "hevx", "mif1", "msf1").any { isAt(8, it) } -> "image/heif"
                else -> null
            }
            "video" -> when {
                isAt(0, "RIFF") && isAt(8, "AVI ") -> "video/x-msvideo"
                isAt(0, "FLV") -> "video/x-flv"
                isAt(0, "OggS") && bytes.toString(Charsets.ISO_8859_1).contains("theora") -> "video/ogg"
                starts(0x1a, 0x45, 0xdf, 0xa3) && bytes.toString(Charsets.ISO_8859_1).contains("webm") -> "video/webm"
                starts(0x1a, 0x45, 0xdf, 0xa3) && bytes.toString(Charsets.ISO_8859_1).contains("matroska") -> "video/x-matroska"
                isAt(4, "ftyp") && isAt(8, "qt  ") -> "video/quicktime"
                isAt(4, "ftyp") && isAt(8, "3gp") -> "video/3gpp"
                isAt(4, "ftyp") && isAt(8, "3g2") -> "video/3gpp2"
                isAt(4, "ftyp") && listOf("isom", "iso2", "mp41", "mp42", "M4V ", "avc1", "dash").any { isAt(8, it) } -> "video/mp4"
                starts(0, 0, 1, 0xba) || starts(0, 0, 1, 0xb3) -> "video/mpeg"
                bytes.size > 376 && bytes[0] == 0x47.toByte() && bytes[188] == 0x47.toByte() &&
                    bytes[376] == 0x47.toByte() -> "video/mp2t"
                else -> null
            }
            else -> null
        }
    }
}
