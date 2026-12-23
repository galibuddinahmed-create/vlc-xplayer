package com.vlcxplayer.app.data.subtitle

import java.util.Locale

internal object OnlineSubtitleSupport {
    fun imdbIsSeries(type: String): Boolean = type.lowercase(Locale.ROOT).replace(" ", "") in
        setOf("tvseries", "tvminiseries", "series", "miniseries", "tvmini-series")

    fun stremioId(title: String, season: Int?, episode: Int?): String =
        if (season != null && episode != null) "$title:$season:$episode" else title

    fun needsEpisodeNumbers(isSeries: Boolean, season: Int?, episode: Int?): Boolean =
        isSeries && (season == null || season < 0 || episode == null || episode <= 0)

    internal data class ProviderPage(val order: String, val page: Int)
    val openSubtitlesPages: List<ProviderPage> = (1..4).flatMap { page ->
        listOf(ProviderPage("download_count", page), ProviderPage("upload_date", page))
    }

    internal val languageToIso3: Map<String, String> by lazy {
        buildMap {
            for (iso2 in Locale.getISOLanguages()) {
                val locale = Locale.forLanguageTag(iso2)
                val iso3 = runCatching { locale.isO3Language }.getOrNull()?.takeIf { it.isNotBlank() } ?: continue
                val modern = when (iso2) {
                    "iw" -> "he"
                    "in" -> "id"
                    "ji" -> "yi"
                    else -> iso2
                }
                put(iso2, iso3)
                put(modern, iso3)
                put(iso3, iso3)
                val name = locale.getDisplayLanguage(Locale.ENGLISH).lowercase(Locale.ROOT)
                if (name.isNotBlank()) put(name, iso3)
            }
            // ISO 639-2/B bibliographic codes and common provider aliases
            putAll(
                mapOf(
                    "fre" to "fra", "ger" to "deu", "dut" to "nld", "chi" to "zho",
                    "cze" to "ces", "gre" to "ell", "rum" to "ron", "per" to "fas",
                    "may" to "msa", "slo" to "slk", "baq" to "eus", "alb" to "sqi",
                    "arm" to "hye", "geo" to "kat", "ice" to "isl", "mac" to "mkd",
                    "wel" to "cym", "bur" to "mya", "tib" to "bod", "mao" to "mri",
                    "he" to "heb", "iw" to "heb", "in" to "ind", "ji" to "yid",
                    "id" to "ind", "yi" to "yid",
                    "nb" to "nob", "nn" to "nno", "no" to "nor",
                    "espanol" to "spa", "farsi" to "fas", "bangla" to "ben",
                    "pob" to "por", "pbr" to "por", "pb" to "por",
                    "brazilian portuguese" to "por", "portuguese (brazil)" to "por"
                )
            )
        }
    }

    private val languageToIso2: Map<String, String> by lazy {
        buildMap {
            val iso3To2 = mutableMapOf<String, String>()
            for (iso2 in Locale.getISOLanguages()) {
                val locale = Locale.forLanguageTag(iso2)
                val iso3 = runCatching { locale.isO3Language }.getOrNull()?.takeIf { it.isNotBlank() } ?: continue
                val modern = when (iso2) {
                    "iw" -> "he"
                    "in" -> "id"
                    "ji" -> "yi"
                    else -> iso2
                }
                iso3To2.putIfAbsent(iso3, modern)
                put(iso2, modern)
                put(modern, modern)
                put(iso3, modern)
                val name = locale.getDisplayLanguage(Locale.ENGLISH).lowercase(Locale.ROOT)
                if (name.isNotBlank()) put(name, modern)
            }
            iso3To2["heb"] = "he"
            iso3To2["ind"] = "id"
            iso3To2["yid"] = "yi"
            for ((alias, iso3) in languageToIso3) {
                val iso2 = iso3To2[iso3] ?: continue
                putIfAbsent(alias, iso2)
            }
            put("iw", "he")
            put("in", "id")
            put("ji", "yi")
        }
    }

    fun languageKey(language: String): String {
        val normalized = language.trim().lowercase(Locale.ROOT).replace('_', '-')
        return when (normalized) {
            "pob", "pbr", "pb", "pt-br", "brazilian portuguese", "portuguese (brazil)" -> "pt-br"
            else -> {
                languageToIso2[normalized]?.let { return it }
                val prefix = normalized.substringBefore('-')
                val resolved = languageToIso2[prefix] ?: prefix
                resolved + normalized.removePrefix(prefix)
            }
        }
    }

    fun languageMatches(actual: String, preference: String): Boolean {
        val a = languageKey(actual)
        val p = languageKey(preference)
        return a == p || a.substringBefore('-') == p
    }

    fun isUnsupportedArchive(name: String): Boolean =
        name.substringBefore('?').substringBefore('#').substringAfterLast('.', "").lowercase(Locale.ROOT) in setOf("rar", "7z")

    fun normalizeFileName(name: String): String =
        if (name.substringAfterLast('.', "").lowercase(Locale.ROOT) in setOf("ass", "ssa", "vtt", "srt", "sbv", "sub", "ttml", "dfxp")) name
        else "${name.removeSuffix(".zip")}.srt"

    fun decodeHtml(text: String): String = htmlEntity.replace(text) { m ->
        when (val token = m.groupValues[1]) {
            "amp" -> "&"; "lt" -> "<"; "gt" -> ">"
            "quot" -> "\""; "apos", "#39" -> "'"; "nbsp" -> " "
            else -> {
                val point = if (token.startsWith("#x")) token.drop(2).toIntOrNull(16)
                    else token.drop(1).toIntOrNull()
                point?.takeIf { it in 1..0x10ffff && it !in 0xd800..0xdfff }
                    ?.let { String(Character.toChars(it)) } ?: m.value
            }
        }
    }

    fun hasReleaseToken(text: String, token: String): Boolean {
        if (token.isBlank()) return false
        return Regex("""(?<![\p{L}\p{N}])${Regex.escape(token)}(?![\p{L}\p{N}])""", RegexOption.IGNORE_CASE)
            .containsMatchIn(text)
    }

    fun chooseAutomaticCandidate(
        candidates: List<OnlineSubtitleCandidate>,
        language: String,
        videoFilename: String? = null
    ): OnlineSubtitleCandidate? {
        if (language.isBlank() || language.equals("all", true)) return null
        val target = videoFilename?.let(MediaFilenameParser::parse)
        val ranked = candidates.asSequence().filter { candidate ->
            val labels = "${candidate.fileName} ${candidate.releaseName}"
            languageMatches(candidate.language, language) &&
                !candidate.forced && !candidate.hearingImpaired && !candidate.aiTranslated &&
                !hasReleaseToken(labels, "forced") && !hasReleaseToken(labels, "sdh") &&
                !isUnsupportedArchive(candidate.fileName) && !isUnsupportedArchive(candidate.downloadUrl)
        }.distinctBy { Triple(it.provider, it.id, it.openSubtitlesFileId) }.mapNotNull { candidate ->
            if (target == null) return@mapNotNull (candidate to 1_000).takeIf { candidate.isHashMatch }
            val explicitNames = listOf(candidate.fileName, candidate.releaseName).filter(String::isNotBlank)
            val parsedNames = explicitNames.map { name ->
                val stem = name.replace(Regex("""(?i)\.(?:srt|ass|ssa|vtt|sub|zip)$"""), "")
                MediaFilenameParser.parse("$stem.srt")
            }
            if (target.isSeries && parsedNames.any { other ->
                    other.isSeries && !LocalSubtitleMatcher.sameEpisode(target, other, requireKnownSeason = true)
                }) return@mapNotNull null
            val localScore = explicitNames.maxOfOrNull { name ->
                val stem = name.replace(Regex("""(?i)\.(?:srt|ass|ssa|vtt|sub|zip)$"""), "")
                LocalSubtitleMatcher.scoreLocalSubtitle(videoFilename, "", "$stem.srt", "", language).first
            } ?: 0
            if (candidate.isHashMatch) return@mapNotNull candidate to 1_000 + localScore
            if (candidate.nameInferred || localScore < LocalSubtitleMatcher.AUTO_ATTACH_THRESHOLD) return@mapNotNull null
            val releaseGroup = target.releaseGroup
            val source = target.sourceTag
            val hasReleaseIdentity = (releaseGroup != null && explicitNames.any { hasReleaseToken(it, releaseGroup) }) &&
                (source != null && parsedNames.any { it.sourceTag == source })
            // Provider result ordering or language alone cannot establish an exact release.
            if (localScore < 200 && !hasReleaseIdentity) return@mapNotNull null
            candidate to localScore
        }.sortedByDescending { it.second }.toList()
        val best = ranked.firstOrNull() ?: return null
        if (ranked.getOrNull(1)?.let { best.second - it.second < 35 } == true) return null
        return best.first
    }

    fun rankAndDeduplicate(scored: List<OnlineSubtitleCandidate>): List<OnlineSubtitleCandidate> =
        scored.sortedByDescending { it.matchScore }.distinctBy { candidate ->
            // Deduplicate the same named file and variant, keeping the strongest source. Unnamed or generic
            // release labels aren't sufficiently specific to collapse files from other providers.
            val name = normalizedName(candidate.fileName)
            val release = normalizedName(candidate.releaseName)
            if (name.isBlank() || release.isBlank() || release in setOf("subtitle", "subtitles", "english") || candidate.nameInferred) {
                "${candidate.provider}:${candidate.id}:${candidate.fileName}"
            } else {
                listOf(name, release, languageKey(candidate.language), candidate.forced, candidate.hearingImpaired,
                    candidate.aiTranslated, candidate.fps?.let { kotlin.math.round(it * 100) }).joinToString("|")
            }
        }.take(200)

    fun normalizeDownload(bytes: ByteArray, language: String): Pair<String, String>? {
        val text = SrtParser.decodeBytesToUtf8(bytes, language)
        if (text.lineSequence().any { it.trimStart().startsWith("Dialogue:", true) } && text.contains("[Events]", true))
            return text to ".ass"
        if (microDvd.containsMatchIn(text) || subViewer.containsMatchIn(text)) return text to ".sub"
        if (ttml.containsMatchIn(text) && ttmlCue.containsMatchIn(text) && !text.contains("<!DOCTYPE", true) &&
            !text.contains("<!ENTITY", true)) return text to ".ttml"
        if (SrtParser.parseText(text).isNotEmpty()) return text to if (text.trimStart().startsWith("WEBVTT")) ".vtt" else ".srt"
        val sbv = normalizeSbv(text) ?: return null
        return sbv to ".srt"
    }

    private fun normalizeSbv(text: String): String? {
        val lines = text.lineSequence().toList()
        val out = StringBuilder()
        var n = 0
        var i = 0
        while (i < lines.size) {
            val time = sbvTimes.matchEntire(lines[i++].trim()) ?: continue
            fun normalizedTime(t: String) = t.substringBefore(':').padStart(2, '0') + ":" + t.substringAfter(':').replace('.', ',')
            val start = normalizedTime(time.groupValues[1])
            val end = normalizedTime(time.groupValues[2])
            val payload = buildList {
                while (i < lines.size && lines[i].isNotBlank() && !sbvTimes.matches(lines[i].trim())) add(lines[i++])
            }
            if (payload.isNotEmpty()) out.append(++n).append('\n').append(start).append(" --> ").append(end)
                .append('\n').append(payload.joinToString("\n")).append("\n\n")
        }
        if (n == 0) return null
        return out.toString().takeIf { SrtParser.parseText(it).isNotEmpty() }
    }

    private fun normalizedName(text: String) = text.replace(Regex("""(?i)\.(srt|ass|ssa|vtt|sbv|sub|ttml|dfxp|zip)$"""), "")
        .lowercase(Locale.ROOT).replace(Regex("""[^\p{L}\p{N}]+"""), " ").trim()

    private val htmlEntity = Regex("""&(amp|lt|gt|quot|apos|nbsp|#[0-9]{1,7}|#x[0-9A-Fa-f]{1,6});""")
    private val sbvTimes = Regex("""(\d{1,3}:[0-5]\d:[0-5]\d\.\d{3})\s*,\s*(\d{1,3}:[0-5]\d:[0-5]\d\.\d{3})""")
    private val microDvd = Regex("""(?m)^\{\d+\}\{\d+\}\S.*$""")
    private val subViewer = Regex("""(?m)^\d\d:[0-5]\d:[0-5]\d\.\d{2},\d\d:[0-5]\d:[0-5]\d\.\d{2}\s*$""")
    private val ttml = Regex("""(?i)<(?:[A-Za-z0-9_-]+:)?tt(?=\s|>)""")
    private val ttmlCue = Regex("""(?i)<(?:[A-Za-z0-9_-]+:)?p\s+[^>]*\bbegin\s*=""")
}
