package com.vlcxplayer.app.data.subtitle

import android.content.Context
import android.net.Uri
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.vlcxplayer.app.data.local.AppSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Response
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.io.IOException
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.coroutines.resumeWithException

class OnlineSubtitleRepository(private val context: Context) {

    companion object {
        private val yifyRowStartRegex = Regex(
            """<tr[^>]*data-id="(\d+)"[^>]*>""",
            RegexOption.IGNORE_CASE
        )
        private val yifyLangRegex = Regex(
            """<span[^>]*class="[^"]*\bsub-lang\b[^"]*"[^>]*>([^<]+)</span>""",
            RegexOption.IGNORE_CASE
        )
        private val yifyLinkRegex = Regex(
            """<a[^>]+href="(/subtitles/[^"]+)"[^>]*>(?:(?!</a>).)*?</span>\s*([^<]+)</a>""",
            setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)
        )

        /** Build the searched/selected title used to rank files inside downloaded archives. */
        internal fun buildArchiveVideoName(
            title: String,
            year: Int?,
            isSeries: Boolean,
            season: Int?,
            episode: Int?
        ): String? {
            val cleanTitle = title.trim()
                .replace('/', ' ')
                .replace('\\', ' ')
                .replace(Regex("""\s+"""), " ")
                .trim()
            if (cleanTitle.isBlank()) return null
            val yearSuffix = year?.let { ".$it" }.orEmpty()
            return if (isSeries) {
                if (season == null || episode == null) return null
                "$cleanTitle$yearSuffix.S${season.toString().padStart(2, '0')}E${episode.toString().padStart(2, '0')}.mkv"
            } else {
                "$cleanTitle$yearSuffix.mkv"
            }
        }
    }

    private val client = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private data class ProviderSearch(
        val candidates: List<OnlineSubtitleCandidate> = emptyList(),
        val failure: SubtitleProviderFailure? = null
    )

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
        val effectiveQuery = forcedTitleMatch?.title ?: manualQuery?.trim()?.takeIf { it.isNotBlank() } ?: parsedBase.cleanTitle
        val effectiveSeason = if (forcedTitleMatch?.isSeries == false) null else seasonOverride ?: parsedBase.season
        val effectiveEpisode = if (forcedTitleMatch?.isSeries == false) null else episodeOverride ?: parsedBase.episode
        val hasEpisodeNumber = effectiveSeason != null && effectiveEpisode != null
        val isSeries = forcedTitleMatch?.isSeries ?: (parsedBase.isSeries || hasEpisodeNumber)

        val lookup = parsedBase.copy(
            cleanTitle = effectiveQuery,
            season = effectiveSeason,
            episode = effectiveEpisode,
            isSeries = isSeries
        )

        val titleMatches = if (forcedTitleMatch != null) {
            listOf(forcedTitleMatch)
        } else {
            resolveImdbTitles(effectiveQuery, lookup.year, isSeries)
        }
        val selectedTitle = forcedTitleMatch ?: if (isSeries) titleMatches.firstOrNull { it.isSeries } else titleMatches.firstOrNull()
        val parsed = lookup.copy(isSeries = isSeries || selectedTitle?.isSeries == true)
        if (OnlineSubtitleSupport.needsEpisodeNumbers(parsed.isSeries, effectiveSeason, effectiveEpisode)) {
            val name = selectedTitle?.title ?: effectiveQuery
            return@withContext SubtitleSearchBundle(
                parsedQuery = parsed, titleMatches = titleMatches, selectedTitle = selectedTitle,
                candidates = emptyList(), hashComputed = null,
                errorMessage = "Enter the season and episode to find subtitles for \"$name\"."
            )
        }

        val hashInfo = if (videoUri != null) OpenSubtitlesHasher.compute(context, videoUri) else null

        val (allResults, providerFailure) = coroutineScope {
            val osV3Deferred = async {
                selectedTitle?.let {
                    fetchFromOpenSubtitlesV3(it, parsed, hashInfo, languageIso3)
                } ?: emptyList()
            }
            val yifyDeferred = async {
                if (selectedTitle != null && !parsed.isSeries) {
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
                } else ProviderSearch()
            }
            val subDlDeferred = async {
                if (settings.subDlApiKey.isNotBlank()) {
                    fetchFromSubDlApi(
                        apiKey = settings.subDlApiKey,
                        title = selectedTitle,
                        parsed = parsed,
                        languageIso3 = languageIso3
                    )
                } else ProviderSearch()
            }

            val rest = osRestDeferred.await()
            val subDl = subDlDeferred.await()
            val failure = rest.failure?.takeIf { it != SubtitleProviderFailure.EMPTY }
                ?: subDl.failure?.takeIf { it != SubtitleProviderFailure.EMPTY }
                ?: rest.failure
                ?: subDl.failure
            (osV3Deferred.await() + yifyDeferred.await() + rest.candidates + subDl.candidates) to failure
        }

        val archiveTitle = selectedTitle?.title?.takeIf { it.isNotBlank() } ?: effectiveQuery
        val archiveYear = selectedTitle?.year ?: parsed.year
        val archiveVideoName = buildArchiveVideoName(
            title = archiveTitle,
            year = archiveYear,
            isSeries = parsed.isSeries,
            season = effectiveSeason,
            episode = effectiveEpisode
        )
        val scored = OnlineSubtitleSupport.rankAndDeduplicate(
            allResults.filterNot { OnlineSubtitleSupport.isUnsupportedArchive(it.fileName) ||
                OnlineSubtitleSupport.isUnsupportedArchive(it.downloadUrl) }
                .map { scoreCandidate(it.copy(archiveVideoName = archiveVideoName), parsed, languageIso3, videoFps) }
        )

        val errorMsg = when {
            scored.isNotEmpty() -> null
            providerFailure != null && providerFailure != SubtitleProviderFailure.EMPTY -> providerFailure.userMessage
            selectedTitle == null -> "No movie/show matched \"$effectiveQuery\". Try shortening the title or adjusting Season/Episode."
            else -> "No subtitles found for \"${selectedTitle.title}\" in ${languageIso3.uppercase(Locale.ROOT)}. Try switching language or checking your connection."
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

    /** No automatic requests are made for a stream or ambiguous episode. */
    suspend fun findAutomaticSubtitle(
        videoUri: Uri,
        preferredLanguage: String,
        settings: AppSettings,
        videoFilename: String? = null
    ): OnlineSubtitleCandidate? {
        if (!settings.autoFetchOnlineSubtitles || videoUri.scheme?.lowercase(Locale.ROOT) !in setOf("content", "file")) return null
        val language = OnlineSubtitleSupport.languageKey(preferredLanguage)
        if (language.isBlank() || language == "all") return null
        val hash = OpenSubtitlesHasher.compute(context, videoUri)?.openSubtitlesHash
        currentCoroutineContext().ensureActive()
        val cacheKey = hash?.let { SubtitleAssetStore.automaticMatchKey(it, language) }
        if (cacheKey != null) {
            val reused = withContext(Dispatchers.IO) {
                val file = SubtitleAssetStore(context.filesDir).reuseAutomatic(cacheKey) ?: return@withContext null
                cancellationAware {
                    val bytes = file.inputStream().use { SrtParser.readSubtitle(it) }
                    file.takeIf { OnlineSubtitleSupport.normalizeDownload(bytes, language) != null }
                }.getOrNull()
            }
            if (reused != null) return OnlineSubtitleCandidate(
                id = cacheKey, provider = "Saved online subtitle", fileName = "Saved subtitle.${reused.extension}",
                releaseName = "", language = language, downloadUrl = "", automaticCacheKey = cacheKey
            )
        }
        val key = validateApiKey(settings.openSubtitlesApiKey) ?: return null
        suspend fun lookup(selector: String): OnlineSubtitleCandidate? {
            val request = Request.Builder()
                .url("https://api.opensubtitles.com/api/v1/subtitles?$selector&languages=${URLEncoder.encode(language, "UTF-8")}")
                .header("Api-Key", key)
                .header("User-Agent", userAgent)
                .header("Accept", "application/json")
                .build()
            val call = client.newCall(request).apply { timeout().timeout(4, TimeUnit.SECONDS) }
            return call.awaitParsed { response ->
                if (!response.isSuccessful) throw SubtitleProviderException(SubtitleProviderFailure.fromHttp(response.code))
                val root = JsonParser.parseString(readProviderText(response.body)).asJsonObject
                if (root.safeInt("total_pages") != 1) return@awaitParsed null
                val candidates = readOpenSubtitlesCandidates(root, "Subtitle", "")
                OnlineSubtitleSupport.chooseAutomaticCandidate(
                    if (selector.startsWith("moviehash=")) candidates.filter { it.isHashMatch } else candidates,
                    preferredLanguage, videoFilename
                )
            }
        }
        val exact = hash?.let { lookup("moviehash=$it") }
        if (exact != null) return exact.copy(automaticCacheKey = cacheKey)
        if (!settings.autoFetchTitleFallback || videoFilename.isNullOrBlank()) return null
        val target = MediaFilenameParser.parse(videoFilename)
        if (target.cleanTitle.isBlank() ||
            OnlineSubtitleSupport.needsEpisodeNumbers(target.isSeries, target.season, target.episode)) return null
        val query = buildList {
            add("query=${URLEncoder.encode(target.cleanTitle, "UTF-8")}")
            target.year?.let { add("year=$it") }
            if (target.isSeries) {
                add("type=episode")
                add("season_number=${target.season}")
                add("episode_number=${target.episode}")
            } else add("type=movie")
        }.joinToString("&")
        return lookup(query)?.copy(automaticCacheKey = cacheKey)
    }

    private suspend fun <T> Call.awaitParsed(parse: (Response) -> T): T = suspendCancellableCoroutine { result ->
        result.invokeOnCancellation { cancel() }
        enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                result.resumeWithException(SubtitleProviderException(SubtitleProviderFailure.NETWORK))
            }
            override fun onResponse(call: Call, response: Response) {
                val parsed = response.use {
                    try { Result.success(parse(it)) }
                    catch (cancelled: CancellationException) { Result.failure(cancelled) }
                    catch (typed: SubtitleProviderException) { Result.failure(typed) }
                    catch (_: IOException) { Result.failure(SubtitleProviderException(SubtitleProviderFailure.NETWORK)) }
                    catch (_: Exception) { Result.failure(SubtitleProviderException(SubtitleProviderFailure.SERVICE)) }
                }
                result.resumeWith(parsed)
            }
        })
    }

    suspend fun downloadSubtitle(
        candidate: OnlineSubtitleCandidate,
        videoTitle: String,
        settings: AppSettings,
        persistent: Boolean = true
    ): Result<File> = withContext(Dispatchers.IO) {
        cancellationAware {
            val store = SubtitleAssetStore(context.filesDir)
            if (candidate.downloadUrl.isEmpty() && candidate.automaticCacheKey != null) {
                return@cancellationAware store.reuseAutomatic(candidate.automaticCacheKey)
                    ?: throw SubtitleProviderException(SubtitleProviderFailure.EMPTY)
            }
            val finalUrl = if (candidate.provider == "OpenSubtitles API" && candidate.openSubtitlesFileId != null) {
                resolveOpenSubtitlesDownloadLink(settings.openSubtitlesApiKey, candidate.openSubtitlesFileId)
            } else {
                candidate.downloadUrl
            }

            val request = Request.Builder()
                .url(finalUrl)
                .header("User-Agent", userAgent)
                .build()

            val bytes = client.newCall(request).awaitParsed { response ->
                if (!response.isSuccessful) throw SubtitleProviderException(SubtitleProviderFailure.fromHttp(response.code))
                response.body?.byteStream()?.use { SubtitlePack.readDownload(it) }
                    ?: throw SubtitleProviderException(SubtitleProviderFailure.EMPTY)
            }

            val rawBytes = SubtitlePack.extract(bytes, candidate.archiveVideoName ?: videoTitle, candidate.language, context.cacheDir) {
                OnlineSubtitleSupport.normalizeDownload(it, candidate.language) != null
            }
            val (utf8Text, ext) = OnlineSubtitleSupport.normalizeDownload(rawBytes, candidate.language)
                ?: error("The download did not contain a supported text subtitle.")
            currentCoroutineContext().ensureActive()
            store.saveDownload(utf8Text, ext, persistent || candidate.automaticCacheKey == null, candidate.automaticCacheKey)
        }
    }

    private suspend fun resolveImdbTitles(query: String, yearHint: Int?, preferSeries: Boolean): List<TitleMatch> {
        val matches = mutableListOf<TitleMatch>()

        cancellationAware {
            val encoded = URLEncoder.encode(query.lowercase(Locale.ROOT), "UTF-8").replace("+", "%20")
            val url = "https://v3.sg.media-imdb.com/suggestion/x/$encoded.json"
            val req = Request.Builder().url(url).header("User-Agent", userAgent).build()
            client.newCall(req).awaitParsed { resp ->
                if (resp.isSuccessful) {
                    val body = readProviderText(resp.body)
                    val root = JsonParser.parseString(body).asJsonObject
                    val arr = root.safeArray("d") ?: return@awaitParsed
                    for (el in arr) {
                        if (!el.isJsonObject) continue
                        val obj = el.asJsonObject
                        val id = obj.safeString("id") ?: continue
                        if (!id.startsWith("tt")) continue
                        val title = obj.safeString("l") ?: continue
                        val qid = obj.safeString("qid")?.lowercase(Locale.ROOT).orEmpty()
                        val isTv = OnlineSubtitleSupport.imdbIsSeries(qid)
                        val y = obj.safeInt("y")
                        val poster = obj.safeObj("i")?.safeString("imageUrl")
                        matches.add(TitleMatch(id, title, y, isTv, poster))
                    }
                }
            }
        }

        if (matches.isEmpty()) {
            cancellationAware {
                val type = if (preferSeries) "series" else "movie"
                val encoded = URLEncoder.encode(query, "UTF-8").replace("+", "%20")
                val url = "https://v3-cinemeta.strem.io/catalog/$type/top/search=$encoded.json"
                val req = Request.Builder().url(url).header("User-Agent", userAgent).build()
                client.newCall(req).awaitParsed { resp ->
                    if (resp.isSuccessful) {
                        val root = JsonParser.parseString(readProviderText(resp.body)).asJsonObject
                        val metas = root.safeArray("metas") ?: return@awaitParsed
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
            if (m.title.equals(query, ignoreCase = true)) score += 100
            score
        }.take(6)
    }

    private suspend fun fetchFromOpenSubtitlesV3(
        title: TitleMatch,
        parsed: ParsedMediaQuery,
        hashInfo: VideoHashInfo?,
        languageIso3: String
    ): List<OnlineSubtitleCandidate> {
        val list = mutableListOf<OnlineSubtitleCandidate>()
        cancellationAware {
            val type = if (parsed.isSeries) "series" else "movie"
            val idPart = if (parsed.isSeries) OnlineSubtitleSupport.stremioId(title.imdbId, parsed.season, parsed.episode)
                else title.imdbId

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
            client.newCall(req).awaitParsed { resp ->
                if (!resp.isSuccessful) return@awaitParsed
                val body = readProviderText(resp.body)
                val root = JsonParser.parseString(body).asJsonObject
                val subs = root.safeArray("subtitles") ?: return@awaitParsed

                for (el in subs) {
                    if (!el.isJsonObject) continue
                    val obj = el.asJsonObject
                    val lang = obj.safeString("lang")?.lowercase(Locale.ROOT).orEmpty()
                    if (languageIso3 != "all" && !langMatches(lang, languageIso3)) continue

                    val subUrl = obj.safeString("url") ?: continue
                    val id = obj.safeString("id") ?: subUrl.hashCode().toString()
                    val knownFileName = obj.safeString("subtitleFileName") ?: obj.safeString("movieReleaseName")
                    val fileName = knownFileName ?: "${title.title}.$lang.srt"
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
                            releaseGroup = group,
                            hearingImpaired = obj.safeBoolean("hearing_impaired") ?: false,
                            forced = obj.safeBoolean("foreign_parts_only") ?: false,
                            aiTranslated = obj.safeBoolean("ai_translated") ?: false,
                            nameInferred = knownFileName == null
                        )
                    )
                }
            }
        }
        return list
    }

    private suspend fun fetchFromYifySubtitles(imdbId: String, languageIso3: String): List<OnlineSubtitleCandidate> {
        val list = mutableListOf<OnlineSubtitleCandidate>()
        val domains = listOf("https://yifysubtitles.ch", "https://yts-subs.com")

        for (base in domains) {
            val found = cancellationAware {
                val req = Request.Builder()
                    .url("$base/movie-imdb/$imdbId")
                    .header("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36")
                    .build()
                client.newCall(req).awaitParsed { resp ->
                    if (!resp.isSuccessful) return@awaitParsed false
                    val html = readProviderText(resp.body)
                    for (rowStart in yifyRowStartRegex.findAll(html)) {
                        val subId = rowStart.groupValues[1]
                        val contentStart = rowStart.range.last + 1
                        val rowEnd = html.indexOf("</tr>", contentStart, ignoreCase = true)
                        if (rowEnd < 0) continue
                        val row = html.substring(contentStart, rowEnd)
                        if (yifyRowStartRegex.find(row) != null) continue
                        val langMatch = yifyLangRegex.find(row) ?: continue
                        val linkMatch = yifyLinkRegex.find(row) ?: continue
                        val langName = OnlineSubtitleSupport.decodeHtml(langMatch.groupValues[1].trim())
                        val pagePath = linkMatch.groupValues[1].trim()
                        val release = OnlineSubtitleSupport.decodeHtml(linkMatch.groupValues[2].trim())
                        if (languageIso3 != "all" && !langMatches(langName, languageIso3)) continue

                        val slug = pagePath.removePrefix("/subtitles/").trim('/')
                        val zipUrl = "$base/subtitle/$slug.zip"
                        list.add(
                            OnlineSubtitleCandidate(
                                id = "yify_$subId",
                                provider = "YIFY Subs",
                                fileName = OnlineSubtitleSupport.normalizeFileName(release),
                                releaseName = release,
                                language = OnlineSubtitleSupport.languageKey(langName),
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
        return list
    }

    private suspend fun fetchFromOpenSubtitlesRestApi(
        apiKey: String,
        title: TitleMatch?,
        parsed: ParsedMediaQuery,
        hashInfo: VideoHashInfo?,
        languageIso3: String
    ): ProviderSearch {
        val cleanKey = validateApiKey(apiKey)
            ?: return ProviderSearch(emptyList(), SubtitleProviderFailure.AUTHENTICATION)
        val list = mutableListOf<OnlineSubtitleCandidate>()
        var issue: SubtitleProviderFailure? = null
        cancellationAware {
            val iso2 = iso3ToIso2(languageIso3)
            val params = buildList {
                if (hashInfo != null) add("moviehash=${hashInfo.openSubtitlesHash}")
                if (title != null) add("imdb_id=${title.imdbId.removePrefix("tt")}")
                if (hashInfo == null && title == null && parsed.cleanTitle.isNotBlank()) {
                    add("query=${URLEncoder.encode(parsed.cleanTitle, "UTF-8")}")
                }
                if (parsed.isSeries && parsed.season != null && parsed.episode != null) {
                    add("season_number=${parsed.season}")
                    add("episode_number=${parsed.episode}")
                }
                if (languageIso3 != "all") add("languages=$iso2")
            }.joinToString("&")

            // Search popular and recent releases within one overall time budget.
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(9)
            val pageLimits = mutableMapOf<String, Int>()
            for ((order, page) in OnlineSubtitleSupport.openSubtitlesPages) {
                if (page > (pageLimits[order] ?: Int.MAX_VALUE)) continue
                val remaining = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime())
                if (remaining <= 0) break
                val req = Request.Builder()
                    .url("https://api.opensubtitles.com/api/v1/subtitles?$params&order_by=$order&order_direction=desc&page=$page")
                    .header("Api-Key", cleanKey)
                    .header("User-Agent", userAgent)
                    .header("Accept", "application/json")
                    .build()

                val call = client.newCall(req)
                call.timeout().timeout(minOf(4_000L, remaining), TimeUnit.MILLISECONDS)
                try {
                    val (totalPages, candidates) = call.awaitParsed { resp ->
                        if (!resp.isSuccessful) throw SubtitleProviderException(SubtitleProviderFailure.fromHttp(resp.code))
                        val root = JsonParser.parseString(readProviderText(resp.body)).asJsonObject
                        (root.safeInt("total_pages") ?: page) to readOpenSubtitlesCandidates(root, parsed.cleanTitle, languageIso3)
                    }
                    list += candidates
                    pageLimits[order] = totalPages
                } catch (failure: SubtitleProviderException) {
                    issue = failure.failure
                    if (issue == SubtitleProviderFailure.AUTHENTICATION || issue == SubtitleProviderFailure.QUOTA) break
                    pageLimits[order] = 0
                }
            }
        }
        return ProviderSearch(list, issue ?: SubtitleProviderFailure.EMPTY.takeIf { list.isEmpty() })
    }

    private fun readOpenSubtitlesCandidates(root: JsonObject, fallbackTitle: String, fallbackLanguage: String): List<OnlineSubtitleCandidate> {
        val data = root.safeArray("data") ?: return emptyList()
        return buildList {
            for (el in data) {
                if (!el.isJsonObject) continue
                val attrs = el.asJsonObject.safeObj("attributes") ?: continue
                val files = attrs.safeArray("files") ?: continue
                for (file in files) {
                    if (!file.isJsonObject) continue
                    val metadata = file.asJsonObject
                    val fileId = metadata.safeLong("file_id") ?: continue
                    val knownFileName = metadata.safeString("file_name")
                    val fileName = knownFileName ?: "$fallbackTitle.srt"
                    add(
                        OnlineSubtitleCandidate(
                            id = "osapi_$fileId",
                            provider = "OpenSubtitles API",
                            fileName = fileName,
                            releaseName = attrs.safeString("release") ?: fileName,
                            language = attrs.safeString("language") ?: fallbackLanguage,
                            downloadUrl = "https://api.opensubtitles.com/api/v1/download",
                            isHashMatch = attrs.safeBoolean("moviehash_match") ?: false,
                            fps = attrs.safeDouble("fps")?.takeIf { it > 0 },
                            openSubtitlesFileId = fileId,
                            hearingImpaired = attrs.safeBoolean("hearing_impaired") ?: false,
                            forced = attrs.safeBoolean("foreign_parts_only") ?: false,
                            aiTranslated = attrs.safeBoolean("ai_translated") ?: false,
                            nameInferred = knownFileName == null
                        )
                    )
                }
            }
        }
    }

    private suspend fun resolveOpenSubtitlesDownloadLink(apiKey: String, fileId: Long): String {
        val cleanKey = validateApiKey(apiKey)
            ?: throw SubtitleProviderException(SubtitleProviderFailure.AUTHENTICATION)
        val json = """{"file_id":$fileId}""".toRequestBody("application/json".toMediaType())
        val req = Request.Builder()
            .url("https://api.opensubtitles.com/api/v1/download")
            .post(json)
            .header("Api-Key", cleanKey)
            .header("User-Agent", userAgent)
            .header("Accept", "application/json")
            .build()
        return client.newCall(req).awaitParsed { resp ->
            if (!resp.isSuccessful) throw SubtitleProviderException(SubtitleProviderFailure.fromHttp(resp.code))
            val root = JsonParser.parseString(readProviderText(resp.body)).asJsonObject
            root.safeString("link") ?: throw SubtitleProviderException(SubtitleProviderFailure.EMPTY)
        }
    }

    private suspend fun fetchFromSubDlApi(
        apiKey: String,
        title: TitleMatch?,
        parsed: ParsedMediaQuery,
        languageIso3: String
    ): ProviderSearch {
        val cleanKey = validateApiKey(apiKey)
            ?: return ProviderSearch(emptyList(), SubtitleProviderFailure.AUTHENTICATION)
        val list = mutableListOf<OnlineSubtitleCandidate>()
        var issue: SubtitleProviderFailure? = null
        cancellationAware {
            val iso2 = iso3ToIso2(languageIso3).uppercase(Locale.ROOT)
            val params = buildList {
                add("api_key=${URLEncoder.encode(cleanKey, "UTF-8")}")
                if (title != null) add("imdb_id=${title.imdbId}")
                else add("film_name=${URLEncoder.encode(parsed.cleanTitle, "UTF-8")}")
                if (parsed.isSeries) {
                    add("type=tv")
                    if (parsed.season != null && parsed.episode != null) {
                        add("season_number=${parsed.season}")
                        add("episode_number=${parsed.episode}")
                    }
                } else {
                    add("type=movie")
                }
                if (languageIso3 != "all") add("languages=$iso2")
                add("subs_per_page=30")
            }.joinToString("&")

            val req = Request.Builder()
                .url("https://api.subdl.com/api/v1/subtitles?$params")
                .header("User-Agent", userAgent)
                .build()

            try {
                client.newCall(req).awaitParsed { resp ->
                    if (!resp.isSuccessful) throw SubtitleProviderException(SubtitleProviderFailure.fromHttp(resp.code))
                    val root = JsonParser.parseString(readProviderText(resp.body)).asJsonObject
                    val subs = root.safeArray("subtitles") ?: return@awaitParsed
                    for (el in subs) {
                        if (!el.isJsonObject) continue
                        val obj = el.asJsonObject
                        val subPath = obj.safeString("url")?.takeIf { it.startsWith("/subtitle/") } ?: continue
                        val knownName = obj.safeString("name")
                        val release = obj.safeString("release_name") ?: knownName ?: "subtitle.srt"
                        val extension = subPath.substringBefore('?').substringAfterLast('.', "").lowercase(Locale.ROOT)
                        if (extension in setOf("rar", "7z")) continue
                        list.add(
                            OnlineSubtitleCandidate(
                                id = "subdl_${subPath.hashCode()}",
                                provider = "SubDL",
                                fileName = OnlineSubtitleSupport.normalizeFileName(knownName ?: release),
                                releaseName = release,
                                language = obj.safeString("language") ?: obj.safeString("lang") ?: languageIso3,
                                downloadUrl = "https://dl.subdl.com$subPath",
                                isZipArchive = extension == "zip",
                                fps = obj.safeDouble("fps")?.takeIf { it > 0 },
                                hearingImpaired = obj.safeBoolean("hi") ?: false,
                                forced = obj.safeBoolean("forced") ?: false,
                                aiTranslated = obj.safeBoolean("ai_translated") ?: false,
                                nameInferred = knownName == null && release == "subtitle.srt"
                            )
                        )
                    }
                }
            } catch (failure: SubtitleProviderException) {
                issue = failure.failure
            }
        }
        return ProviderSearch(list, issue ?: SubtitleProviderFailure.EMPTY.takeIf { list.isEmpty() })
    }

    private fun scoreCandidate(
        c: OnlineSubtitleCandidate,
        parsed: ParsedMediaQuery,
        languageIso3: String,
        videoFps: Double?
    ): OnlineSubtitleCandidate {
        var score = 10
        val reasons = mutableListOf<String>()
        val hay = "${c.releaseName} ${c.fileName}".lowercase(Locale.ROOT)

        if (c.isHashMatch) {
            score += 100
            reasons.add("Exact Hash")
        }
        if (parsed.releaseGroup != null && OnlineSubtitleSupport.hasReleaseToken(hay, parsed.releaseGroup)) {
            score += 35
            reasons.add("Group Match")
        }
        if (parsed.sourceTag != null && OnlineSubtitleSupport.hasReleaseToken(hay, parsed.sourceTag)) {
            score += 25
            reasons.add(parsed.sourceTag.uppercase(Locale.ROOT))
        }
        if (parsed.resolutionTag != null && OnlineSubtitleSupport.hasReleaseToken(hay, parsed.resolutionTag)) {
            score += 10
        }
        if (videoFps != null && c.fps != null && abs(videoFps - c.fps) < 0.08) {
            score += 15
            reasons.add("FPS Match")
        }
        if (langMatches(c.language, languageIso3)) {
            score += 30
        }
        if (OnlineSubtitleSupport.hasReleaseToken(hay, "cam") && parsed.sourceTag != "cam") {
            score -= 20
        }

        if (c.forced || OnlineSubtitleSupport.hasReleaseToken(hay, "forced")) {
            score -= 20
            reasons.add("Forced only")
        }
        if (c.hearingImpaired || OnlineSubtitleSupport.hasReleaseToken(hay, "sdh")) {
            score -= 5
            reasons.add("SDH")
        }
        if (c.aiTranslated) {
            score -= 10
            reasons.add("AI translated")
        }

        return c.copy(
            matchScore = score,
            matchReason = reasons.joinToString(" • ").ifBlank { c.provider }
        )
    }

    private fun langMatches(actual: String, preference: String): Boolean =
        OnlineSubtitleSupport.languageMatches(actual, preference)

    private fun iso3ToIso2(language: String): String =
        OnlineSubtitleSupport.languageKey(language)

    private fun validateApiKey(raw: String): String? =
        raw.trim().takeIf { it.isNotEmpty() && it.all { ch -> ch in '!'..'~' } }

    private fun readProviderText(body: okhttp3.ResponseBody?): String =
        body?.byteStream()?.use { SrtParser.readSubtitle(it, 4 * 1024 * 1024).toString(Charsets.UTF_8) }.orEmpty()

    private inline fun <T> cancellationAware(block: () -> T): Result<T> =
        try { Result.success(block()) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) { Result.failure(failure) }

    // Null-safe Gson helpers (never throw on JsonNull or type mismatch)
    private fun JsonObject.safeString(key: String): String? =
        get(key)?.takeIf { it.isJsonPrimitive }?.asString

    private fun JsonObject.safeInt(key: String): Int? =
        cancellationAware { get(key)?.takeIf { it.isJsonPrimitive }?.asInt }.getOrNull()

    private fun JsonObject.safeLong(key: String): Long? =
        cancellationAware { get(key)?.takeIf { it.isJsonPrimitive }?.asLong }.getOrNull()

    private fun JsonObject.safeDouble(key: String): Double? =
        cancellationAware { get(key)?.takeIf { it.isJsonPrimitive }?.asDouble }.getOrNull()

    private fun JsonObject.safeBoolean(key: String): Boolean? =
        cancellationAware { get(key)?.takeIf { it.isJsonPrimitive }?.asBoolean }.getOrNull()

    private fun JsonObject.safeObj(key: String): JsonObject? =
        get(key)?.takeIf { it.isJsonObject }?.asJsonObject

    private fun JsonObject.safeArray(key: String): JsonArray? =
        get(key)?.takeIf { it.isJsonArray }?.asJsonArray
}
