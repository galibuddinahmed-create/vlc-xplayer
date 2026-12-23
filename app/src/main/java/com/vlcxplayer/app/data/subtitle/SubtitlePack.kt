package com.vlcxplayer.app.data.subtitle

import com.vlcxplayer.app.util.recoverableResult
import java.io.File
import java.io.FilterInputStream
import java.io.InputStream
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import java.text.Normalizer
import java.util.Locale
import java.util.zip.CRC32
import java.util.zip.GZIPInputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

internal object SubtitlePack {
    private const val TEXT_LIMIT = 8 * 1024 * 1024
    private const val ARCHIVE_LIMIT = 32 * 1024 * 1024
    private const val MAX_ENTRIES = 1_024
    private const val MAX_NESTED = 12
    private const val NESTED_BUDGET = ARCHIVE_LIMIT / 2
    private const val STRONG_RANK = 1_000
    private val formats = setOf("ass", "ssa", "vtt", "srt", "sbv", "sub", "ttml", "dfxp")
    private val generic = Regex("""(?i)^(?:\d+[._ -]+)?subtitles?(?:[._ -]+(?:forced|sdh|cc))?$""")
    private val modifier = Regex("""(?i)(?:^|[._ -])(?:forced|sdh|cc)(?=$|[._ -])""")
    private val marks = Regex("""\p{M}+""")
    private val separators = Regex("""[^\p{L}\p{N}]+""")
    private val brazilianLocale = Regex("""(?i)(?:^|[. _-])(?:pt[-_]br|pob)(?:$|[. _-])""")
    private val europeanPortugueseLocale = Regex("""(?i)(?:^|[. _-])pt[-_]pt(?:$|[. _-])""")
    private val zipCharsets: List<Charset> by lazy {
        listOfNotNull(
            StandardCharsets.UTF_8,
            runCatching { Charset.forName("CP437") }.getOrNull(),
            runCatching { Charset.forName("windows-1252") }.getOrNull()
        ).distinct()
    }

    /** Inspect the actual response rather than trusting a provider's archive flag. */
    fun readDownload(input: InputStream): ByteArray = readBySignature(input, allowGzip = true)

    private fun readBySignature(input: InputStream, allowGzip: Boolean): ByteArray {
        val buffered = input.buffered()
        buffered.mark(8)
        val header = ByteArray(8)
        var length = 0
        while (length < header.size) {
            val read = buffered.read(header, length, header.size - length)
            if (read <= 0) break
            length += read
        }
        buffered.reset()
        val prefix = header.copyOf(length)
        return SrtParser.readSubtitle(buffered, if (isZip(prefix) || (allowGzip && isGzip(prefix))) ARCHIVE_LIMIT else TEXT_LIMIT)
    }

    private class Budget(var bytes: Int = ARCHIVE_LIMIT, var entries: Int = 0, var nestedBytes: Int = NESTED_BUDGET)
    private data class Member(val zip: ZipFile, val entry: ZipEntry, val rank: Int)
    private data class Nested(val zip: ZipFile, val entry: ZipEntry, val name: String)

    fun extract(
        bytes: ByteArray,
        video: String,
        language: String,
        cacheDir: File? = null,
        accepted: (ByteArray) -> Boolean = { true }
    ): ByteArray {
        require(bytes.size <= ARCHIVE_LIMIT) { "Subtitle archive is too large" }
        val gzip = isGzip(bytes)
        val payload = if (gzip) GZIPInputStream(bytes.inputStream()).use { readBySignature(it, allowGzip = false) } else bytes
        if (payload.take(6).map { it.toInt() and 0xff } == listOf(82, 97, 114, 33, 26, 7)) {
            error("RAR subtitle packs are not supported. Choose a ZIP or a single subtitle.")
        }
        if (!isZip(payload)) {
            require(!isGzip(payload) && payload.size <= TEXT_LIMIT) { "Choose a supported subtitle file or ZIP pack." }
            return payload
        }

        val opened = mutableListOf<Pair<File, ZipFile>>()
        try {
            val budget = Budget()
            val target = MediaFilenameParser.parse(video)
            val entries = mutableListOf<Member>()
            val nested = mutableListOf<Nested>()
            fun openAndScan(data: ByteArray, prefix: String?, mayNest: Boolean) {
                val file = File.createTempFile("subtitle_pack_", ".zip", cacheDir)
                var zip: ZipFile? = null
                try {
                    file.writeBytes(data)
                    val rawEntries = mutableListOf<ZipEntry>()
                    var lastDecodeError: Exception? = null
                    for (charset in zipCharsets) {
                        val candidate = try {
                            ZipFile(file, charset)
                        } catch (e: IllegalArgumentException) {
                            lastDecodeError = e
                            continue
                        } catch (e: java.util.zip.ZipException) {
                            // OpenJDK 17+ / Android 14+ throws ZipException ("invalid CEN header (bad entry name or comment)")
                            // instead of IllegalArgumentException for legacy non-UTF-8 ZIP member names.
                            if (e.message?.contains("bad entry name", ignoreCase = true) == true) {
                                lastDecodeError = e
                                continue
                            }
                            throw e
                        }
                        if (candidate.size() > MAX_ENTRIES - budget.entries) {
                            recoverableResult { candidate.close() }
                            throw IllegalArgumentException("Too many archive entries")
                        }
                        try {
                            rawEntries.clear()
                            val enum = candidate.entries()
                            while (enum.hasMoreElements()) {
                                rawEntries += enum.nextElement()
                            }
                            zip = candidate
                            break
                        } catch (e: IllegalArgumentException) {
                            recoverableResult { candidate.close() }
                            lastDecodeError = e
                        } catch (e: java.util.zip.ZipException) {
                            recoverableResult { candidate.close() }
                            if (e.message?.contains("bad entry name", ignoreCase = true) == true) {
                                lastDecodeError = e
                            } else {
                                throw e
                            }
                        }
                    }
                    val openedZip = zip ?: throw (lastDecodeError ?: IllegalArgumentException("Could not open subtitle archive."))
                    opened += file to openedZip
                    budget.entries += openedZip.size()
                    for (entry in rawEntries) {
                        // Member names are metadata only, never used as filesystem paths.
                        if (entry.isDirectory || entry.name.length > 512) continue
                        val name = listOfNotNull(prefix, entry.name.replace('\\', '/')).joinToString("/")
                        if (mayNest && name.endsWith(".zip", true) && nested.size < MAX_NESTED) {
                            if (entry.size in 1L..NESTED_BUDGET.toLong()) {
                                nested += Nested(openedZip, entry, name.substringBeforeLast('.'))
                            }
                            continue
                        }
                        if (entry.size !in 1L..TEXT_LIMIT.toLong()) continue
                        val rank = rankEntry(video, target, name, language) ?: continue
                        entries += Member(openedZip, entry, rank)
                    }
                } catch (failure: Exception) {
                    if (zip == null) file.delete()
                    throw failure
                }
            }

            openAndScan(payload, null, mayNest = !gzip)
            for (inner in nested) {
                val size = inner.entry.size.toInt()
                if (size > budget.nestedBytes) continue
                budget.nestedBytes -= size
                val data = readMember(inner.zip, inner.entry, budget, maxSize = NESTED_BUDGET) ?: continue
                if (isZip(data)) recoverableResult { openAndScan(data, inner.name, mayNest = false) }
            }

            for ((rank, contenders) in entries.sortedByDescending { it.rank }.groupBy { it.rank }) {
                var picked: ByteArray? = null
                for ((zip, entry) in contenders) {
                    if (rank < STRONG_RANK && entry.size > budget.bytes.toLong()) {
                        error("This ZIP could not be searched within the subtitle size limit.")
                    }
                    val data = readMember(zip, entry, budget) ?: continue
                    if (!accepted(data)) continue
                    if (rank >= STRONG_RANK) return data
                    check(picked == null || picked.contentEquals(data)) {
                        "This ZIP contains multiple plausible subtitles. Choose a single-file result."
                    }
                    picked = data
                }
                if (picked != null) return picked
            }
        } finally {
            for ((file, zip) in opened.asReversed()) {
                recoverableResult { zip.close() }
                file.delete()
            }
        }
        error("No readable subtitle matching this video and language was found in the ZIP archive.")
    }

    private fun readMember(zip: ZipFile, entry: ZipEntry, budget: Budget, maxSize: Int = TEXT_LIMIT): ByteArray? {
        if (entry.size !in 1L..minOf(budget.bytes, maxSize).toLong()) return null
        val entryLimit = minOf(entry.size.toInt(), budget.bytes)
        return recoverableResult {
            var read = 0
            zip.getInputStream(entry).use { member ->
                val bounded = object : FilterInputStream(member) {
                    override fun read(b: ByteArray, off: Int, len: Int): Int {
                        val remainingForEntry = (entry.size - read + 1L).coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
                        if (budget.bytes <= 0 || remainingForEntry <= 0) return -1
                        val count = super.read(b, off, minOf(len, budget.bytes, remainingForEntry))
                        if (count > 0) {
                            budget.bytes -= count
                            read += count
                        }
                        return count
                    }
                }
                SrtParser.readSubtitle(bounded, entryLimit)
            }.also {
                require(read.toLong() == entry.size)
                require(CRC32().apply { update(it) }.value == entry.crc)
            }
        }.getOrNull()
    }

    internal fun rankEntry(video: String, name: String, language: String): Int? =
        rankEntry(video, MediaFilenameParser.parse(video), name, language)

    private fun rankEntry(video: String, target: ParsedMediaQuery, name: String, language: String): Int? {
        val basename = name.substringAfterLast('/')
        val ext = basename.substringAfterLast('.', "").lowercase(Locale.ROOT)
        if (ext !in formats) return null
        val scoreName = basename.substringBeforeLast('.') + ".srt"
        val (stem, suffixLanguage) = LocalSubtitleMatcher.archiveNameParts(video, scoreName)
        val folderName = name.substringBeforeLast('/', "").substringAfterLast('/').takeIf { it.isNotBlank() }
        val folderLanguage = folderName?.let(LocalSubtitleMatcher::canonicalLanguage)
        val tagged = suffixLanguage ?: folderLanguage
        val localeName = basename.substringBeforeLast('.')
        val baseBrazilian = brazilianLocale.containsMatchIn(localeName)
        val folderBrazilian = folderName != null &&
            (brazilianLocale.containsMatchIn(folderName) || OnlineSubtitleSupport.languageKey(folderName) == "pt-br")
        val brazilian = baseBrazilian || (folderBrazilian && (suffixLanguage == null || !europeanPortugueseLocale.containsMatchIn(localeName)))
        val preferredTag = if (brazilian && tagged == "por") "pt-br" else tagged
        val wantsAnyLanguage = language.equals("all", true)
        val sameLanguage = preferredTag != null && OnlineSubtitleSupport.languageMatches(preferredTag, language)
        if (tagged != null && !wantsAnyLanguage && !sameLanguage) return null
        val (score, reason) = LocalSubtitleMatcher.scoreLocalSubtitle(video, "", scoreName, "", language)
        val special = modifier.containsMatchIn(basename.substringBeforeLast('.'))
        if (score <= 0) {
            val genericName = stem.isBlank() || generic.matches(stem)
            if (!genericName) return null
            if (target.isSeries) {
                val folder = name.substringBeforeLast('/', "").replace('/', '.')
                val scope = MediaFilenameParser.parse("Pack.$folder.mkv")
                if (!LocalSubtitleMatcher.sameEpisode(target, scope, requireKnownSeason = true)) return null
            }
            return (if (sameLanguage) 20 else 10) - if (special) 4 else 0
        }
        if (score < LocalSubtitleMatcher.AUTO_ATTACH_THRESHOLD) {
            // Allow a clearly named match demoted merely by a release qualifier, not a weak fuzzy title.
            val parsed = MediaFilenameParser.parse("$stem.srt")
            val certainName = reason.startsWith("Exact Name") || identity(target.cleanTitle) == identity(parsed.cleanTitle)
            if (!certainName || target.isSeries && !LocalSubtitleMatcher.sameEpisode(target, parsed, requireKnownSeason = true)) {
                return null
            }
            return 100 + score + (if (sameLanguage) 15 else 0) - if (special) 25 else 0
        }
        return STRONG_RANK + score - (if (special) 25 else 0) + (if (sameLanguage) 15 else 0) + (if (ext == "srt") 1 else 0)
    }

    private fun identity(title: String) =
        separators.replace(marks.replace(Normalizer.normalize(title.lowercase(Locale.ROOT), Normalizer.Form.NFKD), ""), " ").trim()

    private fun isZip(bytes: ByteArray) = bytes.size >= 4 &&
        bytes[0] == 80.toByte() && bytes[1] == 75.toByte() &&
        ((bytes[2] == 3.toByte() && bytes[3] == 4.toByte()) || (bytes[2] == 5.toByte() && bytes[3] == 6.toByte()))
    private fun isGzip(bytes: ByteArray) = bytes.size >= 2 && bytes[0] == 31.toByte() && bytes[1] == 139.toByte()
}
