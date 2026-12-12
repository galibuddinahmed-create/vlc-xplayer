package com.vlcxplayer.app.data.subtitle

import android.content.Context
import android.net.Uri
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.vlcxplayer.app.data.local.AppSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.ByteArrayInputStream
import java.io.File
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream
import java.util.zip.ZipInputStream
import kotlin.math.abs

class OnlineSubtitleRepository(private val context: Context) {

    companion object {
        private val safeIdRegex = Regex("""[^a-zA-Z0-9_-]""")
        private val yifyRowRegex = Regex(
            """<tr[^>]*data-id="(\d+)"[^>]*>.*?<span class="sub-lang">([^<]+)</span>.*?<a[^>]+href="(/subtitles/[^"]+)"[^>]*>.*?</span>\s*([^<]+)</a>""",
            setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)
        )
    }

    private val client = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val userAgent = "VeloPlayer/2.0 (Android)"

    suspend fun searchSubtitles(
        videoUri: Uri?,
        rawFilename: String,
        manualQuery: String? = null,
        seasonOverride: Int? = null,
        episodeOverride: Int? = null,
        languageIso3: String = "eng",
        videoFps: Double? = null,
        settings: AppSettings = AppSettings(),
        forcedTitleMatch: TitleMatch? = null
    ): SubtitleSearchBundle = withContext(Dispatchers.IO) {
        val parsedBase = MediaFilenameParser.parse(rawFilename)
        val effectiveQuery = manualQuery?.trim()?.takeIf { it.isNotBlank() } ?: parsedBase.cleanTitle
        val effectiveSeason = seasonOverride ?: parsedBase.season
        val effectiveEpisode = episodeOverride ?: parsedBase.episode
        val isSeries = effectiveSeason != null && effectiveEpisode != null

        val parsed = parsedBase.copy(
            cleanTitle = effectiveQuery,
            season = effectiveSeason,
            episode = effectiveEpisode,
            isSeries = isSeries
        )

        val hashInfo = if (videoUri != null) OpenSubtitlesHasher.compute(context, videoUri) else null

        val titleMatches = if (forcedTitleMatch != null) {
            listOf(forcedTitleMatch)
        } else {
            resolveImdbTitles(effectiveQuery, parsed.year, isSeries)
        }
        val selectedTitle = forcedTitleMatch ?: titleMatches.firstOrNull()

        val allResults = coroutineScope {
            val osV3Deferred = async {
                selectedTitle?.let {
                    fetchFromOpenSubtitlesV3(it, parsed, hashInfo, languageIso3)
                } ?: emptyList()
            }
            val yifyDeferred = async {
                if (selectedTitle != null && !isSeries) {
                    fetchFromYifySubtitles(selectedTitle.imdbId, languageIso3)
                } else emptyList()
            }
            val osRestDeferred = async {
                if (settings.openSubtitlesApiKey.isNotBlank()) {
                    fetchFromOpenSubtitlesRestApi(
                        apiKey = settings.openSubtitlesApiKey,
                        title = selectedTitle,
                        parsed = parsed,
                        hashInfo = hashInfo,
                        languageIso3 = languageIso3
                    )
                } else emptyList()
            }
            val subDlDeferred = async {
                if (settings.subDlApiKey.isNotBlank()) {
                    fetchFromSubDlApi(
                        apiKey = settings.subDlApiKey,
                        title = selectedTitle,
                        parsed = parsed,
                        languageIso3 = languageIso3
                    )
                } else emptyList()
            }

            osV3Deferred.await() + yifyDeferred.await() + osRestDeferred.await() + subDlDeferred.await()
        }

        val scored = allResults
            .distinctBy { "${it.provider}:${it.downloadUrl}:${it.fileName}" }
            .map { scoreCandidate(it, parsed, languageIso3, videoFps) }
            .sortedByDescending { it.matchScore }

        val errorMsg = when {
            scored.isNotEmpty() -> null
            selectedTitle == null -> "No movie/show matched \"$effectiveQuery\". Try shortening the title or adjusting Season/Episode."
            else -> "No subtitles found for \"${selectedTitle.title}\" in ${languageIso3.uppercase()}. Try switching language or checking your connection."
        }

        SubtitleSearchBundle(
            parsedQuery = parsed,
            titleMatches = titleMatches,
            selectedTitle = selectedTitle,
            candidates = scored,
            hashComputed = hashInfo?.openSubtitlesHash,
            errorMessage = errorMsg
        )
    }

    suspend fun downloadSubtitle(
        candidate: OnlineSubtitleCandidate,
        videoKey: String,
        settings: AppSettings
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val finalUrl = if (candidate.provider == "OpenSubtitles API" && candidate.openSubtitlesFileId != null) {
                resolveOpenSubtitlesDownloadLink(settings.openSubtitlesApiKey, candidate.openSubtitlesFileId)
            } else {
                candidate.downloadUrl
            }

            val request = Request.Builder()
                .url(finalUrl)
                .header("User-Agent", userAgent)
                .build()

            val bytes = client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    error("Subtitle download failed (HTTP ${response.code})")
                }
                response.body?.byteStream()?.use { SrtParser.readSubtitle(it) } ?: error("Empty subtitle response")
            }

            val rawSrtBytes = extractSrtBytesIfArchived(bytes, candidate.isZipArchive || finalUrl.endsWith(".zip", true))
            val utf8Text = SrtParser.decodeBytesToUtf8(rawSrtBytes)
            val parsedCues = SrtParser.parseText(utf8Text)
            if (parsedCues.isEmpty()) {
                error("Downloaded file did not contain readable SRT subtitle cues.")
            }

            val dir = File(context.filesDir, "subtitles").apply { mkdirs() }
            val cleanId = candidate.id.take(16).replace(safeIdRegex, "")
            val safeName = "${videoKey.hashCode().toUInt()}_${candidate.language}_$cleanId.srt"
            val outFile = File(dir, safeName)
            outFile.writeText(utf8Text, StandardCharsets.UTF_8)
            outFile
        }
    }

    private fun resolveImdbTitles(query: String, yearHint: Int?, preferSeries: Boolean): List<TitleMatch> {
        val matches = mutableListOf<TitleMatch>()

        runCatching {
            val encoded = URLEncoder.encode(query.lowercase(), "UTF-8").replace("+", "%20")
            val url = "https://v3.sg.media-imdb.com/suggestion/x/$encoded.json"
            val req = Request.Builder().url(url).header("User-Agent", userAgent).build()
            client.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) {
                    val body = resp.body?.string().orEmpty()
                    val root = JsonParser.parseString(body).asJsonObject
                    val arr = root.safeArray("d") ?: return@use
                    for (el in arr) {
                        if (!el.isJsonObject) continue
                        val obj = el.asJsonObject
                        val id = obj.safeString("id") ?: continue
                        if (!id.startsWith("tt")) continue
                        val title = obj.safeString("l") ?: continue
                        val qid = obj.safeString("qid")?.lowercase().orEmpty()
                        val isTv = qid.contains("tv") || qid.contains("series") || qid.contains("mini")
                        val y = obj.safeInt("y")
                        val poster = obj.safeObj("i")?.safeString("imageUrl")
                        matches.add(TitleMatch(id, title, y, isTv, poster))
                    }
                }
            }
        }

        if (matches.isEmpty()) {
            runCatching {
                val type = if (preferSeries) "series" else "movie"
                val encoded = URLEncoder.encode(query, "UTF-8")
                val url = "https://v3-cinemeta.strem.io/catalog/$type/top/search=$encoded.json"
                val req = Request.Builder().url(url).header("User-Agent", userAgent).build()
                client.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val root = JsonParser.parseString(resp.body?.string().orEmpty()).asJsonObject
                        val metas = root.safeArray("metas") ?: return@use
                        for (el in metas) {
                            if (!el.isJsonObject) continue
                            val obj = el.asJsonObject
                            val id = obj.safeString("imdb_id") ?: obj.safeString("id") ?: continue
                            if (!id.startsWith("tt")) continue
                            val name = obj.safeString("name") ?: continue
                            val year = obj.safeString("releaseInfo")?.take(4)?.toIntOrNull()
                            val poster = obj.safeString("poster")
                            matches.add(TitleMatch(id, name, year, preferSeries, poster))
                        }
                    }
                }
            }
        }

        return matches.distinctBy { it.imdbId }.sortedByDescending { m ->
            var score = 0
            if (m.isSeries == preferSeries) score += 30
            if (yearHint != null && m.year == yearHint) score += 40
            if (m.title.equals(query, ignoreCase = true)) score += 25
            score
        }.take(6)
    }

    private fun fetchFromOpenSubtitlesV3(
        title: TitleMatch,
        parsed: ParsedMediaQuery,
        hashInfo: VideoHashInfo?,
        languageIso3: String
    ): List<OnlineSubtitleCandidate> {
        val list = mutableListOf<OnlineSubtitleCandidate>()
        runCatching {
            val type = if (parsed.isSeries) "series" else "movie"
            val idPart = if (parsed.isSeries) {
                "${title.imdbId}:${parsed.season}:${parsed.episode}"
            } else {
                title.imdbId
            }

            val extra = buildList {
                if (hashInfo != null) {
                    add("videoHash=${hashInfo.openSubtitlesHash}")
                    add("videoSize=${hashInfo.fileSize}")
                }
            }.joinToString("&")

            val url = if (extra.isNotBlank()) {
                "https://opensubtitles-v3.strem.io/subtitles/$type/$idPart/$extra.json"
            } else {
                "https://opensubtitles-v3.strem.io/subtitles/$type/$idPart.json"
            }

            val req = Request.Builder().url(url).header("User-Agent", userAgent).build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use
                val body = resp.body?.string().orEmpty()
                val root = JsonParser.parseString(body).asJsonObject
                val subs = root.safeArray("subtitles") ?: return@use

                for (el in subs) {
                    if (!el.isJsonObject) continue
                    val obj = el.asJsonObject
                    val lang = obj.safeString("lang")?.lowercase().orEmpty()
                    if (languageIso3 != "all" && !langMatches(lang, languageIso3)) continue

                    val subUrl = obj.safeString("url") ?: continue
                    val id = obj.safeString("id") ?: subUrl.hashCode().toString()
                    val fileName = obj.safeString("subtitleFileName")
                        ?: obj.safeString("movieReleaseName")
                        ?: "${title.title}.$lang.srt"
                    val releaseName = obj.safeString("movieReleaseName") ?: fileName
                    val group = obj.safeString("releaseGroup")?.takeIf { it.isNotBlank() }
                    val fpsMilli = obj.safeLong("fpsMilli") ?: 0L
                    val fps = if (fpsMilli > 1000L) fpsMilli / 1000.0 else null
                    val matchType = obj.safeString("m").orEmpty()

                    list.add(
                        OnlineSubtitleCandidate(
                            id = id,
                            provider = "OpenSubtitles v3",
                            fileName = fileName,
                            releaseName = releaseName,
                            language = lang.ifBlank { languageIso3 },
                            downloadUrl = subUrl,
                            isZipArchive = false,
                            isHashMatch = matchType.equals("h", ignoreCase = true),
                            fps = fps,
                            releaseGroup = group
                        )
                    )
                }
            }
        }
        return list
    }

    private fun fetchFromYifySubtitles(imdbId: String, languageIso3: String): List<OnlineSubtitleCandidate> {
        val list = mutableListOf<OnlineSubtitleCandidate>()
        val targetLangName = iso3ToEnglishName(languageIso3).lowercase()
        val domains = listOf("https://yifysubtitles.ch", "https://yts-subs.com")

        for (base in domains) {
            val found = runCatching {
                val req = Request.Builder()
                    .url("$base/movie-imdb/$imdbId")
                    .header("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36")
                    .build()
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use false
                    val html = resp.body?.string().orEmpty()
                    for (m in yifyRowRegex.findAll(html)) {
                        val subId = m.groupValues[1]
                        val langName = m.groupValues[2].trim()
                        val pagePath = m.groupValues[3].trim()
                        val release = m.groupValues[4].trim()
                        if (languageIso3 != "all" && !langName.lowercase().contains(targetLangName)) continue

                        val slug = pagePath.removePrefix("/subtitles/").trim('/')
                        val zipUrl = "$base/subtitle/$slug.zip"
                        list.add(
                            OnlineSubtitleCandidate(
                                id = "yify_$subId",
                                provider = "YIFY Subs",
                                fileName = "$release.srt",
                                releaseName = release,
                                language = languageIso3,
                                downloadUrl = zipUrl,
                                isZipArchive = true
                            )
                        )
                    }
                    list.isNotEmpty()
                }
            }.getOrDefault(false)
            if (found) break
        }
        return list.take(12)
    }

    private fun fetchFromOpenSubtitlesRestApi(
        apiKey: String,
        title: TitleMatch?,
        parsed: ParsedMediaQuery,
        hashInfo: VideoHashInfo?,
        languageIso3: String
    ): List<OnlineSubtitleCandidate> {
        val list = mutableListOf<OnlineSubtitleCandidate>()
        runCatching {
            val iso2 = iso3ToIso2(languageIso3)
            val params = buildList {
                if (hashInfo != null) add("moviehash=${hashInfo.openSubtitlesHash}")
                if (title != null) add("imdb_id=${title.imdbId.removePrefix("tt")}")
                add("query=${URLEncoder.encode(parsed.cleanTitle, "UTF-8")}")
                if (parsed.isSeries) {
                    add("season_number=${parsed.season}")
                    add("episode_number=${parsed.episode}")
                }
                if (languageIso3 != "all") add("languages=$iso2")
            }.joinToString("&")

            val req = Request.Builder()
                .url("https://api.opensubtitles.com/api/v1/subtitles?$params")
                .header("Api-Key", apiKey)
                .header("User-Agent", userAgent)
                .header("Accept", "application/json")
                .build()

            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use
                val root = JsonParser.parseString(resp.body?.string().orEmpty()).asJsonObject
                val data = root.safeArray("data") ?: return@use
                for (el in data) {
                    if (!el.isJsonObject) continue
                    val item = el.asJsonObject
                    val attrs = item.safeObj("attributes") ?: continue
                    val files = attrs.safeArray("files") ?: continue
                    if (files.size() == 0 || !files[0].isJsonObject) continue
                    val firstFile = files[0].asJsonObject
                    val fileId = firstFile.safeLong("file_id") ?: continue
                    val fileName = firstFile.safeString("file_name") ?: "${parsed.cleanTitle}.srt"
                    val release = attrs.safeString("release") ?: fileName
                    val fps = attrs.safeDouble("fps")?.takeIf { it > 0 }
                    val hashMatch = attrs.safeBoolean("moviehash_match") ?: false

                    list.add(
                        OnlineSubtitleCandidate(
                            id = "osapi_$fileId",
                            provider = "OpenSubtitles API",
                            fileName = fileName,
                            releaseName = release,
                            language = languageIso3,
                            downloadUrl = "https://api.opensubtitles.com/api/v1/download",
                            isHashMatch = hashMatch,
                            fps = fps,
                            openSubtitlesFileId = fileId
                        )
                    )
                }
            }
        }
        return list
    }

    private fun resolveOpenSubtitlesDownloadLink(apiKey: String, fileId: Long): String {
        val json = """{"file_id":$fileId}""".toRequestBody("application/json".toMediaType())
        val req = Request.Builder()
            .url("https://api.opensubtitles.com/api/v1/download")
            .post(json)
            .header("Api-Key", apiKey)
            .header("User-Agent", userAgent)
            .header("Accept", "application/json")
            .build()
        return client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("OpenSubtitles download auth failed (${resp.code})")
            val root = JsonParser.parseString(resp.body?.string().orEmpty()).asJsonObject
            root.safeString("link") ?: error("Missing download link in OpenSubtitles response")
        }
    }

    private fun fetchFromSubDlApi(
        apiKey: String,
        title: TitleMatch?,
        parsed: ParsedMediaQuery,
        languageIso3: String
    ): List<OnlineSubtitleCandidate> {
        val list = mutableListOf<OnlineSubtitleCandidate>()
        runCatching {
            val iso2 = iso3ToIso2(languageIso3).uppercase()
            val params = buildList {
                add("api_key=${URLEncoder.encode(apiKey, "UTF-8")}")
                if (title != null) add("imdb_id=${title.imdbId}")
                else add("film_name=${URLEncoder.encode(parsed.cleanTitle, "UTF-8")}")
                if (parsed.isSeries) {
                    add("type=tv")
                    add("season_number=${parsed.season}")
                    add("episode_number=${parsed.episode}")
                } else {
                    add("type=movie")
                }
                if (languageIso3 != "all") add("languages=$iso2")
            }.joinToString("&")

            val req = Request.Builder()
                .url("https://api.subdl.com/api/v1/subtitles?$params")
                .header("User-Agent", userAgent)
                .build()

            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use
                val root = JsonParser.parseString(resp.body?.string().orEmpty()).asJsonObject
                val subs = root.safeArray("subtitles") ?: return@use
                for (el in subs) {
                    if (!el.isJsonObject) continue
                    val obj = el.asJsonObject
                    val subPath = obj.safeString("url") ?: continue
                    val release = obj.safeString("release_name") ?: obj.safeString("name") ?: "subtitle.srt"
                    list.add(
                        OnlineSubtitleCandidate(
                            id = "subdl_${subPath.hashCode()}",
                            provider = "SubDL",
                            fileName = "$release.srt",
                            releaseName = release,
                            language = languageIso3,
                            downloadUrl = "https://dl.subdl.com$subPath",
                            isZipArchive = true
                        )
                    )
                }
            }
        }
        return list
    }

    private fun extractSrtBytesIfArchived(bytes: ByteArray, hintZip: Boolean): ByteArray {
        val isZip = hintZip || (bytes.size >= 4 && bytes[0] == 0x50.toByte() && bytes[1] == 0x4B.toByte())
        if (isZip) {
            runCatching {
                ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
                    var bestEntryBytes: ByteArray? = null
                    var entry = zis.nextEntry
                    while (entry != null) {
                        if (!entry.isDirectory) {
                            val name = entry.name.lowercase()
                            if (name.endsWith(".srt") || name.endsWith(".vtt") || name.endsWith(".ass")) {
                                val content = SrtParser.readSubtitle(zis)
                                if (bestEntryBytes == null || name.endsWith(".srt")) {
                                    bestEntryBytes = content
                                    if (name.endsWith(".srt")) break
                                }
                            }
                        }
                        entry = zis.nextEntry
                    }
                    if (bestEntryBytes != null) return bestEntryBytes
                }
            }
        }

        if (bytes.size >= 2 && bytes[0] == 0x1F.toByte() && bytes[1] == 0x8B.toByte()) {
            return runCatching {
                GZIPInputStream(ByteArrayInputStream(bytes)).use { SrtParser.readSubtitle(it) }
            }.getOrDefault(bytes)
        }
        return bytes
    }

    private fun scoreCandidate(
        c: OnlineSubtitleCandidate,
        parsed: ParsedMediaQuery,
        languageIso3: String,
        videoFps: Double?
    ): OnlineSubtitleCandidate {
        var score = 10
        val reasons = mutableListOf<String>()
        val hay = "${c.releaseName} ${c.fileName}".lowercase()

        if (c.isHashMatch) {
            score += 100
            reasons.add("Exact Hash")
        }
        if (parsed.releaseGroup != null && hay.contains(parsed.releaseGroup.lowercase())) {
            score += 35
            reasons.add("Group Match")
        }
        if (parsed.sourceTag != null && hay.contains(parsed.sourceTag.lowercase())) {
            score += 25
            reasons.add(parsed.sourceTag.uppercase())
        }
        if (parsed.resolutionTag != null && hay.contains(parsed.resolutionTag.lowercase())) {
            score += 10
        }
        if (videoFps != null && c.fps != null && abs(videoFps - c.fps) < 0.08) {
            score += 15
            reasons.add("FPS Match")
        }
        if (langMatches(c.language, languageIso3)) {
            score += 30
        }
        if (hay.contains("cam") && parsed.sourceTag != "cam") {
            score -= 20
        }

        return c.copy(
            matchScore = score,
            matchReason = reasons.joinToString(" • ").ifBlank { c.provider }
        )
    }

    private fun langMatches(actual: String, targetIso3: String): Boolean {
        val a = actual.lowercase()
        val t = targetIso3.lowercase()
        if (a == t) return true
        return iso3ToIso2(t) == a || iso3ToIso2(a) == iso3ToIso2(t)
    }

    private fun iso3ToIso2(iso3: String): String = when (iso3.lowercase()) {
        "eng", "en" -> "en"
        "spa", "es" -> "es"
        "fre", "fra", "fr" -> "fr"
        "ger", "deu", "de" -> "de"
        "ara", "ar" -> "ar"
        "por", "pt" -> "pt"
        "ita", "it" -> "it"
        "rus", "ru" -> "ru"
        "jpn", "ja" -> "ja"
        "kor", "ko" -> "ko"
        "chi", "zho", "zh" -> "zh"
        "hin", "hi" -> "hi"
        "tur", "tr" -> "tr"
        "dut", "nld", "nl" -> "nl"
        "pol", "pl" -> "pl"
        "ind", "id" -> "id"
        else -> iso3.take(2)
    }

    private fun iso3ToEnglishName(iso3: String): String = when (iso3.lowercase()) {
        "eng" -> "English"
        "spa" -> "Spanish"
        "fre" -> "French"
        "ger" -> "German"
        "ara" -> "Arabic"
        "por" -> "Portuguese"
        "ita" -> "Italian"
        "rus" -> "Russian"
        "jpn" -> "Japanese"
        "kor" -> "Korean"
        "chi" -> "Chinese"
        "hin" -> "Hindi"
        "tur" -> "Turkish"
        "dut" -> "Dutch"
        "pol" -> "Polish"
        "ind" -> "Indonesian"
        else -> "English"
    }

    // Null-safe Gson helpers (never throw on JsonNull or type mismatch)
    private fun JsonObject.safeString(key: String): String? =
        get(key)?.takeIf { it.isJsonPrimitive }?.asString

    private fun JsonObject.safeInt(key: String): Int? =
        runCatching { get(key)?.takeIf { it.isJsonPrimitive }?.asInt }.getOrNull()

    private fun JsonObject.safeLong(key: String): Long? =
        runCatching { get(key)?.takeIf { it.isJsonPrimitive }?.asLong }.getOrNull()

    private fun JsonObject.safeDouble(key: String): Double? =
        runCatching { get(key)?.takeIf { it.isJsonPrimitive }?.asDouble }.getOrNull()

    private fun JsonObject.safeBoolean(key: String): Boolean? =
        runCatching { get(key)?.takeIf { it.isJsonPrimitive }?.asBoolean }.getOrNull()

    private fun JsonObject.safeObj(key: String): JsonObject? =
        get(key)?.takeIf { it.isJsonObject }?.asJsonObject

    private fun JsonObject.safeArray(key: String): JsonArray? =
        get(key)?.takeIf { it.isJsonArray }?.asJsonArray
}
