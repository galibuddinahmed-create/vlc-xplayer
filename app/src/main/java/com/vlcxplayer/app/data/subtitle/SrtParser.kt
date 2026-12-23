package com.vlcxplayer.app.data.subtitle

import java.io.File
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import java.util.Locale

data class SubtitleCue(
    val index: Int,
    val startMs: Long,
    val endMs: Long,
    val text: String,
    internal val originalText: String? = null,
    internal val timingSettings: String = ""
)

object SrtParser {

    private const val timestamp = """(?:(\d{1,3}):)?(\d{1,3}):([0-5]\d)[,.](\d{1,9})"""
    private val timeRangeRegex = Regex("""^\s*$timestamp\s*-->\s*$timestamp(?=\s|$)(.*)$""")
    private val assTimestampRegex = Regex("""^\s*$timestamp\s*$""")
    private val arrowLine = Regex("""^\s*[0-9][0-9:.,]*\s*-->""")
    private val blockSplitRegex = Regex("""\n(?:[ \t]*\n)+""")
    private val htmlTagRegex = Regex("""(?i)</?(?:i|u|b|s|font|c|v|ruby|rt|lang)(?:[.\s][^>]*)?>""")
    private val assOverrideTagRegex = Regex("""\{\\[^\}]+\}""")
    private val entitiesRegex = Regex("""&(?:amp|lt|gt|quot|apos|nbsp|#\d{1,7}|#x[0-9a-fA-F]{1,6});""")
    private val srtPositionRegex = Regex("""^\s+X1:\d+\s+X2:\d+\s+Y1:\d+\s+Y2:\d+\s*$""", RegexOption.IGNORE_CASE)
    private val assDrawingRegex = Regex("""\\p[1-9]""")
    private val defaultAssFields = listOf("layer", "start", "end", "style", "name", "marginl", "marginr", "marginv", "effect", "text")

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
        val languageKey = OnlineSubtitleSupport.languageKey(language).substringBefore('-')
        return when (languageKey) {
            "ar", "fa" -> decodeLegacy(bytes, "windows-1256")
            "ru", "uk", "bg", "be", "mk" -> decodeLegacy(bytes, "windows-1251")
            "pl", "cs", "sk", "hu", "ro", "hr", "sr", "sl" -> decodeLegacy(bytes, "windows-1250")
            "he" -> decodeLegacy(bytes, "windows-1255")
            "vi" -> decodeLegacy(bytes, "windows-1258")
            "th" -> decodeLegacy(bytes, "windows-874")
            "lt", "lv", "et" -> decodeLegacy(bytes, "windows-1257")
            "el" -> decodeLegacy(bytes, "windows-1253")
            "ja" -> decodeLegacy(bytes, "Shift_JIS")
            "ko" -> decodeLegacy(bytes, "x-windows-949", "EUC-KR")
            "zh" -> decodeChinese(bytes)
            "tr" -> decodeLegacy(bytes, "windows-1254")
            else -> decodeLegacy(bytes, "windows-1252")
        }
    }

    private fun decodeLegacy(bytes: ByteArray, primary: String, fallback: String = primary): String {
        var last: String? = null
        for (name in listOf(primary, fallback).distinct()) {
            val charset = runCatching { Charset.forName(name) }.getOrNull() ?: continue
            val decoded = String(bytes, charset)
            last = decoded
            if ('\uFFFD' !in decoded) return decoded
        }
        return last ?: String(bytes, charsetOrUtf8(fallback))
    }

    private fun decodeChinese(bytes: ByteArray): String {
        val gbk = runCatching { String(bytes, Charset.forName("GBK")) }.getOrNull()
        val big5 = runCatching { String(bytes, Charset.forName("Big5")) }.getOrNull()
        return when {
            gbk == null -> big5 ?: String(bytes, Charsets.UTF_8)
            big5 == null -> gbk
            legacyDecodeScore(big5) > legacyDecodeScore(gbk) -> big5
            else -> gbk
        }
    }

    private fun legacyDecodeScore(text: String): Int {
        var score = 0
        for (ch in text) {
            val code = ch.code
            score += when {
                code == 0xFFFD -> -30
                code < 0x20 && ch != '\n' && ch != '\r' && ch != '\t' -> -10
                code in 0x80..0x9F -> -6
                code in 0xE000..0xF8FF -> -12
                code in 0x4E00..0x9FFF -> 4
                code in 0x3400..0x4DBF -> 2
                code in 0x3000..0x303F || code in 0xFF00..0xFFEF -> 3
                code in 0x3040..0x30FF || code in 0xAC00..0xD7AF -> 2
                code in 0x20..0x7E -> 1
                else -> 0
            }
        }
        return score
    }

    private fun charsetOrUtf8(name: String): Charset =
        runCatching { Charset.forName(name) }.getOrDefault(Charsets.UTF_8)

    private fun readText(file: File, language: String = "eng"): String {
        // Styled files may embed fonts. Keep the larger limit local to ASS/SSA parsing.
        val limit = if (file.extension.equals("ass", true) || file.extension.equals("ssa", true))
            32 * 1024 * 1024 else 8 * 1024 * 1024
        return file.inputStream().use { decodeBytesToUtf8(readSubtitle(it, limit), language) }
    }
    private fun normalize(raw: String): String = raw.removePrefix("\uFEFF")
        .replace("\r\n", "\n").replace("\r", "\n")

    fun parse(file: File, language: String = "eng"): List<SubtitleCue> =
        runCatching { parseText(readText(file, language)) }.getOrDefault(emptyList())

    fun canRewriteAsSrt(file: File): Boolean = file.extension.equals("srt", ignoreCase = true)

    /** Do not replace an attached subtitle when the original cannot be safely represented as SRT. */
    fun parseForRewrite(file: File, language: String = "eng"): List<SubtitleCue> {
        require(canRewriteAsSrt(file)) { "Only SRT files can be baked without changing their format. Use playback delay instead." }
        val text = normalize(readText(file, language))
        require(!isWebVtt(text) && !isAss(text)) { "This file is not SRT. Use playback delay instead." }
        return parseSrt(text, strict = true).also {
            require(it.isNotEmpty()) { "No valid SRT cues to bake. The current subtitle was kept." }
        }
    }

    fun parseText(raw: String): List<SubtitleCue> {
        val text = normalize(raw)
        return when {
            isWebVtt(text) -> parseVtt(text)
            isAss(text) -> parseAss(text)
            else -> parseSrt(text)
        }.sortedBy { it.startMs }
    }

    private fun isWebVtt(text: String) = text.lineSequence().firstOrNull { it.isNotBlank() }
        ?.trimStart()?.let { it == "WEBVTT" || it.startsWith("WEBVTT ") || it.startsWith("WEBVTT\t") } == true
    private fun isAss(text: String) = text.lineSequence().any {
        val line = it.trim()
        line.equals("[Script Info]", true) || line.equals("[Events]", true) ||
            (line.startsWith("Dialogue:", true) && assTimestampRegex.matches(
                line.substringAfter(':').split(',', limit = 3).getOrNull(1).orEmpty()
            ))
    }

    private data class Timing(val start: Long, val end: Long, val settings: String)
    private fun timing(line: String): Timing? {
        val match = timeRangeRegex.matchEntire(line) ?: return null
        val start = toMillis(match.groupValues[1], match.groupValues[2], match.groupValues[3], match.groupValues[4]) ?: return null
        val end = toMillis(match.groupValues[5], match.groupValues[6], match.groupValues[7], match.groupValues[8]) ?: return null
        return if (end > start) Timing(start, end, match.groupValues[9]) else null
    }

    private fun parseSrt(text: String, strict: Boolean = false): List<SubtitleCue> {
        val cues = mutableListOf<SubtitleCue>()
        var current: Timing? = null
        var currentIndex: Long? = null
        val body = mutableListOf<String>()
        fun flush() {
            current?.let { t ->
                val raw = body.joinToString("\n").trim('\n', '\r')
                if (strict) {
                    require(raw.isNotBlank()) { "A subtitle cue has no text. The current subtitle was kept." }
                    require(t.settings.isBlank() || srtPositionRegex.matches(t.settings)) {
                        "This SRT contains unsupported timing settings. The current subtitle was kept."
                    }
                }
                addCue(cues, t, raw, displayRaw = raw.replace("\\N", "\n"))
            }
            body.clear()
        }
        for (line in text.lineSequence()) {
            val next = timing(line)
            if (next != null || arrowLine.containsMatchIn(line)) {
                if (strict) require(next != null) { "Some SRT timestamps could not be read. The current subtitle was kept." }
                val tailIndex = body.lastOrNull()?.trim()?.toLongOrNull()
                val hasDialogueBefore = body.dropLast(1).any { it.isNotBlank() }
                val separatedByBlank = body.size >= 2 && body[body.lastIndex - 1].isBlank()
                val isIndex = tailIndex != null && (
                    current == null ||
                        (hasDialogueBefore && (separatedByBlank || currentIndex?.let { it + 1 == tailIndex } == true))
                    )
                if (tailIndex != null && isIndex) {
                    body.removeAt(body.lastIndex)
                    currentIndex = tailIndex
                } else {
                    currentIndex = null
                }
                flush()
                current = next
            } else {
                body.add(line)
            }
        }
        flush()
        return cues
    }

    private fun parseVtt(text: String): List<SubtitleCue> {
        val cues = mutableListOf<SubtitleCue>()
        for (block in text.split(blockSplitRegex)) {
            val lines = block.lines().dropWhile { it.isBlank() }
            val first = lines.firstOrNull()?.trim() ?: continue
            if (first == "NOTE" || first.startsWith("NOTE ") || first.startsWith("NOTE\t") ||
                first == "STYLE" || first == "REGION") continue
            val i = if (timing(first) != null) 0 else 1
            val t = lines.getOrNull(i)?.let(::timing) ?: continue
            addCue(cues, t.copy(settings = ""), lines.drop(i + 1).joinToString("\n"))
        }
        return cues
    }

    private fun parseAss(text: String): List<SubtitleCue> {
        val cues = mutableListOf<SubtitleCue>()
        val hasExplicitEvents = text.lineSequence().any { it.trim().equals("[Events]", true) }
        var inEvents = !hasExplicitEvents
        var fields = defaultAssFields
        fun assTime(value: String): Long? {
            val m = assTimestampRegex.matchEntire(value) ?: return null
            return toMillis(m.groupValues[1], m.groupValues[2], m.groupValues[3], m.groupValues[4])
        }
        for (raw in text.lineSequence()) {
            val line = raw.trim()
            if (line.startsWith("[")) {
                inEvents = !hasExplicitEvents || line.equals("[Events]", true)
                continue
            }
            if (!inEvents) continue
            if (line.startsWith("Format:", true)) {
                val format = line.substringAfter(':').split(',', limit = 31)
                    .map { it.trim().lowercase(java.util.Locale.ROOT) }
                if (format.size in 3..30 && listOf("start", "end", "text").all { it in format }) fields = format
            } else if (line.startsWith("Dialogue:", true)) {
                val textIndex = fields.indexOf("text")
                if (textIndex < 0 || fields.size !in 3..30) continue
                // Read non-text columns from both ends so commas inside Text survive.
                val payload = line.substringAfter(':')
                val values = MutableList(fields.size) { "" }
                var left = 0
                var right = payload.length
                var malformed = false
                for (i in 0 until textIndex) {
                    val comma = payload.indexOf(',', left)
                    if (comma < 0 || comma >= right) { malformed = true; break }
                    values[i] = payload.substring(left, comma)
                    left = comma + 1
                }
                if (malformed) continue
                for (i in fields.lastIndex downTo textIndex + 1) {
                    val comma = payload.lastIndexOf(',', right - 1)
                    if (comma < left) { malformed = true; break }
                    values[i] = payload.substring(comma + 1, right)
                    right = comma
                }
                if (malformed) continue
                values[textIndex] = payload.substring(left, right)
                val start = values.getOrNull(fields.indexOf("start"))?.let(::assTime) ?: continue
                val end = values.getOrNull(fields.indexOf("end"))?.let(::assTime) ?: continue
                if (end <= start) continue
                val dialogue = values[textIndex]
                // Power-of-two drawing mode is not dialogue, regardless of the number of drawing commands.
                if (assDrawingRegex.containsMatchIn(dialogue)) continue
                addCue(cues, Timing(start, end, ""), dialogue.replace("\\N", "\n")
                    .replace("\\n", "\n").replace("\\h", "\u00a0"))
            }
        }
        return cues
    }

    private fun addCue(cues: MutableList<SubtitleCue>, t: Timing, raw: String, displayRaw: String = raw) {
        val plain = entitiesRegex.replace(displayRaw.replace(htmlTagRegex, "").replace(assOverrideTagRegex, "")) { m ->
            when (val entity = m.value.removePrefix("&").removeSuffix(";")) {
                "amp" -> "&"
                "lt" -> "<"
                "gt" -> ">"
                "quot" -> "\""
                "apos" -> "'"
                "nbsp" -> "\u00a0"
                else -> {
                    val codePoint = if (entity.startsWith("#x")) entity.drop(2).toIntOrNull(16) else entity.drop(1).toIntOrNull()
                    if (codePoint != null && codePoint in 32..0x10FFFF && codePoint !in 0xD800..0xDFFF) {
                        String(Character.toChars(codePoint))
                    } else m.value
                }
            }
        }.trim()
        // Keep formatting-only cues for a rewrite if the source contains real markup.
        if (raw.isNotBlank()) {
            require(cues.size < 50000) { "Too many subtitle cues" }
            cues.add(SubtitleCue(cues.size + 1, t.start, t.end, plain,
                originalText = raw.takeUnless { it == plain }, timingSettings = t.settings))
        }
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
            sb.append(formatSrtTime(newStart)).append(" --> ").append(formatSrtTime(newEnd)).append(cue.timingSettings).append('\n')
            sb.append(cue.originalText ?: cue.text).append("\n\n")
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

    private fun toMillis(h: String, m: String, s: String, msStr: String): Long? {
        val hours = h.toLongOrNull() ?: 0L
        val mins = m.toLongOrNull() ?: 0L
        if (h.isNotEmpty() && mins > 59) return null
        val secs = s.toLongOrNull() ?: 0L
        val ms = when (msStr.length) {
            1 -> (msStr.toLongOrNull() ?: 0L) * 100L
            2 -> (msStr.toLongOrNull() ?: 0L) * 10L
            else -> msStr.take(3).toLongOrNull() ?: 0L
        }
        return hours * 3_600_000L + mins * 60_000L + secs * 1_000L + ms
    }

}
