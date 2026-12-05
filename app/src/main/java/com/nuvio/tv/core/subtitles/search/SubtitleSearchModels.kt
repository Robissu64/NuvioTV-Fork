package com.nuvio.tv.core.subtitles.search

// Pure Kotlin on purpose: compiled by tools/test_center_gain_and_subtitles.py
// with only kotlin-stdlib (no Android, OkHttp or Moshi imports here).

object SubtitleProviderIds {
    const val OPENSUBTITLES = "opensubtitles"
    const val OPENSUBTITLES_V3 = "opensubtitles_v3"
    const val SUBDL = "subdl"
    const val ADDONS = "addons"
}

enum class SubtitleMediaKind { MOVIE, EPISODE }

data class SubtitleSearchQuery(
    val kind: SubtitleMediaKind,
    /** "tt0133093"; for episodes the SERIES id. */
    val imdbId: String? = null,
    /** For episodes the SERIES tmdb id. */
    val tmdbId: Int? = null,
    val season: Int? = null,
    val episode: Int? = null,
    val title: String? = null,
    val year: Int? = null,
    val fileName: String? = null,
    val videoHash: String? = null,
    val videoSize: Long? = null,
    /** contentType as the player uses for addon fetch ("movie"/"series"). */
    val stremioType: String? = null,
    /** videoId as the player uses for addon fetch (e.g. "tt0903747:1:1"). */
    val stremioId: String? = null,
    /** Normalized codes, preferred first, e.g. ["pt-br","en"]. */
    val languages: List<String> = emptyList()
)

data class SubtitleSearchResult(
    val providerId: String,
    val providerName: String,
    /** Unique within provider. */
    val resultId: String,
    /** Normalized code: "pt-br","pt","en","es","und"... */
    val language: String,
    val release: String?,
    val fileName: String?,
    val hearingImpaired: Boolean?,
    val downloadCount: Int?,
    val hashMatch: Boolean,
    val fps: Double?,
    val format: String?,
    val aiTranslated: Boolean = false,
    val score: Double = 0.0,
    /** Provider-specific opaque data needed to download. */
    val payload: String
)

data class DownloadedSubtitle(
    val fileName: String,
    /** srt|vtt|ass|ssa */
    val extension: String,
    /** UTF-8 encoded text. */
    val bytes: ByteArray,
    val language: String
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is DownloadedSubtitle) return false
        return fileName == other.fileName && extension == other.extension &&
            language == other.language && bytes.contentEquals(other.bytes)
    }

    override fun hashCode(): Int {
        var result = fileName.hashCode()
        result = 31 * result + extension.hashCode()
        result = 31 * result + bytes.contentHashCode()
        result = 31 * result + language.hashCode()
        return result
    }
}

/** [message] is short and user-facing. */
class SubtitleDownloadException(
    message: String,
    val quotaExceeded: Boolean = false
) : Exception(message)

sealed interface SubtitleSearchUpdate {
    data class ProviderStarted(val providerId: String, val providerName: String) : SubtitleSearchUpdate
    data class ProviderFinished(
        val providerId: String,
        val providerName: String,
        val count: Int,
        val error: String?
    ) : SubtitleSearchUpdate

    /** Full ranked snapshot so far (preferred languages first, then score). */
    data class Results(val all: List<SubtitleSearchResult>) : SubtitleSearchUpdate
    data object Done : SubtitleSearchUpdate
}

data class SourceTestResult(val ok: Boolean, val message: String)
