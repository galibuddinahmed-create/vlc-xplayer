package com.vlcxplayer.app.data.subtitle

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
                    collectFromJavaDir(parent, depth = 0, out = rawDiscovered)
                }
            }
        }

        // 2. MediaStore.Files scan across device storage
        collectFromMediaStore(context, rawDiscovered)

        // 3. User-granted SAF tree folder (e.g., Downloads or Movies on Android 11-16 Scoped Storage)
        if (safFolderTreeUri.isNotBlank()) {
            runCatching {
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
                if (folder.isBlank()) it.uri.toString() else "$folder/${it.fileName.lowercase()}"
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
        runCatching {
            val bytes = context.contentResolver.openInputStream(candidate.uri)?.use { SrtParser.readSubtitle(it) }
                ?: return@runCatching null
            if (bytes.isEmpty()) return@runCatching null

            val ext = candidate.fileName.substringAfterLast('.', "srt").lowercase()
            val dir = File(context.filesDir, "subtitles").apply { mkdirs() }
            val outFile = File.createTempFile("local_", ".$ext", dir)

            if (ext == "srt" || ext == "vtt") {
                val utf8 = SrtParser.decodeBytesToUtf8(bytes, language)
                if (SrtParser.parseText(utf8).isEmpty()) return@runCatching null
                outFile.writeText(utf8, StandardCharsets.UTF_8)
            } else {
                outFile.writeBytes(bytes)
            }
            outFile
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
        val ext = subFilename.substringAfterLast('.', "").lowercase()
        if (ext !in SUBTITLE_EXTS) return 0 to ""

        val videoStem = videoFilename.substringBeforeLast('.').trim()
        val subStemRaw = subFilename.substringBeforeLast('.').trim()
        val subTags = if (fold(videoStem) == fold(subStemRaw)) SubTags(subStemRaw, null, false) else parseSubTags(subStemRaw)
        val vParsed = MediaFilenameParser.parse(videoFilename)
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
            val eligible = safelyLocated && language != null && language == preferred && !subTags.special
            return (if (eligible) 85 else 40) to "Folder subtitle"
        }

        // Identity mismatches cannot be rescued by score bonuses.
        if (vParsed.isSeries != sParsed.isSeries) return 0 to ""
        if (vParsed.isSeries && !sameEpisode(vParsed, sParsed)) return 0 to ""
        if (vParsed.part != null && sParsed.part != null && vParsed.part != sParsed.part) return 0 to ""
        if (vParsed.edition != null && sParsed.edition != null && vParsed.edition != sParsed.edition) return 0 to ""
        val yearGap = if (vParsed.year != null && sParsed.year != null) kotlin.math.abs(vParsed.year - sParsed.year) else null
        if (yearGap != null && yearGap > 1) return 0 to ""

        val vTokens = tokenize(vParsed.cleanTitle)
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
            ((vParsed.year == null) != (sParsed.year == null))
        val uncertainSeason = vParsed.episode != null && sParsed.episode != null &&
            ((vParsed.season == null) != (sParsed.season == null))
        // A named part/edition should not auto-load when the other filename leaves it unspecified.
        val uncertainEdition = vParsed.edition != sParsed.edition || vParsed.part != sParsed.part
        if ((!exact && !strongTitle) || yearGap == 1 || yearlessCrossFolder || uncertainSeason ||
            uncertainEdition || subTags.special || (language != null && language != preferred)) {
            score = minOf(score, MANUAL_MAX)
        }
        return score to reasons.joinToString(" • ").ifBlank { "Local file" }
    }

    private fun sameEpisode(a: ParsedMediaQuery, b: ParsedMediaQuery, requireKnownSeason: Boolean = false): Boolean {
        if (a.airDate != null || b.airDate != null) return a.airDate != null && a.airDate == b.airDate
        if (a.round != null || b.round != null) return a.round != null && a.round == b.round
        return a.episode != null && a.episode == b.episode && when {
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

    private fun collectFromJavaDir(dir: File, depth: Int, out: MutableList<RawLocalSub>) {
        if (depth > 2) return
        val files = dir.listFiles() ?: return
        for (f in files) {
            if (f.isDirectory) {
                if (f.name.lowercase(Locale.ROOT) in subtitleFolders ||
                    (depth > 0 && canonicalLanguage(f.name) != null)) {
                    collectFromJavaDir(f, depth + 1, out)
                }
            } else {
                val ext = f.extension.lowercase()
                if (ext in SUBTITLE_EXTS) {
                    out.add(RawLocalSub(Uri.fromFile(f), f.name, f.parent ?: ""))
                }
            }
        }
    }

    private fun collectFromMediaStore(context: Context, out: MutableList<RawLocalSub>) {
        runCatching {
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
        runCatching {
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
                        val ext = name.substringAfterLast('.', "").lowercase()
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
            return runCatching {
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

    private data class SubTags(val stem: String, val language: String?, val special: Boolean)
    private val trailingTag = Regex("""(?i)(?:^|[. _-]+)([a-z][a-z0-9]*)(?:[)\]])?$""")
    private val trailingFlag = Regex("""(?i)(?:[. _-]+|\s*[(\[])(forced|default|cc|sdh|hi)[)\]]$""")
    private val regionTag = Regex("""(?i)(?:^|[. _-]+)([a-z]{2,3})-([a-z]{2}|\d{3})$""")
    private val languageAliases: Map<String, String> by lazy {
        buildMap {
            for (iso2 in Locale.getISOLanguages()) {
                val locale = Locale.forLanguageTag(iso2)
                val iso3 = runCatching { locale.isO3Language }.getOrNull() ?: continue
                put(iso2, iso3)
                put(iso3, iso3)
                val name = locale.getDisplayLanguage(Locale.ENGLISH).lowercase(Locale.ROOT)
                if (name.all(Char::isLetter)) put(name, iso3)
            }
            putAll(mapOf("fre" to "fra", "ger" to "deu", "dut" to "nld", "chi" to "zho",
                "cze" to "ces", "gre" to "ell", "rum" to "ron", "per" to "fas", "may" to "msa",
                "slo" to "slk", "baq" to "eus", "alb" to "sqi", "arm" to "hye", "geo" to "kat",
                "ice" to "isl", "mac" to "mkd", "wel" to "cym", "espanol" to "spa", "pob" to "por"))
        }
    }

    private fun canonicalLanguage(language: String): String? {
        val key = fold(language).substringBefore('-')
        return languageAliases[key]
    }

    private fun parseSubTags(raw: String): SubTags {
        var stem = raw
        var language: String? = null
        var special = false
        while (stem.isNotEmpty()) {
            val wrappedFlag = trailingFlag.find(stem)?.takeIf { it.range.last == stem.lastIndex }
            if (wrappedFlag != null) {
                special = special || wrappedFlag.groupValues[1].lowercase(Locale.ROOT) != "default"
                stem = stem.substring(0, wrappedFlag.range.first).trimEnd()
                continue
            }
            val region = regionTag.find(stem)?.takeIf { it.range.last == stem.lastIndex }
            val regional = region?.groupValues?.get(1)?.let(::canonicalLanguage)
            if (region != null && regional != null && language == null) {
                language = regional
                stem = stem.substring(0, region.range.first).trimEnd()
                continue
            }
            val match = trailingTag.find(stem)?.takeIf { it.range.last == stem.lastIndex } ?: break
            val tag = match.groupValues[1].lowercase(Locale.ROOT)
            if (tag in specialTags) {
                special = special || tag != "default"
            } else {
                val code = canonicalLanguage(tag) ?: break
                if (language != null) break
                language = code
            }
            stem = stem.substring(0, match.range.first).trimEnd()
        }
        // Numbered language-only files (e.g. 2_English.srt) are generic folder candidates.
        if (language != null && stem.matches(Regex("""\d{1,3}"""))) stem = ""
        return SubTags(stem, language, special)
    }

    internal fun matchesLanguageTag(fileName: String, iso3: String): Boolean {
        val expected = canonicalLanguage(iso3) ?: return false
        return parseSubTags(fileName.substringBeforeLast('.')).language == expected
    }

    private fun tokenJaccard(a: Set<String>, b: Set<String>): Double =
        if (a.isEmpty() || b.isEmpty()) 0.0 else a.intersect(b).size.toDouble() / a.union(b).size

    private fun fold(s: String): String = Normalizer.normalize(s.lowercase(Locale.ROOT), Normalizer.Form.NFD)
        .replace(Regex("""\p{M}+"""), "")

    private fun tokenize(s: String): Set<String> =
        fold(s).replace(editionGeneric) { " " + MediaFilenameParser.normalizeInstallmentNumber(it.groupValues[1]) + " " }
            .replace(Regex("""(?i)\bse7en\b"""), "seven")
            .replace(Regex("""[^\p{L}\p{N}\s]"""), " ")
            .split(Regex("""\s+"""))
            .filter { it.isNotEmpty() && it !in setOf("the", "and", "of", "in", "to", "for") }
            .toSet()

    private fun normalizePath(path: String): String =
        path.replace('\\', '/').trim('/').lowercase().removePrefix("storage/emulated/0/").removePrefix("sdcard/")
}
