package com.vlcxplayer.app.data.subtitle

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.charset.StandardCharsets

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
 * 2. Scans an optional user-granted SAF folder tree (recursively up to 3 levels, including Subs/ subfolders).
 * 3. Scans sibling files for direct file:// URIs.
 * Matches exact filenames (including .en.srt / .eng.srt suffixes) AND fuzzy movie/TV SxxExx matches.
 */
object LocalSubtitleMatcher {

    private val SUBTITLE_EXTS = setOf("srt", "ass", "ssa", "vtt")
    const val AUTO_ATTACH_THRESHOLD = 80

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
                collectFromSafTree(context, treeUri, rootDocId, rootDocId.substringAfter(':', ""), depth = 0, out = rawDiscovered)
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
            .sortedByDescending { it.score }
            .take(15)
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
        // Strip trailing language suffix like .en, .eng, .english, .ar, .sdh, .hi, .forced
        val subStemStripped = stripTrailingLangTags(subStemRaw)

        var score = 0
        val reasons = mutableListOf<String>()

        // 1. Exact filename stem match (e.g., Movie.2024.1080p.mkv <-> Movie.2024.1080p.en.srt)
        val exact = videoStem.equals(subStemRaw, ignoreCase = true) ||
            videoStem.equals(subStemStripped, ignoreCase = true)
        var titleMatch = exact
        var strongMatch = exact
        if (exact) {
            score += 150
            reasons.add("Exact Name")
        }

        // 2. Folder proximity check (same folder or nested Subs/ folder)
        val normVideoDir = normalizePath(videoFolderPath)
        val normSubDir = normalizePath(subFolderPath)
        val sameOrChildFolder = normVideoDir.isNotBlank() && normSubDir.isNotBlank() &&
            (normVideoDir == normSubDir || normSubDir.startsWith("$normVideoDir/"))
        if (sameOrChildFolder) {
            score += if (normVideoDir == normSubDir) 50 else 40
            reasons.add("Same Folder")
        }

        // 3. Parsed Movie / TV Show semantic match
        val vParsed = MediaFilenameParser.parse(videoFilename)
        val sParsed = MediaFilenameParser.parse("$subStemStripped.$ext")

        val vNumbers = tokenize(vParsed.cleanTitle).filter { it.all(Char::isDigit) }
        val sNumbers = tokenize(sParsed.cleanTitle).filter { it.all(Char::isDigit) }
        if (vNumbers != sNumbers && vNumbers.isNotEmpty() && sNumbers.isNotEmpty()) return 0 to ""
        if (sParsed.isSeries && !vParsed.isSeries) return 0 to ""
        if (vParsed.isSeries) {
            if (sParsed.isSeries) {
                if (vParsed.season == sParsed.season && vParsed.episode == sParsed.episode) {
                    val titleSim = tokenJaccard(vParsed.cleanTitle, sParsed.cleanTitle)
                    if (titleSim >= 0.5) {
                        titleMatch = true
                        strongMatch = strongMatch || titleSim >= 0.8
                        score += 95
                        reasons.add("S${vParsed.season}E${vParsed.episode} Match")
                    }
                } else {
                    // Explicit different episode -> hard reject!
                    return 0 to ""
                }
            }
        } else {
            // Movie matching
            val titleSim = tokenJaccard(vParsed.cleanTitle, sParsed.cleanTitle)
            if (titleSim >= 0.8) {
                titleMatch = true
                strongMatch = strongMatch || vNumbers == sNumbers
                score += 85
                reasons.add("Title Match")
            } else if (titleSim >= 0.55) {
                titleMatch = true
                score += 55
                reasons.add("Fuzzy Match")
            }
            if (vParsed.year != null && sParsed.year != null) {
                if (vParsed.year == sParsed.year) {
                    score += 20
                } else {
                    return 0 to ""
                }
            }
        }

        // 4. Release group / source tag bonus
        if (vParsed.releaseGroup != null &&
            subFilename.contains(vParsed.releaseGroup, ignoreCase = true)
        ) {
            score += 25
            reasons.add("Group Match")
        }
        if (vParsed.sourceTag != null &&
            subFilename.contains(vParsed.sourceTag, ignoreCase = true)
        ) {
            score += 15
        }

        // 5. Preferred language bonus (e.g. .en.srt / .eng.srt / English.srt)
        if (matchesLanguageTag(subFilename, preferredLanguageIso3)) {
            score += 20
            reasons.add(preferredLanguageIso3.uppercase())
        }

        // Folder, release group and year alone cannot identify a movie.
        if (!titleMatch) {
            val relative = normSubDir.removePrefix("$normVideoDir/")
            val generic = subStemStripped.lowercase() in setOf("english", "eng", "en", "subtitle", "subtitles")
            if (!sameOrChildFolder || !generic) return 0 to ""
            val dedicated = relative in setOf("subs", "subtitles", "sub") &&
                normVideoDir.substringAfterLast('/') !in setOf("download", "downloads", "movies", "videos")
            val eligible = dedicated && !vParsed.isSeries && matchesLanguageTag(subFilename, preferredLanguageIso3)
            return (if (eligible) 85 else 40) to "Folder subtitle"
        }
        if (!strongMatch) score = minOf(score, AUTO_ATTACH_THRESHOLD - 1)
        if (Regex("""(?i)[._ -]forced[._ -]""").containsMatchIn(subFilename)) score -= 10

        if (!matchesLanguageTag(subFilename, preferredLanguageIso3) &&
            listOf("eng", "ara", "spa", "ger", "fre", "rus", "ita", "por", "jpn", "chi", "kor", "tur", "hin", "dut", "pol", "ind")
                .any { matchesLanguageTag(subFilename, it) }) {
            score = minOf(score, AUTO_ATTACH_THRESHOLD - 1)
        }

        return score to reasons.joinToString(" • ").ifBlank { "Local file" }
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
                if (f.name.lowercase() in setOf("subs", "subtitles", "sub")) {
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

    private fun collectFromSafTree(
        context: Context,
        treeUri: Uri,
        parentDocId: String,
        currentRelPath: String,
        depth: Int,
        out: MutableList<RawLocalSub>
    ) {
        if (depth > 3 || out.size > 500) return
        runCatching {
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
            val projection = arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE
            )
            context.contentResolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
                while (cursor.moveToNext()) {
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

    private fun stripTrailingLangTags(stem: String): String {
        return stem.replace(
            Regex("""(?i)(?:[._\-\s]+(?:en|eng|english|es|spa|spanish|fr|fre|fra|french|de|ger|deu|german|ar|ara|arabic|pt|por|it|ita|ru|rus|ja|jpn|ko|kor|zh|chi|hi|hin|tr|tur|nl|dut|pl|pol|id|ind|sdh|cc|forced|default))+$"""),
            ""
        ).trim()
    }

    internal fun matchesLanguageTag(fileName: String, iso3: String): Boolean {
        val lower = "." + fileName.substringBeforeLast('.').lowercase()
            .split('.', '_', '-').takeLastWhile { tag ->
                tag in setOf("forced", "default", "cc", "sdh") || tag.length in 2..3 ||
                    tag in setOf("english", "arabic", "spanish", "french", "german", "russian", "hindi", "japanese", "portuguese", "italian", "korean", "chinese", "turkish")
            }.joinToString(".") + "."
        val aliases = when (iso3.lowercase()) {
            "eng" -> listOf(".en.", ".eng.", "english", "_en.", "-en.")
            "spa" -> listOf(".es.", ".spa.", "spanish", "espanol")
            "fre" -> listOf(".fr.", ".fre.", ".fra.", "french")
            "ger" -> listOf(".de.", ".ger.", ".deu.", "german")
            "ara" -> listOf(".ar.", ".ara.", "arabic")
            "por" -> listOf(".pt.", ".por.", "portuguese")
            "ita" -> listOf(".it.", ".ita.", "italian")
            "rus" -> listOf(".ru.", ".rus.", "russian")
            "jpn" -> listOf(".ja.", ".jpn.", "japanese")
            "kor" -> listOf(".ko.", ".kor.", "korean")
            "chi" -> listOf(".zh.", ".chi.", "chinese")
            "hin" -> listOf(".hi.", ".hin.", "hindi")
            "tur" -> listOf(".tr.", ".tur.", "turkish")
            "dut" -> listOf(".nl.", ".dut.", ".nld.")
            "pol" -> listOf(".pl.", ".pol.")
            "ind" -> listOf(".id.", ".ind.")
            else -> listOf(".$iso3.")
        }
        return aliases.any { lower.contains(it) }
    }

    private fun tokenJaccard(a: String, b: String): Double {
        val tA = tokenize(a)
        val tB = tokenize(b)
        if (tA.isEmpty() || tB.isEmpty()) return 0.0
        val intersection = tA.intersect(tB).size.toDouble()
        val union = tA.union(tB).size.toDouble()
        return intersection / union
    }

    private fun tokenize(s: String): Set<String> =
        s.lowercase()
            .replace(Regex("[^\\p{L}\\p{N}\\s]"), " ")
            .split(Regex("\\s+"))
            .filter { (it.length >= 2 || it.all(Char::isDigit)) && it !in setOf("the", "and", "of", "in", "to", "for") }
            .toSet()

    private fun normalizePath(path: String): String =
        path.replace('\\', '/').trim('/').lowercase().removePrefix("storage/emulated/0/").removePrefix("sdcard/")
}
