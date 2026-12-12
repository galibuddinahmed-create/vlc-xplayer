package com.vlcxplayer.app.data.subtitle

import java.time.LocalDate

data class ParsedMediaQuery(
    val rawName: String,
    val cleanTitle: String,
    val year: Int? = null,
    val season: Int? = null,
    val episode: Int? = null,
    val isSeries: Boolean = false,
    val releaseGroup: String? = null,
    val sourceTag: String? = null,
    val resolutionTag: String? = null,
    val airDate: LocalDate? = null,
    val round: Int? = null,
    val part: String? = null,
    val edition: String? = null
)

object MediaFilenameParser {

    private val seasonEpisodeRegexes = listOf(
        Regex("""(?i)\bS(\d{1,2})[\s._-]*EP?(\d{1,4})(?=E\d|\b)"""),
        Regex("""(?i)\b(?!4x3\b|16x9\b|16x10\b|21x9\b|32x9\b)(\d{1,2})x(\d{1,4})\b"""),
        Regex("""(?i)\bSeason[\s._-]*(\d{1,2})[\s._-]*Ep(?:isode)?[\s._-]*(\d{1,4})\b""")
    )
    private val episodeRegex = Regex("""(?i)(?:\bEp(?:isode)?[\s._-]*|\s+-\s+)(\d{1,4})(?:v\d+)?\b""")
    private val roundRegex = Regex("""(?i)\bRound[\s._-]*0*(\d{1,3})\b""")
    private val airDateRegex = Regex("""(?<!\d)((?:19|20)\d{2})[. _-](\d{1,2})[. _-](\d{1,2})(?!\d)""")
    private val partRegex = Regex("""(?i)\b(part|cd|disc|disk)[. _-]*(\d{1,2}|[ivx]{1,5}|one|two|three|four|five|six|seven|eight|nine|ten)\b""")
    private val editionRegex = Regex("""(?i)\b(extended(?:[. _-]+cut)?|unrated|director['’]?s[. _-]+cut|theatrical(?:[. _-]+cut)?)\b""")
    private val numberWords = listOf("one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten")
    private val romanNumbers = listOf("i", "ii", "iii", "iv", "v", "vi", "vii", "viii", "ix", "x")

    internal fun normalizeInstallmentNumber(value: String): String =
        value.toIntOrNull()?.toString() ?: numberWords.indexOf(value.lowercase()).takeIf { it >= 0 }?.plus(1)?.toString()
        ?: romanNumbers.indexOf(value.lowercase()).takeIf { it >= 0 }?.plus(1)?.toString() ?: value.lowercase()

    private val leadingBracketRegex = Regex("""^\s*\[[^\]]+\]\s*""")
    private val anyBracketRegex = Regex("""\[[^\]]+\]""")
    private val releaseGroupRegex = Regex("""-([A-Za-z0-9]{2,14})(?:\[.*\])?$""")
    private val nonGroupTokenRegex = Regex("""(?i)(dl|ray|rip|bit|hd|cam|x264|x265|hevc)""")
    private val trailingDashSpaceRegex = Regex("""[\s-]+$""")
    private val multiSpaceRegex = Regex("""\s{2,}""")

    private val yearRegex = Regex("""(?<!\d)(18[89]\d|19\d{2}|20[0-3]\d)(?!\d)""")
    private val resolutionRegex = Regex("""(?i)\b(2160p|1080p|720p|480p|4k|uhd)\b""")
    private val sourceRegex = Regex("""(?i)\b(remux|blu-?ray|bdrip|brrip|web-?dl|webrip|hdtv|dvdrip|cam|ts|hdcam|amzn|nf|dsnp|atvp)\b""")
    private val junkTokensRegex = Regex(
        """(?i)(?<=\s)(2160p|1080p|720p|480p|4k|uhd|hdr10\+?|hdr|dv|dolby|atmos|remux|blu-?ray|bdrip|brrip|web-?dl|webrip|web|hdtv|dvdrip|cam|hdcam|x264|x265|h\.?264|h\.?265|hevc|av1|xvid|divx|10bit|8bit|aac|ac3|eac3|ddp5\.?1|dd5\.?1|dts(?:-hd)?|truehd|flac|mp3|dual[\s._-]?audio|multi|proper|repack|extended|unrated|directors[\s._-]?cut|amzn|nf|dsnp|hmax|atvp|yify|yts|rarbg|evo|sparks|flux|ntb|galaxyrg|pahe|psa|subsplease)\b.*"""
    )

    fun parse(filename: String): ParsedMediaQuery {
        val noExt = filename.substringBeforeLast('.').replace('_', ' ')
        // A bracketed word can be the title ([REC].2007), not always an anime release group.
        val leading = leadingBracketRegex.find(noExt)
        val firstYear = yearRegex.find(noExt)
        val bracketIsTitle = leading?.let { bracket ->
            val after = bracket.range.last + 1
            after == noExt.length || firstYear?.let { year ->
                year.range.first >= after && noExt.substring(after, year.range.first).none(Char::isLetterOrDigit)
            } == true
        } == true
        val strippedBrackets = if (bracketIsTitle) {
            noExt.replace(leadingBracketRegex) { it.value.replace('[', ' ').replace(']', ' ') }
                .let { title -> title.replace(anyBracketRegex, " ") }
        } else {
            noExt.replace(leadingBracketRegex, "").replace(anyBracketRegex, " ")
        }

        var season: Int? = null
        var episode: Int? = null
        var episodeIndex: Int? = null
        var titleCutIndex = strippedBrackets.length
        val dateMatch = airDateRegex.findAll(strippedBrackets).firstNotNullOfOrNull { match ->
            val date = runCatching { LocalDate.of(match.groupValues[1].toInt(), match.groupValues[2].toInt(), match.groupValues[3].toInt()) }.getOrNull()
            date?.let { match to it }
        }
        if (dateMatch != null) titleCutIndex = minOf(titleCutIndex, dateMatch.first.range.first)

        for (regex in seasonEpisodeRegexes) {
            val match = regex.find(strippedBrackets)
            if (match != null) {
                season = match.groupValues[1].toIntOrNull()
                episode = match.groupValues[2].toIntOrNull()
                episodeIndex = match.range.first
                break
            }
        }
        if (episodeIndex == null && dateMatch == null) {
            val match = episodeRegex.find(strippedBrackets)?.takeUnless { it.groupValues[1].toIntOrNull() in 1880..2039 }
            episode = match?.groupValues?.get(1)?.toIntOrNull()
            episodeIndex = match?.range?.first
        }
        if (episodeIndex != null) titleCutIndex = minOf(titleCutIndex, episodeIndex)

        val roundMatch = roundRegex.find(strippedBrackets)
        if (roundMatch != null) titleCutIndex = minOf(titleCutIndex, roundMatch.range.first)
        val partMatch = partRegex.find(strippedBrackets)
        val editionMatch = editionRegex.find(strippedBrackets)
        if (editionMatch != null) titleCutIndex = minOf(titleCutIndex, editionMatch.range.first)
        val edition = editionMatch?.value?.lowercase()?.let {
            when {
                it.startsWith("extended") -> "extended"
                it.startsWith("director") -> "director"
                it.startsWith("theatrical") -> "theatrical"
                else -> it
            }
        }

        val resolution = resolutionRegex.find(noExt)?.groupValues?.get(1)?.lowercase()
        val source = sourceRegex.find(noExt)?.groupValues?.get(1)?.lowercase()
            ?.replace("blu-ray", "bluray")
            ?.replace("webdl", "web-dl")

        val releaseGroup = releaseGroupRegex
            .find(noExt.trim())
            ?.groupValues?.get(1)
            ?.takeIf { !it.matches(nonGroupTokenRegex) }

        val yearMatch = yearRegex.findAll(strippedBrackets).lastOrNull { match ->
            val before = strippedBrackets.substring(0, match.range.first)
            before.any(Char::isLetterOrDigit) && match.range.first < (episodeIndex ?: strippedBrackets.length) &&
                (episodeIndex == null || strippedBrackets.substring(match.range.last + 1, episodeIndex).all { !it.isLetterOrDigit() })
        }
        val year = dateMatch?.second?.year ?: yearMatch?.groupValues?.get(1)?.toIntOrNull()
        if (yearMatch != null) titleCutIndex = minOf(titleCutIndex, yearMatch.range.first)

        val rawTitlePart = strippedBrackets.substring(0, titleCutIndex)
            .replace('.', ' ')
            .replace('_', ' ')
            .replace('(', ' ')
            .replace(')', ' ')
            .replace(junkTokensRegex, "")
            .replace(trailingDashSpaceRegex, "")
            .replace(multiSpaceRegex, " ")
            .trim()

        val cleanTitle = rawTitlePart.ifBlank {
            noExt.replace('.', ' ').replace('_', ' ').trim()
        }

        return ParsedMediaQuery(
            rawName = filename,
            cleanTitle = cleanTitle,
            year = year,
            season = season,
            episode = episode,
            isSeries = episode != null || dateMatch != null || roundMatch != null,
            releaseGroup = releaseGroup,
            sourceTag = source,
            resolutionTag = resolution,
            airDate = dateMatch?.second,
            round = roundMatch?.groupValues?.get(1)?.toIntOrNull(),
            part = partMatch?.let { normalizeInstallmentNumber(it.groupValues[2]) },
            edition = edition
        )
    }
}
