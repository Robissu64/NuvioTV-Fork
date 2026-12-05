package com.nuvio.tv.core.subtitles.search

import com.nuvio.tv.R
import com.nuvio.tv.core.subtitles.sources.SubtitleSourceSettings
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * SubDL (per-user free key). Downloads are ZIP archives from dl.subdl.com,
 * possibly season packs; [SubtitleArchive] picks the right entry.
 * The key travels as a query parameter and is never logged.
 */
internal class SubDlProvider(
    private val http: SubtitleSearchHttp,
    private val texts: SubtitleSearchTexts
) : SubtitleSearchProvider {

    override val id: String = SubtitleProviderIds.SUBDL
    override val displayName: String get() = texts.get(R.string.subtitle_search_provider_subdl)

    override fun isConfigured(settings: SubtitleSourceSettings): Boolean = settings.subdlApiKey.isNotBlank()

    override fun canHandle(query: SubtitleSearchQuery): Boolean =
        SubtitleQueryIds.imdbId(query) != null ||
            SubtitleQueryIds.tmdbId(query) != null ||
            SubtitleQueryIds.titleAndYear(query).first != null ||
            !query.fileName.isNullOrBlank()

    override suspend fun search(
        query: SubtitleSearchQuery,
        settings: SubtitleSourceSettings
    ): List<SubtitleSearchResult> {
        val json = requestSearch(query, settings.subdlApiKey, perPage = 30) ?: return emptyList()
        return parse(json)
    }

    /** Null when SubDL simply found nothing; throws on key / server errors. */
    private suspend fun requestSearch(query: SubtitleSearchQuery, key: String, perPage: Int): JSONObject? {
        val builder = SEARCH_URL.toHttpUrl().newBuilder()
            .addQueryParameter("api_key", key)
        val isEpisode = query.kind == SubtitleMediaKind.EPISODE
        builder.addQueryParameter("type", if (isEpisode) "tv" else "movie")
        val imdb = SubtitleQueryIds.imdbId(query)
        val tmdb = SubtitleQueryIds.tmdbId(query)
        if (imdb != null) {
            builder.addQueryParameter("imdb_id", imdb)
        } else if (tmdb != null) {
            builder.addQueryParameter("tmdb_id", tmdb.toString())
        } else {
            val (title, year) = SubtitleQueryIds.titleAndYear(query)
            if (title != null) {
                builder.addQueryParameter("film_name", title)
                if (!isEpisode && year != null) builder.addQueryParameter("year", year.toString())
            } else {
                val fileName = query.fileName?.takeIf { it.isNotBlank() } ?: return null
                builder.addQueryParameter("file_name", fileName)
            }
        }
        if (isEpisode) {
            query.season?.let { builder.addQueryParameter("season_number", it.toString()) }
            query.episode?.let { builder.addQueryParameter("episode_number", it.toString()) }
        }
        val languages = query.languages.mapNotNull { SubtitleLanguageCodes.toSubdlCode(it) }.distinct()
        if (languages.isNotEmpty()) builder.addQueryParameter("languages", languages.joinToString(","))
        builder.addQueryParameter("subs_per_page", perPage.toString())
        builder.addQueryParameter("unpack", "1")

        val response = http.execute(
            Request.Builder().url(builder.build()).header("Accept", "application/json").get().build(),
            SubtitleSearchHttp.SEARCH_TIMEOUT_MS,
            SubtitleSearchHttp.MAX_JSON_BYTES
        )
        val json = runCatching { JSONObject(response.text()) }.getOrNull()
        if (response.code == 401 || response.code == 403) {
            throw SubtitleProviderException(texts.get(R.string.subtitle_search_error_invalid_key))
        }
        if (response.code == 429) throw SubtitleProviderException(texts.get(R.string.subtitle_search_error_rate_limited))
        if (json == null) {
            if (response.code == 404) return null
            throw SubtitleProviderException(texts.httpError(response.code))
        }
        if (!json.optBoolean("status", false)) {
            val error = json.optString("error").ifBlank { json.optString("message") }
            val lower = error.lowercase(Locale.ROOT)
            if ("api" in lower && "key" in lower) {
                throw SubtitleProviderException(texts.get(R.string.subtitle_search_error_invalid_key))
            }
            if (lower.contains("not found") || lower.contains("can't find") || lower.contains("cannot find") ||
                lower.contains("no subtitles") || response.code == 404
            ) {
                return null
            }
            throw SubtitleProviderException(
                if (error.isNotBlank()) texts.get(R.string.subtitle_search_error_server_message, error.take(120))
                else texts.httpError(response.code)
            )
        }
        return json
    }

    private fun parse(json: JSONObject): List<SubtitleSearchResult> {
        val array = json.optJSONArray("subtitles") ?: return emptyList()
        val results = ArrayList<SubtitleSearchResult>(array.length())
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            val url = item.optString("url").takeIf { it.isNotBlank() && it != "null" } ?: continue
            val release = item.optString("release_name").takeIf { it.isNotBlank() && it != "null" }
            val name = item.optString("name").takeIf { it.isNotBlank() && it != "null" }
            val languageCode = item.optString("language").takeIf { it.isNotBlank() && it != "null" }
            val languageName = item.optString("lang").takeIf { it.isNotBlank() && it != "null" }
            var language = SubtitleLanguageCodes.normalize(languageCode)
            if (language == SubtitleLanguageCodes.UNDETERMINED) language = SubtitleLanguageCodes.normalize(languageName)
            val files = item.optJSONArray("unpack_files")
            val format = firstFormat(files)
            val fps = item.optDouble("fps", Double.NaN).takeIf { !it.isNaN() && it > 0 }
            val payload = JSONObject()
                .put("url", url)
                .put("name", name ?: release ?: JSONObject.NULL)
                .put("full_season", item.optBoolean("full_season", false))
                .toString()
            results += SubtitleSearchResult(
                providerId = id,
                providerName = displayName,
                resultId = url,
                language = language,
                release = release,
                fileName = firstName(files) ?: name,
                hearingImpaired = if (item.has("hi")) item.optBoolean("hi") else null,
                downloadCount = null,
                hashMatch = false,
                fps = fps,
                format = format,
                aiTranslated = false,
                payload = payload
            )
        }
        return results
    }

    private fun firstFormat(files: JSONArray?): String? {
        if (files == null) return null
        for (i in 0 until files.length()) {
            val f = files.optJSONObject(i) ?: continue
            val format = f.optString("format").lowercase(Locale.ROOT).trimStart('.')
            if (format in setOf("srt", "ass", "ssa", "vtt")) return format
            SubtitleArchive.subtitleExtension(f.optString("name"))?.let { return it }
        }
        return null
    }

    private fun firstName(files: JSONArray?): String? {
        if (files == null || files.length() != 1) return null
        return files.optJSONObject(0)?.optString("name")?.takeIf { it.isNotBlank() && it != "null" }
    }

    override suspend fun download(
        result: SubtitleSearchResult,
        query: SubtitleSearchQuery,
        settings: SubtitleSourceSettings
    ): DownloadedSubtitle {
        val payload = runCatching { JSONObject(result.payload) }.getOrNull()
            ?: throw SubtitleDownloadException(texts.get(R.string.subtitle_search_error_not_found))
        val path = payload.optString("url").takeIf { it.isNotBlank() }
            ?: throw SubtitleDownloadException(texts.get(R.string.subtitle_search_error_not_found))
        val url = if (path.startsWith("http")) path else DOWNLOAD_BASE + (if (path.startsWith("/")) path else "/$path")
        val response = http.execute(
            Request.Builder().url(url).get().build(),
            SubtitleSearchHttp.DOWNLOAD_TIMEOUT_MS,
            SubtitleArchive.MAX_COMPRESSED_BYTES
        )
        if (!response.isSuccessful) {
            throw when (response.code) {
                429 -> SubtitleDownloadException(texts.get(R.string.subtitle_search_error_subdl_quota), quotaExceeded = true)
                404, 410 -> SubtitleDownloadException(texts.get(R.string.subtitle_search_error_not_found))
                else -> SubtitleDownloadException(texts.httpError(response.code))
            }
        }
        val name = payload.optString("name").takeIf { it.isNotBlank() && it != "null" }
        return SubtitleArchive.extract(
            payload = response.body,
            nameHint = name,
            season = query.season,
            episode = query.episode,
            videoFileName = query.fileName,
            language = result.language,
            messages = texts.archiveMessages
        )
    }

    suspend fun test(settings: SubtitleSourceSettings): SourceTestResult {
        if (settings.subdlApiKey.isBlank()) {
            return SourceTestResult(false, texts.get(R.string.subtitle_search_error_no_key))
        }
        val probe = SubtitleSearchQuery(kind = SubtitleMediaKind.MOVIE, imdbId = "tt0133093", languages = listOf("en"))
        return try {
            requestSearch(probe, settings.subdlApiKey, perPage = 1)
            SourceTestResult(true, texts.get(R.string.subtitle_search_test_subdl_ok))
        } catch (e: SubtitleProviderException) {
            SourceTestResult(false, e.message.orEmpty())
        }
    }

    companion object {
        private const val SEARCH_URL = "https://api.subdl.com/api/v1/subtitles"
        private const val DOWNLOAD_BASE = "https://dl.subdl.com"
    }
}
