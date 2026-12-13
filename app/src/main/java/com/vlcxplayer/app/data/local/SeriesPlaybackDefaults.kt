package com.vlcxplayer.app.data.local

import com.vlcxplayer.app.data.subtitle.MediaFilenameParser
import java.security.MessageDigest
import java.text.Normalizer
import java.util.Base64
import java.util.Locale

@JvmInline
value class SeriesPlaybackKey private constructor(internal val digest: String) {
    companion object {
        fun fromFilename(filename: String): SeriesPlaybackKey? {
            val media = MediaFilenameParser.parse(filename)
            val season = media.season ?: return null
            if (!media.isSeries || media.episode == null || media.airDate != null || media.round != null) return null
            val title = Normalizer.normalize(media.cleanTitle.trim().lowercase(Locale.ROOT), Normalizer.Form.NFKC)
                .replace(Regex("""[^\p{L}\p{N}]+"""), " ").trim()
            if (title.none(Char::isLetter)) return null
            return SeriesPlaybackKey(hash("$title\u0000${media.year ?: ""}\u0000$season"))
        }

        internal fun hash(text: String): String = MessageDigest.getInstance("SHA-256")
            .digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(Locale.ROOT, it.toInt() and 255) }
    }
}

data class SeriesPlaybackDefaults(
    val language: String? = null,
    val subtitleDelayMs: Long? = null,
    val speed: Float? = null,
    val audioTrackName: String? = null
) {
    internal fun encode(now: Long): String = listOf(
        now.toString(),
        language?.takeIf { it.matches(Regex("[a-zA-Z0-9-]{2,12}")) }.orEmpty(),
        subtitleDelayMs?.coerceIn(-120_000L, 120_000L)?.toString().orEmpty(),
        speed?.takeIf { it.isFinite() }?.coerceIn(0.25f, 4f)?.toString().orEmpty(),
        audioTrackName?.trim()?.take(160)?.takeIf(String::isNotEmpty)?.let {
            Base64.getUrlEncoder().withoutPadding().encodeToString(it.toByteArray(Charsets.UTF_8))
        }.orEmpty()
    ).joinToString("|")

    companion object {
        internal fun decode(value: String?): SeriesPlaybackDefaults? {
            val fields = value?.takeIf { it.length <= 1_024 }?.split('|') ?: return null
            if (fields.size != 5 || fields[0].toLongOrNull() == null) return null
            return SeriesPlaybackDefaults(
                fields[1].takeIf { it.matches(Regex("[a-zA-Z0-9-]{2,12}")) },
                fields[2].toLongOrNull()?.coerceIn(-120_000L, 120_000L),
                fields[3].toFloatOrNull()?.takeIf { it.isFinite() }?.coerceIn(0.25f, 4f),
                runCatching { String(Base64.getUrlDecoder().decode(fields[4]), Charsets.UTF_8) }
                    .getOrNull()?.takeIf { it.isNotBlank() && it.length <= 160 }
            )
        }
    }
}
