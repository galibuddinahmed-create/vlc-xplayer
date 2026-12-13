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
    val archiveVideoName: String? = null
)

data class SubtitleSearchBundle(
    val parsedQuery: ParsedMediaQuery,
    val titleMatches: List<TitleMatch>,
    val selectedTitle: TitleMatch?,
    val candidates: List<OnlineSubtitleCandidate>,
    val hashComputed: String?,
    val errorMessage: String? = null
)
