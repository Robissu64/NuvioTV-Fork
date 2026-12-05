package com.nuvio.tv.core.subtitles.search

import com.nuvio.tv.R
import com.nuvio.tv.core.subtitles.sources.SubtitleSourceSettings
import okhttp3.Request
import org.json.JSONObject

/**
 * Stremio's keyless "OpenSubtitles v3" addon endpoint. Needs an IMDb id;
 * downloads are plain UTF-8 SRT.
 */
internal class OpenSubtitlesV3Provider(
    private val http: SubtitleSearchHttp,
    private val texts: SubtitleSearchTexts
) : SubtitleSearchProvider {

    override val id: String = SubtitleProviderIds.OPENSUBTITLES_V3
    override val displayName: String get() = texts.get(R.string.subtitle_search_provider_opensubtitles_v3)

    override fun isConfigured(settings: SubtitleSourceSettings): Boolean = true

    override fun canHandle(query: SubtitleSearchQuery): Boolean = imdbPath(query) != null

    private fun imdbPath(query: SubtitleSearchQuery): Pair<String, String>? {
        val imdb = SubtitleQueryIds.imdbId(query) ?: return null
        return if (query.kind == SubtitleMediaKind.EPISODE) {
            val season = query.season ?: return null
            val episode = query.episode ?: return null
            "series" to "$imdb:$season:$episode"
        } else {
            "movie" to imdb
        }
    }

    override suspend fun search(
        query: SubtitleSearchQuery,
        settings: SubtitleSourceSettings
    ): List<SubtitleSearchResult> {
        val (type, videoId) = imdbPath(query) ?: return emptyList()
        val extras = buildList {
            query.videoHash?.takeIf { SubtitleQueryIds.isValidHash(it) }?.let { add("videoHash=$it") }
            query.videoSize?.takeIf { it > 0 }?.let { add("videoSize=$it") }
        }
        val path = if (extras.isEmpty()) "$videoId.json" else "$videoId/${extras.joinToString("&")}.json"
        val request = Request.Builder()
            .url("$BASE_URL/subtitles/$type/$path")
            .header("Accept", "application/json")
            .get()
            .build()
        val response = http.execute(request, SubtitleSearchHttp.SEARCH_TIMEOUT_MS, SubtitleSearchHttp.MAX_JSON_BYTES)
        if (response.code == 404) return emptyList()
        if (!response.isSuccessful) throw SubtitleProviderException(texts.httpError(response.code))
        val array = JSONObject(response.text()).optJSONArray("subtitles") ?: return emptyList()
        val results = ArrayList<SubtitleSearchResult>(array.length())
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            val url = item.optString("url").takeIf { it.startsWith("http") } ?: continue
            val subId = item.optString("id").ifBlank { url }
            val release = item.optString("movieReleaseName").takeIf { it.isNotBlank() && it != "null" }
            val fpsMilli = item.optDouble("fpsMilli", Double.NaN)
            results += SubtitleSearchResult(
                providerId = id,
                providerName = displayName,
                resultId = subId,
                language = SubtitleLanguageCodes.normalize(item.optString("lang")),
                release = release,
                fileName = null,
                hearingImpaired = null,
                downloadCount = null,
                hashMatch = item.optString("m") == "h",
                fps = if (fpsMilli.isNaN() || fpsMilli <= 0) null else fpsMilli / 1000.0,
                format = "srt",
                aiTranslated = false,
                payload = url
            )
        }
        return results
    }

    override suspend fun download(
        result: SubtitleSearchResult,
        query: SubtitleSearchQuery,
        settings: SubtitleSourceSettings
    ): DownloadedSubtitle {
        val request = Request.Builder().url(result.payload).get().build()
        val response = http.execute(request, SubtitleSearchHttp.DOWNLOAD_TIMEOUT_MS, SubtitleArchive.MAX_COMPRESSED_BYTES)
        if (!response.isSuccessful) {
            throw SubtitleDownloadException(
                if (response.code == 404 || response.code == 410) texts.get(R.string.subtitle_search_error_not_found)
                else texts.httpError(response.code)
            )
        }
        return SubtitleArchive.extract(
            payload = response.body,
            nameHint = (result.release ?: "subtitle") + ".srt",
            season = query.season,
            episode = query.episode,
            videoFileName = query.fileName,
            language = result.language,
            messages = texts.archiveMessages
        )
    }

    companion object {
        const val BASE_URL = "https://opensubtitles-v3.strem.io"
    }
}
