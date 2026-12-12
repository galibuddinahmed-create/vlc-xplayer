package com.vlcxplayer.app.data.subtitle

import java.io.File
import java.io.InputStream
import java.io.FilterInputStream
import java.util.zip.CRC32
import java.util.zip.GZIPInputStream
import java.util.zip.ZipFile

internal object SubtitlePack {
    private const val TEXT_LIMIT = 8 * 1024 * 1024
    private const val ARCHIVE_LIMIT = 32 * 1024 * 1024
    private const val MAX_ENTRIES = 128
    private val formats = setOf("ass", "ssa", "vtt", "srt", "sbv", "sub", "ttml", "dfxp")
    private val generic = Regex("""(?i)^(?:\d+[._ -]+)?(?:subtitles?|[a-z]{2,3}(?:[-_][a-z]{2})?)(?:[._ -]+(?:forced|sdh|cc))?$""")

    /** Inspect the actual response so a provider's archive flag cannot change the plain-file limit. */
    fun readDownload(input: InputStream): ByteArray {
        val buffered = input.buffered()
        buffered.mark(8)
        val header = ByteArray(8)
        var length = 0
        while (length < header.size) {
            val read = buffered.read(header, length, header.size - length)
            if (read < 0) break
            length += read
        }
        buffered.reset()
        val prefix = header.copyOf(length)
        return SrtParser.readSubtitle(buffered, if (isZip(prefix) || isGzip(prefix)) ARCHIVE_LIMIT else TEXT_LIMIT)
    }

    // Separate ZIP member streams allow unreadable members to be discarded without losing the rest of the pack.
    fun extract(
        bytes: ByteArray,
        video: String,
        language: String,
        cacheDir: File? = null,
        accepted: (ByteArray) -> Boolean = { true }
    ): ByteArray {
        if (isGzip(bytes)) {
            val plain = GZIPInputStream(bytes.inputStream()).use { SrtParser.readSubtitle(it, TEXT_LIMIT) }
            require(!isZip(plain)) { "Nested subtitle archives are not supported" }
            return plain
        }
        if (bytes.take(6).map { it.toInt() and 0xff } == listOf(82, 97, 114, 33, 26, 7)) {
            error("RAR subtitle packs are not supported. Choose a ZIP or a single subtitle.")
        }
        if (!isZip(bytes)) return bytes
        require(bytes.size <= ARCHIVE_LIMIT) { "Subtitle archive is too large" }
        val archive = File.createTempFile("subtitle_pack_", ".zip", cacheDir)
        try {
            archive.writeBytes(bytes)
            var remaining = ARCHIVE_LIMIT
            ZipFile(archive).use { zip ->
                require(zip.size() <= MAX_ENTRIES) { "Too many archive entries" }
                val entries = zip.entries().asSequence().mapNotNull { entry ->
                    if (entry.isDirectory || entry.size !in 1L..TEXT_LIMIT.toLong()) return@mapNotNull null
                    val name = entry.name.substringAfterLast('/').substringAfterLast('\\')
                    val rank = rankEntry(video, name, language) ?: return@mapNotNull null
                    entry to rank
                }.sortedByDescending { it.second }.toList()
                for ((entry, _) in entries) {
                    if (remaining <= 0) break
                    val data = runCatching {
                        val allowance = minOf(TEXT_LIMIT, remaining)
                        zip.getInputStream(entry).use { member ->
                            val bounded = object : FilterInputStream(member) {
                                override fun read(b: ByteArray, off: Int, len: Int): Int {
                                    if (remaining <= 0) return -1
                                    val count = super.read(b, off, minOf(len, remaining))
                                    if (count > 0) remaining -= count
                                    return count
                                }
                            }
                            SrtParser.readSubtitle(bounded, allowance)
                        }.also {
                            require(it.size.toLong() == entry.size)
                            require(CRC32().apply { update(it) }.value == entry.crc)
                        }
                    }.getOrNull() ?: continue
                    if (accepted(data)) return data
                }
            }
        } finally {
            archive.delete()
        }
        error("No readable subtitle matching this video was found in the ZIP archive.")
    }

    internal fun rankEntry(video: String, name: String, language: String): Int? {
        val ext = name.substringAfterLast('.', "").lowercase()
        if (ext !in formats) return null
        // Extended formats are accepted by content; score the title independently from its extension.
        val scoreName = name.substringBeforeLast('.') + ".srt"
        val stem = name.substringBeforeLast('.')
        val sameLanguage = LocalSubtitleMatcher.matchesLanguageTag(scoreName, language)
        val localScore = LocalSubtitleMatcher.scoreLocalSubtitle(video, "", scoreName, "", language).first
        if (localScore <= 0) {
            val humanLanguage = stem.trim().lowercase() in
                setOf("english", "spanish", "french", "arabic", "portuguese", "german", "japanese", "korean")
            if (!generic.matches(stem) && !humanLanguage) return null
            return if (sameLanguage) 30 else if (stem.equals("subtitle", true) || stem.equals("subtitles", true)) 10 else 0
        }
        // A release with conflicting identity or a capped local score cannot gain enough bonuses to outrank a generic fallback.
        if (localScore < LocalSubtitleMatcher.AUTO_ATTACH_THRESHOLD) return null
        val modifier = Regex("""(?i)(?:^|[._ -])(?:forced|sdh|cc)(?=$|[._ -])""").containsMatchIn(stem)
        return localScore - (if (modifier) 20 else 0) + (if (sameLanguage) 15 else 0) + (if (ext == "srt") 1 else 0)
    }

    private fun isZip(bytes: ByteArray) = bytes.size >= 4 &&
        bytes[0] == 80.toByte() && bytes[1] == 75.toByte() &&
        ((bytes[2] == 3.toByte() && bytes[3] == 4.toByte()) || (bytes[2] == 5.toByte() && bytes[3] == 6.toByte()))
    private fun isGzip(bytes: ByteArray) = bytes.size >= 2 && bytes[0] == 31.toByte() && bytes[1] == 139.toByte()
}
