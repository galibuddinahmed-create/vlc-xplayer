package com.vlcxplayer.app.data.subtitle

import java.io.File
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets

data class SubtitleCue(
    val index: Int,
    val startMs: Long,
    val endMs: Long,
    val text: String
)

object SrtParser {

    // All patterns precompiled & Android ICU-safe (all literal braces escaped)
    private val timeRangeRegex = Regex(
        """^\s*(?:(\d{1,3}):)?([0-5]\d):([0-5]\d)[,.](\d{1,3})\s*-->\s*(?:(\d{1,3}):)?([0-5]\d):([0-5]\d)[,.](\d{1,3})(?=\s|$)"""
    )
    private val blockSplitRegex = Regex("""\n(?:[ \t]*\n)+""")
    private val htmlTagRegex = Regex("""(?i)</?(?:i|u|b|s|font|c|v|ruby|rt|lang)(?:[.\s][^>]*)?>""")
    private val assOverrideTagRegex = Regex("""\{\\[^\}]+\}""")

    // Bound downloads and decompressed entries before decoding into strings.
    internal fun readSubtitle(input: java.io.InputStream, limit: Int = 8 * 1024 * 1024): ByteArray {
        val output = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            require(count <= limit - output.size()) { "Subtitle is too large" }
            output.write(buffer, 0, count)
        }
        return output.toByteArray()
    }

    fun decodeBytesToUtf8(bytes: ByteArray, language: String = "eng"): String {
        if (bytes.isEmpty()) return ""
        if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) {
            return String(bytes, 3, bytes.size - 3, StandardCharsets.UTF_8)
        }
        if (bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) {
            return String(bytes, 2, bytes.size - 2, StandardCharsets.UTF_16LE)
        }
        if (bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) {
            return String(bytes, 2, bytes.size - 2, StandardCharsets.UTF_16BE)
        }

        if (bytes.size >= 8 && bytes.size % 2 == 0) {
            val pairs = minOf(bytes.size / 2, 256)
            val even = (0 until pairs).count { bytes[2 * it].toInt() == 0 }
            val odd = (0 until pairs).count { bytes[2 * it + 1].toInt() == 0 }
            if (odd > pairs / 4 && even < odd / 2) return String(bytes, Charsets.UTF_16LE)
            if (even > pairs / 4 && odd < even / 2) return String(bytes, Charsets.UTF_16BE)
        }
        val utf8 = runCatching { Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString() }
        if (utf8.isSuccess) return utf8.getOrThrow()
        val legacy = when (language.lowercase()) {
            "ara", "ar" -> "windows-1256"
            "rus", "ru" -> "windows-1251"
            "gre", "ell", "el" -> "windows-1253"
            "jpn", "ja" -> "Shift_JIS"
            "chi", "zho", "zh" -> "GBK"
            "tur", "tr" -> "windows-1254"
            else -> "windows-1252"
        }
        return String(bytes, Charset.forName(legacy))
    }

    fun parse(file: File): List<SubtitleCue> {
        if (!file.exists()) return emptyList()
        return runCatching {
            val text = decodeBytesToUtf8(file.readBytes())
            parseText(text)
        }.getOrDefault(emptyList())
    }

    fun parseText(raw: String): List<SubtitleCue> {
        if (raw.isBlank()) return emptyList()
        val normalized = raw
            .replace("\r\n", "\n")
            .replace("\r", "\n")
            .removePrefix("\uFEFF")

        val blocks = normalized.split(blockSplitRegex)
        val cues = mutableListOf<SubtitleCue>()
        var idx = 1

        for (block in blocks) {
            val lines = block.lines().map { it.trimEnd() }.filter { it.isNotBlank() }
            if (lines.isEmpty()) continue

            var timeLineIndex = -1
            var startMs = -1L
            var endMs = -1L

            for (i in lines.indices) {
                val m = timeRangeRegex.find(lines[i])
                if (m != null) {
                    startMs = toMillis(m.groupValues[1], m.groupValues[2], m.groupValues[3], m.groupValues[4])
                    endMs = toMillis(m.groupValues[5], m.groupValues[6], m.groupValues[7], m.groupValues[8])
                    timeLineIndex = i
                    break
                }
            }

            if (timeLineIndex >= 0 && startMs >= 0 && endMs > startMs) {
                val body = lines.drop(timeLineIndex + 1)
                    .joinToString("\n")
                    .replace(htmlTagRegex, "")
                    .replace(assOverrideTagRegex, "")
                    .trim()
                if (body.isNotBlank()) {
                    require(cues.size < 50000) { "Too many subtitle cues" }
                    cues.add(SubtitleCue(idx++, startMs, endMs, body))
                }
            }
        }
        return cues.sortedBy { it.startMs }
    }

    fun writeCalibratedSrt(
        cues: List<SubtitleCue>,
        offsetMs: Long,
        fpsScale: Double = 1.0,
        outputFile: File
    ): File {
        require(fpsScale.isFinite() && fpsScale > 0.0)
        outputFile.parentFile?.mkdirs()
        val sb = StringBuilder()
        var outIdx = 1
        for (cue in cues) {
            val newStart = (cue.startMs * fpsScale + offsetMs).toLong().coerceAtLeast(0L)
            val newEnd = (cue.endMs * fpsScale + offsetMs).toLong()
            if (newEnd <= newStart) continue
            sb.append(outIdx++).append('\n')
            sb.append(formatSrtTime(newStart)).append(" --> ").append(formatSrtTime(newEnd)).append('\n')
            sb.append(cue.text).append("\n\n")
        }
        require(outIdx > 1) { "No subtitles remain after timing adjustment" }
        outputFile.writeText(sb.toString(), StandardCharsets.UTF_8)
        return outputFile
    }

    fun formatSrtTime(ms: Long): String {
        val safe = ms.coerceAtLeast(0L)
        val hours = safe / 3_600_000L
        val minutes = (safe % 3_600_000L) / 60_000L
        val seconds = (safe % 60_000L) / 1_000L
        val millis = safe % 1_000L
        return String.format(java.util.Locale.ROOT, "%02d:%02d:%02d,%03d", hours, minutes, seconds, millis)
    }

    private fun toMillis(h: String, m: String, s: String, msStr: String): Long {
        val hours = h.toLongOrNull() ?: 0L
        val mins = m.toLongOrNull() ?: 0L
        val secs = s.toLongOrNull() ?: 0L
        val ms = when (msStr.length) {
            1 -> (msStr.toLongOrNull() ?: 0L) * 100L
            2 -> (msStr.toLongOrNull() ?: 0L) * 10L
            else -> msStr.take(3).toLongOrNull() ?: 0L
        }
        return hours * 3_600_000L + mins * 60_000L + secs * 1_000L + ms
    }

}
