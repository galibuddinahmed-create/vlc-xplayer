package com.vlcxplayer.app.data.subtitle

import com.vlcxplayer.app.util.recoverableResult
import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.charset.StandardCharsets
import java.text.Normalizer
import java.util.Locale
import kotlin.coroutines.coroutineContext

data class LocalSubtitleCandidate(
    val uri: Uri,
    val fileName: String,
    val folderPath: String,
    val score: Int,
    val matchReason: String
)

/**
 * Finds and ranks local subtitle files (.srt, .ass, .ssa, .vtt) already stored on the phone:
 * 1. Scans MediaStore.Files across shared device folders (Downloads, Movies, etc.).
 * 2. Scans an optional user-granted SAF folder tree (recursively up to 4 levels, including Subs/ subfolders).
 * 3. Scans sibling files for direct file:// URIs.
 * Matches exact filenames (including .en.srt / .eng.srt suffixes) AND fuzzy movie/TV SxxExx matches.
 */
object LocalSubtitleMatcher {

    private val SUBTITLE_EXTS = setOf("srt", "ass", "ssa", "vtt")
    const val AUTO_ATTACH_THRESHOLD = 80
    private const val MANUAL_MAX = AUTO_ATTACH_THRESHOLD - 1
    private val subtitleFolders = setOf("subs", "subtitles", "sub")
    private val genericTitles = setOf("subtitle", "subtitles")
    private val sharedFolders = setOf("download", "downloads", "movies", "videos", "dcim", "media")
    private val specialTags = setOf("forced", "default", "cc", "sdh")
    private val editionGeneric = Regex("""(?i)\b(?:chapter|vol(?:ume)?|part|cd|disc|disk)[. _-]+(\d{1,3}|[ivx]{1,5}|one|two|three|four|five|six|seven|eight|nine|ten)\b""")


    // A tie between different releases or folders needs a manual choice.
    internal fun <T> singleAutoMatch(ranked: List<T>, score: (T) -> Int): T? {
        val first = ranked.firstOrNull() ?: return null
        val best = score(first)
        if (best < AUTO_ATTACH_THRESHOLD || ranked.drop(1).any { score(it) >= best }) return null
        return first
    }

    suspend fun findMatchingSubtitles(
        context: Context,
        videoUri: Uri,
        videoFilename: String,
        preferredLanguageIso3: String = "eng",
        safFolderTreeUri: String = ""
    ): List<LocalSubtitleCandidate> = withContext(Dispatchers.IO) {
        val videoRelPath = queryVideoRelativePath(context, videoUri)
        val rawDiscovered = mutableListOf<RawLocalSub>()

        // 1. Direct sibling folder if file:// URI
        if (videoUri.scheme.equals("file", ignoreCase = true)) {
            videoUri.path?.let { path ->
                val parent = File(path).parentFile
                if (parent != null && parent.isDirectory) {
                    scanSiblingSubtitleFiles(parent, videoFilename).mapTo(rawDiscovered) { file ->
                        RawLocalSub(Uri.fromFile(file), file.name, file.parent.orEmpty())
                    }
                }
            }
        }

        // 2. MediaStore.Files scan across device storage
        collectFromMediaStore(context, rawDiscovered)

        // 3. User-granted SAF tree folder (e.g., Downloads or Movies on Android 11-16 Scoped Storage)
        if (safFolderTreeUri.isNotBlank()) {
            recoverableResult {
                val treeUri = Uri.parse(safFolderTreeUri)
                val rootDocId = DocumentsContract.getTreeDocumentId(treeUri)
                val grantedSubtitles = mutableListOf<RawLocalSub>()
                collectFromSafTree(context, treeUri, rootDocId, rootDocId.substringAfter(':', ""), depth = 0, out = grantedSubtitles)
                rawDiscovered.addAll(grantedSubtitles)
            }
        }

        // Deduplicate and score
        rawDiscovered
            .distinctBy { it.uri }
            .distinctBy {
                val folder = normalizePath(it.folderPath)
                if (folder.isBlank()) it.uri.toString() else "$folder/${it.fileName.lowercase(Locale.ROOT)}"
            }
            .mapNotNull { raw ->
                val (score, reason) = scoreLocalSubtitle(
                    videoFilename = videoFilename,
                    videoFolderPath = videoRelPath,
                    subFilename = raw.fileName,
                    subFolderPath = raw.folderPath,
                    preferredLanguageIso3 = preferredLanguageIso3
                )
                if (score > 0) {
                    LocalSubtitleCandidate(
                        uri = raw.uri,
                        fileName = raw.fileName,
                        folderPath = raw.folderPath,
                        score = score,
                        matchReason = reason
                    )
                } else null
            }
            .sortedWith(compareByDescending<LocalSubtitleCandidate> { it.score }.thenBy { it.fileName.lowercase(Locale.ROOT) })
    }

    /**
     * Copies a matched local subtitle Uri into our app-local UTF-8 cache so LibVLC can attach it
     * reliably without Scoped Storage descriptor expiry.
     */
    suspend fun materializeToLocalCache(
        context: Context,
        candidate: LocalSubtitleCandidate,
        language: String = "eng"
    ): File? = withContext(Dispatchers.IO) {
        recoverableResult {
            val bytes = context.contentResolver.openInputStream(candidate.uri)?.use { SrtParser.readSubtitle(it) }
                ?: return@recoverableResult null
            if (bytes.isEmpty()) return@recoverableResult null

            val rawExt = candidate.fileName.substringAfterLast('.', "srt").lowercase(Locale.ROOT)
            val ext = if (rawExt in SUBTITLE_EXTS) rawExt else "srt"
            val decodedUtf8 = if (ext == "srt" || ext == "vtt") {
                val utf8 = SrtParser.decodeBytesToUtf8(bytes, language)
                if (SrtParser.parseText(utf8).isEmpty()) return@recoverableResult null
                utf8
            } else {
                null
            }

            val dir = File(context.filesDir, "subtitles").apply { mkdirs() }
            val outFile = File.createTempFile("local_", ".$ext", dir)
            try {
                if (decodedUtf8 != null) {
                    outFile.writeText(decodedUtf8, StandardCharsets.UTF_8)
                } else {
                    outFile.writeBytes(bytes)
                }
                outFile
            } catch (e: Exception) {
                outFile.delete()
                throw e
            }
        }.getOrNull()
    }

    /**
     * Pure deterministic scorer (unit-testable) matching a video filename against a local subtitle file.
     */
    fun scoreLocalSubtitle(
        videoFilename: String,
        videoFolderPath: String,
        subFilename: String,
        subFolderPath: String,
        preferredLanguageIso3: String = "eng"
    ): Pair<Int, String> {
        val ext = subFilename.substringAfterLast('.', "").lowercase(Locale.ROOT)
        if (ext !in SUBTITLE_EXTS) return 0 to ""

        val videoStem = videoFilename.substringBeforeLast('.').trim()
        val subStemRaw = subFilename.substringBeforeLast('.').trim()
        val vParsed = MediaFilenameParser.parse(videoFilename)
        val vTokens = tokenize(vParsed.cleanTitle)
        val subTags = tagsForVideo(videoStem, vTokens, subStemRaw)
        val sParsed = MediaFilenameParser.parse("${subTags.stem}.$ext")
        val preferred = canonicalLanguage(preferredLanguageIso3)
        val normVideoDir = normalizePath(videoFolderPath)
        val normSubDir = normalizePath(subFolderPath)
        val sameFolder = normVideoDir.isNotBlank() && normVideoDir == normSubDir
        val relative = normSubDir.takeIf { normVideoDir.isNotBlank() && it.startsWith("$normVideoDir/") }
            ?.removePrefix("$normVideoDir/")?.split('/') ?: emptyList()
        val dedicated = relative.firstOrNull() in subtitleFolders &&
            normVideoDir.substringAfterLast('/') !in sharedFolders
        val directoryLanguage = relative.lastOrNull()?.let(::canonicalLanguage)
        val language = subTags.language ?: directoryLanguage

        val generic = subTags.stem.isBlank() ||
            (subTags.stem.lowercase(Locale.ROOT) in genericTitles)
        if (generic) {
            if (!sameFolder && !dedicated) return 0 to ""
            val folderEpisode = MediaFilenameParser.parse("Folder." + relative.joinToString(".") + ".mkv")
            val safelyLocated = dedicated && if (vParsed.isSeries) {
                sameEpisode(vParsed, folderEpisode, requireKnownSeason = true)
            } else {
                relative.drop(1).all { canonicalLanguage(it) != null }
            }
            val eligible = safelyLocated && language != null && language == preferred && !subTags.special && !subTags.unknownLanguage
            return (if (eligible) 85 else 40) to "Folder subtitle"
        }

        // Identity mismatches cannot be rescued by score bonuses.
        // A year-month-day token alone might describe release timing or identify an
        // episode. A dated/undated candidate can be offered, but not auto-attached.
        val ambiguousDate = ((vParsed.airDate == null) != (sParsed.airDate == null)) &&
            vParsed.episode == null && sParsed.episode == null && vParsed.round == null && sParsed.round == null
        if (!ambiguousDate && vParsed.isSeries != sParsed.isSeries) return 0 to ""
        if (!ambiguousDate && vParsed.isSeries && !sameEpisode(vParsed, sParsed)) return 0 to ""
        if (vParsed.part != null && sParsed.part != null && vParsed.part != sParsed.part) return 0 to ""
        if (vParsed.edition != null && sParsed.edition != null && vParsed.edition != sParsed.edition) return 0 to ""
        val yearGap = if (vParsed.year != null && sParsed.year != null) kotlin.math.abs(vParsed.year - sParsed.year) else null
        if (yearGap != null && yearGap > 1) return 0 to ""

        val sTokens = tokenize(sParsed.cleanTitle)
        val vNumbers = vTokens.filter { it.all(Char::isDigit) }.toSet()
        val sNumbers = sTokens.filter { it.all(Char::isDigit) }.toSet()
        if (vNumbers != sNumbers && vNumbers.isNotEmpty() && sNumbers.isNotEmpty()) return 0 to ""

        val exact = fold(videoStem) == fold(subStemRaw) || fold(videoStem) == fold(subTags.stem)
        val titleSim = tokenJaccard(vTokens, sTokens)
        val strongTitle = titleSim >= 0.8 && vNumbers == sNumbers
        val possibleTitle = titleSim >= if (vParsed.isSeries) 0.5 else 0.55
        if (!exact && !possibleTitle) return 0 to ""

        val reasons = mutableListOf<String>()
        var score = 0
        if (exact) {
            score += 150
            reasons.add("Exact Name")
        }
        if (sameFolder || dedicated) {
            score += if (sameFolder) 50 else 40
            reasons.add("Same Folder")
        }
        if (possibleTitle) {
            score += if (vParsed.isSeries) 95 else if (strongTitle) 85 else 55
            reasons.add(if (vParsed.isSeries) "Episode Match" else if (strongTitle) "Title Match" else "Fuzzy Match")
        }
        if (yearGap == 0) score += 20
        if (vParsed.releaseGroup != null && vParsed.releaseGroup.equals(sParsed.releaseGroup, ignoreCase = true)) {
            score += 25
            reasons.add("Group Match")
        }
        if (vParsed.sourceTag != null && vParsed.sourceTag == sParsed.sourceTag) score += 15
        if (language != null && language == preferred) {
            score += 20
            reasons.add(preferredLanguageIso3.uppercase(Locale.ROOT))
        }

        val yearlessCrossFolder = !vParsed.isSeries && !sameFolder && !dedicated &&
            (vParsed.year == null || sParsed.year == null)
        val uncertainSeason = vParsed.episode != null && sParsed.episode != null &&
            ((vParsed.season == null) != (sParsed.season == null))
        // A named part/edition should not auto-load when the other filename leaves it unspecified.
        val uncertainEdition = vParsed.edition != sParsed.edition || vParsed.part != sParsed.part
        if ((!exact && !strongTitle) || yearGap == 1 || yearlessCrossFolder || uncertainSeason ||
            ambiguousDate || uncertainEdition || subTags.special || subTags.unknownLanguage ||
            (language != null && language != preferred)) {
            score = minOf(score, MANUAL_MAX)
        }
        return score to reasons.joinToString(" • ").ifBlank { "Local file" }
    }

    internal fun sameEpisode(a: ParsedMediaQuery, b: ParsedMediaQuery, requireKnownSeason: Boolean = false): Boolean {
        if (a.round != null || b.round != null) return a.round != null && a.round == b.round
        if (a.airDate != null && b.airDate != null && a.airDate != b.airDate) return false
        if (a.episode == null || b.episode == null) {
            return a.episode == null && b.episode == null && a.airDate != null && a.airDate == b.airDate
        }
        return a.episode == b.episode && when {
            requireKnownSeason -> a.season == b.season
            a.season != null && b.season != null -> a.season == b.season
            else -> true
        }
    }

    private data class RawLocalSub(
        val uri: Uri,
        val fileName: String,
        val folderPath: String
    )

    private val seasonFolder = Regex("""(?i)(?:season[. _-]*|s)(\d{1,2})""")

    internal fun scanSiblingSubtitleFiles(root: File, videoFilename: String): List<File> {
        val video = MediaFilenameParser.parse(videoFilename)
        val result = mutableListOf<File>()
        fun visit(dir: File, depth: Int, ancestors: List<String>) {
            val canonical = dir.canonicalFile
            for (child in dir.listFiles().orEmpty()) {
                // Do not recurse through a symlink to a different location.
                if (recoverableResult { child.canonicalFile.parentFile != canonical }.getOrDefault(true)) continue
                if (child.isFile && child.extension.lowercase(Locale.ROOT) in SUBTITLE_EXTS) {
                    result += child
                } else if (depth < 4 && child.isDirectory) {
                    val knownFolder = child.name.lowercase(Locale.ROOT) in subtitleFolders
                    val languageFolder = depth > 0 && canonicalLanguage(child.name) != null
                    val path = ancestors + child.name
                    val episodeFolder = if (depth > 0 && video.isSeries && !knownFolder && !languageFolder) {
                        val parsed = MediaFilenameParser.parse("Folder." + path.joinToString(".") + ".mkv")
                        val season = seasonFolder.matchEntire(child.name)?.groupValues?.get(1)?.toIntOrNull()
                        (season != null && video.season == season) || sameEpisode(video, parsed)
                    } else false
                    if (knownFolder || languageFolder || episodeFolder) visit(child, depth + 1, path)
                }
            }
        }
        recoverableResult { visit(root, 0, emptyList()) }
        return result
    }

    private fun collectFromMediaStore(context: Context, out: MutableList<RawLocalSub>) {
        recoverableResult {
            val collection = MediaStore.Files.getContentUri("external")
            val projection = buildList {
                add(MediaStore.Files.FileColumns._ID)
                add(MediaStore.Files.FileColumns.DISPLAY_NAME)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    add(MediaStore.Files.FileColumns.RELATIVE_PATH)
                }
            }.toTypedArray()

            val selection = "${MediaStore.Files.FileColumns.DISPLAY_NAME} LIKE ? OR " +
                "${MediaStore.Files.FileColumns.DISPLAY_NAME} LIKE ? OR " +
                "${MediaStore.Files.FileColumns.DISPLAY_NAME} LIKE ? OR " +
                "${MediaStore.Files.FileColumns.DISPLAY_NAME} LIKE ?"
            val selectionArgs = arrayOf("%.srt", "%.ass", "%.ssa", "%.vtt")

            context.contentResolver.query(
                collection,
                projection,
                selection,
                selectionArgs,
                null
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns._ID)
                val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.DISPLAY_NAME)
                val relCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    cursor.getColumnIndex(MediaStore.Files.FileColumns.RELATIVE_PATH)
                } else -1

                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idCol)
                    val name = cursor.getString(nameCol) ?: continue
                    val rel = if (relCol >= 0) cursor.getString(relCol) ?: "" else ""
                    val uri = ContentUris.withAppendedId(collection, id)
                    out.add(RawLocalSub(uri, name, rel))
                }
            }
        }
    }

    private suspend fun collectFromSafTree(
        context: Context,
        treeUri: Uri,
        parentDocId: String,
        currentRelPath: String,
        depth: Int,
        out: MutableList<RawLocalSub>
    ) {
        if (depth > 4) return
        recoverableResult {
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
            val projection = arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE
            )
            context.contentResolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
                while (cursor.moveToNext()) {
                    coroutineContext.ensureActive()
                    val docId = cursor.getString(0) ?: continue
                    val name = cursor.getString(1) ?: continue
                    val mime = cursor.getString(2) ?: ""

                    if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                        val nextPath = if (currentRelPath.isBlank()) name else "$currentRelPath/$name"
                        collectFromSafTree(context, treeUri, docId, nextPath, depth + 1, out)
                    } else {
                        val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
                        if (ext in SUBTITLE_EXTS) {
                            val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                            out.add(RawLocalSub(docUri, name, currentRelPath))
                        }
                    }
                }
            }
        }
    }

    private fun queryVideoRelativePath(context: Context, uri: Uri): String {
        if (uri.scheme.equals("file", ignoreCase = true)) {
            return File(uri.path ?: "").parent ?: ""
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            return recoverableResult {
                context.contentResolver.query(
                    uri,
                    arrayOf(MediaStore.Video.Media.RELATIVE_PATH),
                    null,
                    null,
                    null
                )?.use { c ->
                    if (c.moveToFirst()) c.getString(0) ?: "" else ""
                } ?: ""
            }.getOrDefault("")
        }
        return ""
    }

    private data class SubTags(
        val stem: String,
        val language: String?,
        val special: Boolean,
        val unknownLanguage: Boolean = false
    )
    private val trailingTag = Regex("""(?i)(?:(?:^|[. _-]*)\(([a-z][a-z0-9]*)\)|(?:^|[. _-]*)\[([a-z][a-z0-9]*)\]|(?:^|[. _-]+)([a-z][a-z0-9]*))$""")
    private val trailingFlag = Regex("""(?i)\s*(?:\((forced|default|cc|sdh|hi)\)|\[(forced|default|cc|sdh|hi)\])$""")
    private val regionTag = Regex("""(?i)(?:(?:^|[. _-]*)\(([a-z]{2,3})[-_]([a-z]{2}|\d{3})\)|(?:^|[. _-]*)\[([a-z]{2,3})[-_]([a-z]{2}|\d{3})\]|(?:^|[. _-]+)([a-z]{2,3})[-_]([a-z]{2}|\d{3}))$""")
    private val exactRegionTag = Regex("""(?i)^([a-z]{2,3})[-_]([a-z]{2}|\d{3})$""")

    private fun MatchResult.firstCaptured(vararg indices: Int): String? {
        for (idx in indices) {
            val value = groupValues.getOrNull(idx)
            if (!value.isNullOrEmpty()) return value
        }
        return null
    }

    internal fun canonicalLanguage(language: String): String? {
        val key = fold(language).trim()
        return OnlineSubtitleSupport.languageToIso3[key]
            ?: exactRegionTag.matchEntire(key)?.groupValues?.get(1)?.let(OnlineSubtitleSupport.languageToIso3::get)
    }

    private val releaseTag = setOf(
        "ts", "tc", "hd", "web", "cam", "hdr", "dv", "sd", "fhd", "uhd", "dts", "aac",
        "av1", "ac3", "yts", "nf", "evo", "ntb", "dl", "rip", "mkv", "psa", "mp4", "avi",
        "h264", "h265", "x264", "x265", "hevc", "webdl", "bdrip", "brrip", "dvdrip",
        "hdtv", "rarbg", "yify", "flux"
    )
    private val unknownSuffix = Regex("""[._][A-Za-z]{2,3}(?:[)\]])?$""")
    private val genericIndex = Regex("""\d{1,3}""")

    private fun tagsForVideo(videoStem: String, titleWords: Set<String>, subStem: String): SubTags {
        val foldedVideoStem = fold(videoStem)
        return parseSubTags(subStem) { stem ->
            fold(stem) == foldedVideoStem || (titleWords.isNotEmpty() && tokenize(stem) == titleWords)
        }
    }

    private fun parseSubTags(raw: String, isTitle: (String) -> Boolean = { false }): SubTags {
        var stem = raw
        var language: String? = null
        var special = false
        var unknownLanguage = false
        while (stem.isNotEmpty() && !isTitle(stem)) {
            val wrappedFlag = trailingFlag.find(stem)
            if (wrappedFlag != null) {
                val flag = wrappedFlag.firstCaptured(1, 2).orEmpty().lowercase(Locale.ROOT)
                special = special || flag != "default"
                stem = stem.substring(0, wrappedFlag.range.first).trimEnd()
                continue
            }
            val region = regionTag.find(stem)
            val regional = region?.firstCaptured(1, 3, 5)?.let(::canonicalLanguage)
            if (region != null && regional != null && language == null) {
                language = regional
                stem = stem.substring(0, region.range.first).trimEnd()
                continue
            }
            val match = trailingTag.find(stem) ?: break
            val literal = match.firstCaptured(1, 2, 3) ?: break
            val tag = literal.lowercase(Locale.ROOT)
            val before = stem.substring(0, match.range.first).trimEnd()
            val hiFlag = tag == "hi" && !isTitle(before) &&
                (regionTag.find(before)?.firstCaptured(1, 3, 5)?.let(::canonicalLanguage) != null ||
                    trailingTag.find(before)?.firstCaptured(1, 2, 3)?.let(::canonicalLanguage) != null)
            if (tag in specialTags || hiFlag) {
                special = special || tag != "default"
            } else {
                // Bare uppercase TS is the conventional telesync marker. ts-ZA is
                // still a valid explicit language tag.
                if (literal == "TS") break
                val code = canonicalLanguage(tag)
                if (code != null) {
                    if (language != null) {
                        if (language != code) unknownLanguage = true
                        break
                    }
                    language = code
                } else if (before.isNotEmpty() && tag !in releaseTag && unknownSuffix.containsMatchIn(stem) && language == null && !unknownLanguage) {
                    unknownLanguage = true
                } else break
            }
            stem = before
        }
        // Numbered language-only files (e.g. 2_English.srt) are generic folder candidates.
        if (language != null && genericIndex.matches(stem) && !isTitle(stem)) stem = ""
        return SubTags(stem, language, special, unknownLanguage)
    }

    internal fun archiveNameParts(videoFilename: String, subtitleFilename: String): Pair<String, String?> {
        val videoStem = videoFilename.substringBeforeLast('.').trim()
        val subStem = subtitleFilename.substringBeforeLast('.').trim()
        val tags = tagsForVideo(videoStem, tokenize(MediaFilenameParser.parse(videoFilename).cleanTitle), subStem)
        return tags.stem to tags.language
    }

    internal fun subtitleLanguageTag(fileName: String): String? = parseSubTags(fileName.substringBeforeLast('.')).language

    internal fun matchesLanguageTag(fileName: String, iso3: String): Boolean {
        val expected = canonicalLanguage(iso3) ?: return false
        return subtitleLanguageTag(fileName) == expected
    }

    private fun tokenJaccard(a: Set<String>, b: Set<String>): Double =
        if (a.isEmpty() || b.isEmpty()) 0.0 else a.intersect(b).size.toDouble() / a.union(b).size

    private val diacritic = Regex("""\p{M}+""")
    private val stylizedSeven = Regex("""(?i)\bse7en\b""")
    private val titlePunctuation = Regex("""[^\p{L}\p{N}\s]""")
    private val whitespace = Regex("""\s+""")
    private val standaloneRoman = Regex("""(?i)(?<=\s)(ii|iii|iv|v|vi|vii|viii|ix|x)$""")
    private val fillerWords = setOf("the", "and", "of", "in", "to", "for")

    private fun fold(s: String): String = Normalizer.normalize(s.lowercase(Locale.ROOT), Normalizer.Form.NFD)
        .replace(diacritic, "").replace("ø", "o").replace("æ", "ae").replace("œ", "oe")
        .replace("ß", "ss").replace("ł", "l").replace("đ", "d")

    private fun tokenize(s: String): Set<String> =
        fold(s).replace(editionGeneric) { " " + MediaFilenameParser.normalizeInstallmentNumber(it.groupValues[1]) + " " }
            .replace(stylizedSeven, "seven")
            .replace(titlePunctuation, " ").trim()
            .replace(standaloneRoman) { MediaFilenameParser.normalizeInstallmentNumber(it.value) }
            .split(whitespace)
            .filter { it.isNotEmpty() && it !in fillerWords }
            .toSet()

    private fun normalizePath(path: String): String =
        path.replace('\\', '/').trim('/').lowercase(Locale.ROOT).removePrefix("storage/emulated/0/").removePrefix("sdcard/")
}
