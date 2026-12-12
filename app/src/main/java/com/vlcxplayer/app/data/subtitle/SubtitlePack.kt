package com.vlcxplayer.app.data.subtitle

import java.util.zip.GZIPInputStream
import java.util.zip.ZipInputStream

internal object SubtitlePack {
    fun extract(bytes: ByteArray, video: String, language: String): ByteArray {
        if (bytes.size < 2) return bytes
        if (bytes[0] == 31.toByte() && bytes[1] == 139.toByte())
            return GZIPInputStream(bytes.inputStream()).use { SrtParser.readSubtitle(it) }
        if (bytes[0] != 80.toByte() || bytes[1] != 75.toByte()) return bytes

        val target = MediaFilenameParser.parse(video)
        var best: ByteArray? = null
        var high = -1
        var budget = minOf(32L * 1024 * 1024, maxOf(1024L * 1024, bytes.size * 200L)).toInt()
        ZipInputStream(bytes.inputStream()).use { zip ->
            var count = 0
            while (true) {
                val entry = zip.nextEntry ?: break
                require(++count <= 128) { "Too many archive entries" }
                // Charge even non-subtitle data, since nextEntry also inflates skipped entries.
                val data = SrtParser.readSubtitle(zip, minOf(8 * 1024 * 1024, budget))
                budget -= data.size
                val name = entry.name.substringAfterLast('/')
                val ext = name.substringAfterLast('.').lowercase()
                if (data.isEmpty() || ext !in setOf("ass", "ssa", "vtt", "srt")) continue
                val parsed = MediaFilenameParser.parse(name)
                if (target.isSeries && parsed.isSeries &&
                    (parsed.season != target.season || parsed.episode != target.episode)) continue
                val rank = LocalSubtitleMatcher.scoreLocalSubtitle(video, "", name, "", language).first +
                    (if (target.isSeries && parsed.isSeries) 500 else 0) +
                    (if (LocalSubtitleMatcher.matchesLanguageTag(name, language)) 100 else 0) +
                    (if (ext == "srt") 1 else 0)
                if (rank > high) {
                    best = data
                    high = rank
                }
            }
        }
        return checkNotNull(best) { "No matching subtitle in this archive" }
    }
}
