package com.vlcxplayer.app.data.subtitle

data class ParsedMediaQuery(
    val rawName: String,
    val cleanTitle: String,
    val year: Int? = null,
    val season: Int? = null,
    val episode: Int? = null,
    val isSeries: Boolean = false,
    val releaseGroup: String? = null,
    val sourceTag: String? = null,
    val resolutionTag: String? = null
)

object MediaFilenameParser {

    private val seasonEpisodeRegexes = listOf(
        Regex("""(?i)\bS(\d{1,2})[\s._-]*E(\d{1,4})(?=E\d|\b)"""),
        Regex("""(?i)\b(?!16x9\b)(\d{1,2})x(\d{1,4})\b"""),
        Regex("""(?i)\bSeason[\s._-]*(\d{1,2})[\s._-]*Episode[\s._-]*(\d{1,3})\b""")
    )

    private val leadingBracketRegex = Regex("""^\s*\[[^\]]+\]\s*""")
    private val anyBracketRegex = Regex("""\[[^\]]+\]""")
    private val releaseGroupRegex = Regex("""-([A-Za-z0-9]{2,14})(?:\[.*\])?$""")
    private val nonGroupTokenRegex = Regex("""(?i)(dl|ray|rip|bit|hd|cam|x264|x265|hevc)""")
    private val trailingDashSpaceRegex = Regex("""[\s-]+$""")
    private val multiSpaceRegex = Regex("""\s{2,}""")

    private val yearRegex = Regex("""(?<!\d)(19[2-9]\d|20[0-3]\d)(?!\d)""")
    private val resolutionRegex = Regex("""(?i)\b(2160p|1080p|720p|480p|4k|uhd)\b""")
    private val sourceRegex = Regex("""(?i)\b(remux|blu-?ray|bdrip|brrip|web-?dl|webrip|hdtv|dvdrip|cam|ts|hdcam|amzn|nf|dsnp|atvp)\b""")
    private val junkTokensRegex = Regex(
        """(?i)(?<=\s)(2160p|1080p|720p|480p|4k|uhd|hdr10\+?|hdr|dv|dolby|atmos|remux|blu-?ray|bdrip|brrip|web-?dl|webrip|web|hdtv|dvdrip|cam|hdcam|x264|x265|h\.?264|h\.?265|hevc|av1|xvid|divx|10bit|8bit|aac|ac3|eac3|ddp5\.?1|dd5\.?1|dts(?:-hd)?|truehd|flac|mp3|dual[\s._-]?audio|multi|proper|repack|extended|unrated|directors[\s._-]?cut|amzn|nf|dsnp|hmax|atvp|yify|yts|rarbg|evo|sparks|flux|ntb|galaxyrg|pahe|psa|subsplease)\b.*"""
    )

    fun parse(filename: String): ParsedMediaQuery {
        val noExt = filename.substringBeforeLast('.').replace('_', ' ')
        val strippedBrackets = noExt
            .replace(leadingBracketRegex, "")
            .replace(anyBracketRegex, " ")

        var season: Int? = null
        var episode: Int? = null
        var titleCutIndex = strippedBrackets.length

        for (regex in seasonEpisodeRegexes) {
            val match = regex.find(strippedBrackets)
            if (match != null) {
                season = match.groupValues[1].toIntOrNull()
                episode = match.groupValues[2].toIntOrNull()
                titleCutIndex = minOf(titleCutIndex, match.range.first)
                break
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

        val yearMatch = yearRegex.findAll(strippedBrackets).lastOrNull { it.range.first > 2 }
        val year = yearMatch?.groupValues?.get(1)?.toIntOrNull()
        if (yearMatch != null && season == null) {
            titleCutIndex = minOf(titleCutIndex, yearMatch.range.first)
        }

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
            isSeries = season != null && episode != null,
            releaseGroup = releaseGroup,
            sourceTag = source,
            resolutionTag = resolution
        )
    }
}
