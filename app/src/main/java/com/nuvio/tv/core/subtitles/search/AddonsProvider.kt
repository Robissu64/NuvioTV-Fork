package com.nuvio.tv.core.subtitles.search

import com.nuvio.tv.R
import com.nuvio.tv.core.subtitles.sources.SubtitleSourceSettings
import com.nuvio.tv.domain.model.Subtitle
import com.nuvio.tv.domain.repository.SubtitleRepository
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Request
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.atomic.AtomicReference

/**
 * The user's installed Stremio subtitle addons, queried through the existing
 * [SubtitleRepository] regardless of the player's "addon subtitles" toggle
 * (that toggle only governs automatic fetching during playback).
 */
internal class AddonsProvider(
    private val http: SubtitleSearchHttp,
    private val texts: SubtitleSearchTexts,
    private val subtitleRepository: SubtitleRepository
) : SubtitleSearchProvider {

    override val id: String = SubtitleProviderIds.ADDONS
    override val displayName: String get() = texts.get(R.string.subtitle_search_provider_addons)

    override fun isConfigured(settings: SubtitleSourceSettings): Boolean = true

    override fun canHandle(query: SubtitleSearchQuery): Boolean = addonIds(query) != null

    private data class AddonIds(val type: String, val id: String, val videoId: String?)

    private fun addonIds(query: SubtitleSearchQuery): AddonIds? {
        val isEpisode = query.kind == SubtitleMediaKind.EPISODE
        val type = query.stremioType?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() }
            ?: if (isEpisode) "series" else "movie"
        val stremioId = query.stremioId?.trim()?.takeIf { it.isNotEmpty() }
        if (stremioId != null) {
            val parts = stremioId.split(':')
            val looksEpisode = parts.size >= 3 &&
                parts[parts.size - 1].toIntOrNull() != null && parts[parts.size - 2].toIntOrNull() != null
            val baseId = if (looksEpisode) parts.dropLast(2).joinToString(":") else stremioId
            return AddonIds(type, baseId, stremioId)
        }
        val imdb = SubtitleQueryIds.imdbId(query) ?: return null
        if (isEpisode) {
            val season = query.season ?: return null
            val episode = query.episode ?: return null
            return AddonIds(type, imdb, "$imdb:$season:$episode")
        }
        return AddonIds(type, imdb, imdb)
    }

    override suspend fun search(
        query: SubtitleSearchQuery,
        settings: SubtitleSourceSettings
    ): List<SubtitleSearchResult> {
        val ids = addonIds(query) ?: return emptyList()
        // Slow addons must not cost the fast ones their results: keep the
        // progressive snapshot and return it when the overall budget runs out.
        val partial = AtomicReference<List<Subtitle>>(emptyList())
        val subtitles = withTimeoutOrNull(SEARCH_BUDGET_MS) {
            subtitleRepository.getSubtitles(
                type = ids.type,
                id = ids.id,
                videoId = ids.videoId,
                videoHash = query.videoHash,
                videoSize = query.videoSize,
                filename = query.fileName,
                onSubtitlesEmitted = { snapshot -> partial.set(snapshot) }
            )
        } ?: partial.get()
        return subtitles
            .asSequence()
            .filter { !it.isLocal && it.url.startsWith("http") }
            .distinctBy { it.url }
            .map { toResult(it) }
            .toList()
    }

    /**
     * True for results of the "OpenSubtitles v3" addon, which the native
     * [OpenSubtitlesV3Provider] already covers (the service drops them when it ran).
     */
    fun isOpenSubtitlesV3Result(result: SubtitleSearchResult): Boolean {
        val name = result.providerName.lowercase(Locale.ROOT)
        return name.contains("opensubtitles v3") || name.contains("opensubtitles-v3") ||
            urlOf(result)?.contains("opensubtitles-v3.strem.io") == true
    }

    private fun toResult(subtitle: Subtitle): SubtitleSearchResult {
        val urlName = subtitle.url.substringBefore('?').substringAfterLast('/')
            .takeIf { SubtitleArchive.subtitleExtension(it) != null }
        val payload = JSONObject().put("url", subtitle.url)
        subtitle.headers?.takeIf { it.isNotEmpty() }?.let { headers ->
            val obj = JSONObject()
            headers.forEach { (k, v) -> obj.put(k, v) }
            payload.put("headers", obj)
        }
        return SubtitleSearchResult(
            providerId = id,
            providerName = subtitle.addonName.ifBlank { displayName },
            resultId = subtitle.addonName + "|" + subtitle.id + "|" + subtitle.url.hashCode(),
            language = SubtitleLanguageCodes.normalize(subtitle.lang),
            release = null,
            fileName = urlName,
            hearingImpaired = null,
            downloadCount = null,
            hashMatch = false,
            fps = null,
            format = urlName?.let { SubtitleArchive.subtitleExtension(it) },
            aiTranslated = false,
            payload = payload.toString()
        )
    }

    /** Payload URL of an addon result (used by the service to drop duplicates of native sources). */
    fun urlOf(result: SubtitleSearchResult): String? =
        runCatching { JSONObject(result.payload).optString("url") }.getOrNull()?.takeIf { it.isNotBlank() }

    override suspend fun download(
        result: SubtitleSearchResult,
        query: SubtitleSearchQuery,
        settings: SubtitleSourceSettings
    ): DownloadedSubtitle {
        val payload = runCatching { JSONObject(result.payload) }.getOrNull()
            ?: throw SubtitleDownloadException(texts.get(R.string.subtitle_search_error_not_found))
        val url = payload.optString("url").takeIf { it.startsWith("http") }
            ?: throw SubtitleDownloadException(texts.get(R.string.subtitle_search_error_not_found))
        val builder = Request.Builder().url(url).get()
        payload.optJSONObject("headers")?.let { headers ->
            val keys = headers.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                if (!k.equals("User-Agent", ignoreCase = true)) builder.header(k, headers.optString(k))
            }
        }
        val response = http.execute(builder.build(), SubtitleSearchHttp.DOWNLOAD_TIMEOUT_MS, SubtitleArchive.MAX_COMPRESSED_BYTES)
        if (!response.isSuccessful) {
            throw SubtitleDownloadException(
                if (response.code == 404 || response.code == 410) texts.get(R.string.subtitle_search_error_not_found)
                else texts.httpError(response.code)
            )
        }
        val headerName = response.headers["Content-Disposition"]
            ?.let { Regex("filename\\*?=(?:UTF-8'')?\"?([^\";]+)\"?", RegexOption.IGNORE_CASE).find(it)?.groupValues?.get(1) }
        return SubtitleArchive.extract(
            payload = response.body,
            nameHint = headerName ?: result.fileName,
            season = query.season,
            episode = query.episode,
            videoFileName = query.fileName,
            language = result.language,
            messages = texts.archiveMessages
        )
    }

    private companion object {
        /** Below the service's per-provider budget (15 s). */
        const val SEARCH_BUDGET_MS = 13_000L
    }
}
