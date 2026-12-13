package com.vlcxplayer.app.data.subtitle

data class TitleMatch(
    val imdbId: String,
    val title: String,
    val year: Int?,
    val isSeries: Boolean,
    val posterUrl: String? = null
)

data class OnlineSubtitleCandidate(
    val id: String,
    val provider: String,
    val fileName: String,
    val releaseName: String,
    val language: String,
    val downloadUrl: String,
    val isZipArchive: Boolean = false,
    val isHashMatch: Boolean = false,
    val fps: Double? = null,
    val releaseGroup: String? = null,
    val matchScore: Int = 0,
    val matchReason: String = "",
    val openSubtitlesFileId: Long? = null,
    val hearingImpaired: Boolean = false,
    val forced: Boolean = false,
    val aiTranslated: Boolean = false,
    val nameInferred: Boolean = false,
    val archiveVideoName: String? = null,
    val automaticCacheKey: String? = null
)

data class SubtitleSearchBundle(
    val parsedQuery: ParsedMediaQuery,
    val titleMatches: List<TitleMatch>,
    val selectedTitle: TitleMatch?,
    val candidates: List<OnlineSubtitleCandidate>,
    val hashComputed: String?,
    val errorMessage: String? = null
)


enum class SubtitleProviderFailure(val userMessage: String) {
    NETWORK("Couldn’t reach the subtitle provider. Check your connection and try again."),
    AUTHENTICATION("The subtitle provider rejected the request. Check your OpenSubtitles API key."),
    QUOTA("The subtitle provider is limiting requests. Wait or choose another provider."),
    EMPTY("This subtitle is unavailable or contains no readable text."),
    SERVICE("The subtitle provider couldn’t complete the request. Try another result.");

    companion object {
        fun fromHttp(code: Int) = when (code) {
            401, 403 -> AUTHENTICATION
            429 -> QUOTA
            204, 404, 410 -> EMPTY
            else -> SERVICE
        }
    }
}

class SubtitleProviderException(val failure: SubtitleProviderFailure) : Exception(failure.userMessage)
