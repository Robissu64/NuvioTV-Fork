package com.nuvio.tv.core.subtitles.search

import android.os.SystemClock
import com.nuvio.tv.R
import com.nuvio.tv.core.subtitles.sources.SubtitleSourceSettings
import com.nuvio.tv.core.subtitles.sources.SubtitleSourceSettingsStore
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.Locale

/**
 * OpenSubtitles.com REST v1. Requires the user's own API key; an optional
 * account login raises the daily download quota (5/IP anonymous, 20 free).
 * The key, password and token are never logged.
 */
internal class OpenSubtitlesComProvider(
    private val http: SubtitleSearchHttp,
    private val texts: SubtitleSearchTexts,
    private val settingsStore: SubtitleSourceSettingsStore
) : SubtitleSearchProvider {

    override val id: String = SubtitleProviderIds.OPENSUBTITLES
    override val displayName: String get() = texts.get(R.string.subtitle_search_provider_opensubtitles)

    private class Session(
        val token: String,
        val baseUrl: String,
        val identity: String,
        val expiresAtMs: Long,
        val allowedDownloads: Int?
    )

    private val loginMutex = Mutex()
    @Volatile private var session: Session? = null
    @Volatile private var lastLoginAttemptMs = 0L
    /**
     * Key+username+password identity whose login got a 401: not retried (downloads go
     * anonymous with the API key) until the user changes the credentials.
     */
    @Volatile private var failedLoginIdentity: String? = null

    override fun isConfigured(settings: SubtitleSourceSettings): Boolean = settings.openSubtitlesApiKey.isNotBlank()

    override fun canHandle(query: SubtitleSearchQuery): Boolean {
        if (SubtitleQueryIds.imdbId(query) != null || SubtitleQueryIds.tmdbId(query) != null) return true
        if (!query.videoHash.isNullOrBlank()) return true
        return SubtitleQueryIds.titleAndYear(query).first != null
    }

    // ---------------------------------------------------------------- search

    override suspend fun search(
        query: SubtitleSearchQuery,
        settings: SubtitleSourceSettings
    ): List<SubtitleSearchResult> {
        val key = settings.openSubtitlesApiKey
        val active = currentSession(settings)
        var token = active?.token
        var url = buildSearchUrl(active?.baseUrl ?: DEFAULT_BASE_URL, query) ?: return emptyList()
        var response = executeSearch(url, key, token)
        if (response.code == 401 && token != null) {
            // The cached token was rejected (revoked, logged out elsewhere): search does not
            // need a login, so drop the session and retry anonymously with the key alone.
            if (session === active) session = null
            token = null
            url = buildSearchUrl(DEFAULT_BASE_URL, query) ?: return emptyList()
            response = executeSearch(url, key, token)
        }
        if (response.code == 429) {
            delay(1_100)
            response = executeSearch(url, key, token)
        }
        when {
            response.code == 401 || response.code == 403 ->
                throw SubtitleProviderException(texts.get(R.string.subtitle_search_error_invalid_key))
            response.code == 429 ->
                throw SubtitleProviderException(texts.get(R.string.subtitle_search_error_rate_limited))
            !response.isSuccessful -> throw SubtitleProviderException(texts.httpError(response.code))
        }
        return parseSearch(JSONObject(response.text()))
    }

    private suspend fun executeSearch(url: HttpUrl, key: String, token: String?): SubtitleHttpResponse =
        http.execute(
            apiRequest(url.toString(), key, token).get().build(),
            SubtitleSearchHttp.SEARCH_TIMEOUT_MS,
            SubtitleSearchHttp.MAX_JSON_BYTES
        )

    private fun buildSearchUrl(base: String, query: SubtitleSearchQuery): HttpUrl? {
        val params = sortedMapOf<String, String>()
        val imdb = SubtitleQueryIds.imdbId(query)?.let { SubtitleQueryIds.numericImdb(it) }
        val tmdb = SubtitleQueryIds.tmdbId(query)
        val isEpisode = query.kind == SubtitleMediaKind.EPISODE
        if (isEpisode) {
            if (imdb != null) {
                params["parent_imdb_id"] = imdb
            } else if (tmdb != null) {
                params["parent_tmdb_id"] = tmdb.toString()
            }
            query.season?.let { params["season_number"] = it.toString() }
            query.episode?.let { params["episode_number"] = it.toString() }
            params["type"] = "episode"
        } else {
            if (imdb != null) {
                params["imdb_id"] = imdb
            } else if (tmdb != null) {
                params["tmdb_id"] = tmdb.toString()
            }
            params["type"] = "movie"
        }
        if (imdb == null && tmdb == null) {
            val (title, year) = SubtitleQueryIds.titleAndYear(query)
            if (title != null) {
                params["query"] = title.lowercase(Locale.ROOT)
                if (!isEpisode && year != null) params["year"] = year.toString()
            }
        }
        query.videoHash?.let { params["moviehash"] = it.lowercase(Locale.ROOT) }
        if (params.keys.none { it in IDENTITY_PARAMS }) return null

        val languages = query.languages.mapNotNull { SubtitleLanguageCodes.toOpenSubtitlesCode(it) }
            .distinct()
            .sorted()
        if (languages.isNotEmpty()) params["languages"] = languages.joinToString(",")
        params["order_by"] = "download_count"

        val builder = ("$base/subtitles").toHttpUrlOrNull()?.newBuilder() ?: return null
        // Alphabetical, lowercase parameters avoid OpenSubtitles' normalizing redirect.
        for ((name, value) in params) builder.addQueryParameter(name, value)
        return builder.build()
    }

    private fun parseSearch(json: JSONObject): List<SubtitleSearchResult> {
        val data = json.optJSONArray("data") ?: return emptyList()
        val results = ArrayList<SubtitleSearchResult>(data.length())
        for (i in 0 until data.length()) {
            val attrs = data.optJSONObject(i)?.optJSONObject("attributes") ?: continue
            val file = attrs.optJSONArray("files")?.optJSONObject(0) ?: continue
            val fileId = file.optLong("file_id", -1L).takeIf { it > 0 } ?: continue
            val fileName = file.optString("file_name").takeIf { it.isNotBlank() && it != "null" }
            val release = attrs.optString("release").takeIf { it.isNotBlank() && it != "null" }
            val fps = attrs.optDouble("fps", Double.NaN).takeIf { !it.isNaN() && it > 0 }
            val payload = JSONObject()
                .put("file_id", fileId)
                .put("file_name", fileName ?: JSONObject.NULL)
                .toString()
            results += SubtitleSearchResult(
                providerId = id,
                providerName = displayName,
                resultId = fileId.toString(),
                language = SubtitleLanguageCodes.normalize(attrs.optString("language")),
                release = release,
                fileName = fileName,
                hearingImpaired = if (attrs.has("hearing_impaired")) attrs.optBoolean("hearing_impaired") else null,
                downloadCount = if (attrs.has("download_count")) attrs.optInt("download_count") else null,
                hashMatch = attrs.optBoolean("moviehash_match", false),
                fps = fps,
                format = attrs.optString("format").takeIf { it.isNotBlank() && it != "null" },
                aiTranslated = attrs.optBoolean("ai_translated", false) || attrs.optBoolean("machine_translated", false),
                payload = payload
            )
        }
        return results
    }

    // -------------------------------------------------------------- download

    override suspend fun download(
        result: SubtitleSearchResult,
        query: SubtitleSearchQuery,
        settings: SubtitleSourceSettings
    ): DownloadedSubtitle {
        val key = settings.openSubtitlesApiKey
        if (key.isBlank()) throw SubtitleDownloadException(texts.get(R.string.subtitle_search_error_no_key))
        val payload = JSONObject(result.payload)
        val fileId = payload.optLong("file_id", -1L)
        if (fileId <= 0) throw SubtitleDownloadException(texts.get(R.string.subtitle_search_error_not_found))
        val fileName = payload.optString("file_name").takeIf { it.isNotBlank() && it != "null" }

        var activeSession = ensureSession(settings)
        var response = postDownload(activeSession, key, fileId)
        if (response.code == 401 && activeSession != null) {
            // Token expired or revoked: log in again once with the stored credentials.
            session = null
            activeSession = ensureSession(settings, force = true)
            response = postDownload(activeSession, key, fileId)
        }
        if (response.code == 429 && !isQuotaResponse(response)) {
            delay(1_100)
            response = postDownload(activeSession, key, fileId)
        }

        if (!response.isSuccessful) {
            val error = mapDownloadError(response, loggedIn = activeSession != null)
            // Stored login rejected and the anonymous fallback failed too (usually the
            // 5/day anonymous quota): the actionable fix is the username/password.
            if (activeSession == null && settings.hasOpenSubtitlesLogin && failedLoginIdentity != null &&
                (error.quotaExceeded || response.code == 401 || response.code == 403)
            ) {
                throw SubtitleDownloadException(texts.get(R.string.subtitle_search_error_login_failed), quotaExceeded = error.quotaExceeded)
            }
            throw error
        }
        val json = runCatching { JSONObject(response.text()) }.getOrNull()
            ?: throw SubtitleDownloadException(texts.get(R.string.subtitle_search_error_download_failed))
        val link = json.optString("link").takeIf { it.startsWith("http") }
            ?: throw SubtitleDownloadException(texts.get(R.string.subtitle_search_error_download_failed))
        val linkName = json.optString("file_name").takeIf { it.isNotBlank() && it != "null" }

        val fileResponse = http.execute(
            Request.Builder().url(link).get().build(),
            SubtitleSearchHttp.DOWNLOAD_TIMEOUT_MS,
            SubtitleArchive.MAX_COMPRESSED_BYTES
        )
        if (!fileResponse.isSuccessful) throw SubtitleDownloadException(texts.httpError(fileResponse.code))
        return SubtitleArchive.extract(
            payload = fileResponse.body,
            nameHint = linkName ?: fileName,
            season = query.season,
            episode = query.episode,
            videoFileName = query.fileName,
            language = result.language,
            messages = texts.archiveMessages
        )
    }

    private suspend fun postDownload(session: Session?, key: String, fileId: Long): SubtitleHttpResponse {
        val body = JSONObject().put("file_id", fileId).toString().toRequestBody(JSON)
        val base = session?.baseUrl ?: DEFAULT_BASE_URL
        return http.execute(
            apiRequest("$base/download", key, session?.token).post(body).build(),
            SubtitleSearchHttp.DOWNLOAD_TIMEOUT_MS,
            SubtitleSearchHttp.MAX_JSON_BYTES
        )
    }

    private fun isQuotaResponse(response: SubtitleHttpResponse): Boolean {
        val text = runCatching { response.text() }.getOrDefault("")
        val json = runCatching { JSONObject(text) }.getOrNull()
        if (json != null && json.has("remaining") && json.optInt("remaining", 1) <= 0) return true
        val message = (json?.optString("message") ?: text).lowercase(Locale.ROOT)
        return "download" in message && ("limit" in message || "quota" in message || "allowed" in message)
    }

    private fun mapDownloadError(response: SubtitleHttpResponse, loggedIn: Boolean): SubtitleDownloadException {
        val json = runCatching { JSONObject(response.text()) }.getOrNull()
        if (response.code == 406 || (response.code == 429 && isQuotaResponse(response))) {
            val reset = formatReset(json)
            val message = when {
                loggedIn && reset != null -> texts.get(R.string.subtitle_search_error_quota_logged_in, reset)
                loggedIn -> texts.get(R.string.subtitle_search_error_quota_logged_in_no_reset)
                reset != null -> texts.get(R.string.subtitle_search_error_quota_anonymous, reset)
                else -> texts.get(R.string.subtitle_search_error_quota_anonymous_no_reset)
            }
            return SubtitleDownloadException(message, quotaExceeded = true)
        }
        return when (response.code) {
            401, 403 -> SubtitleDownloadException(
                texts.get(if (loggedIn) R.string.subtitle_search_error_login_failed else R.string.subtitle_search_error_invalid_key)
            )
            404, 410 -> SubtitleDownloadException(texts.get(R.string.subtitle_search_error_not_found))
            429 -> SubtitleDownloadException(texts.get(R.string.subtitle_search_error_rate_limited))
            else -> SubtitleDownloadException(texts.httpError(response.code))
        }
    }

    /** "5h 12min" from reset_time_utc (language neutral), else the server's English reset_time. */
    private fun formatReset(json: JSONObject?): String? {
        if (json == null) return null
        val utc = json.optString("reset_time_utc").takeIf { it.isNotBlank() && it != "null" }
        if (utc != null) {
            val minutes = runCatching {
                java.time.Duration.between(java.time.Instant.now(), java.time.Instant.parse(utc)).toMinutes()
            }.getOrNull()
            if (minutes != null && minutes >= 0) {
                val h = minutes / 60
                val m = minutes % 60
                return if (h > 0) "${h}h ${m}min" else "${m.coerceAtLeast(1)}min"
            }
        }
        return json.optString("reset_time").takeIf { it.isNotBlank() && it != "null" }
    }

    // ----------------------------------------------------------------- login

    private fun identityOf(settings: SubtitleSourceSettings): String =
        (settings.openSubtitlesApiKey.hashCode() * 31 + settings.openSubtitlesUsername.lowercase(Locale.ROOT).hashCode()).toString()

    private fun loginIdentityOf(settings: SubtitleSourceSettings, password: String): String =
        identityOf(settings) + "|" + password.hashCode()

    private fun currentSession(settings: SubtitleSourceSettings): Session? {
        val s = session ?: return null
        if (s.identity != identityOf(settings) || SystemClock.elapsedRealtime() >= s.expiresAtMs) return null
        return s
    }

    /** Logged-in session when credentials exist (null = anonymous). */
    private suspend fun ensureSession(settings: SubtitleSourceSettings, force: Boolean = false): Session? {
        if (!settings.hasOpenSubtitlesLogin) return null
        if (!force) currentSession(settings)?.let { return it }
        return loginMutex.withLock {
            if (!force) currentSession(settings)?.let { return@withLock it }
            val password = settingsStore.openSubtitlesPassword() ?: return@withLock null
            val loginIdentity = loginIdentityOf(settings, password)
            // A rejected login is not sent again on every click: go anonymous instead.
            if (failedLoginIdentity == loginIdentity) return@withLock null
            try {
                login(settings, password)
            } catch (e: SubtitleDownloadException) {
                if (failedLoginIdentity == loginIdentity) null else throw e
            }
        }
    }

    /** Throws SubtitleDownloadException on bad credentials, returns the new session. */
    private suspend fun login(settings: SubtitleSourceSettings, password: String): Session {
        // OpenSubtitles allows 1 login request per second.
        val wait = 1_100L - (SystemClock.elapsedRealtime() - lastLoginAttemptMs)
        if (wait > 0) delay(wait)
        lastLoginAttemptMs = SystemClock.elapsedRealtime()
        val body = JSONObject()
            .put("username", settings.openSubtitlesUsername)
            .put("password", password)
            .toString()
            .toRequestBody(JSON)
        val response = http.execute(
            apiRequest("$DEFAULT_BASE_URL/login", settings.openSubtitlesApiKey, token = null).post(body).build(),
            SubtitleSearchHttp.SEARCH_TIMEOUT_MS,
            SubtitleSearchHttp.MAX_JSON_BYTES
        )
        if (response.code == 401) {
            failedLoginIdentity = loginIdentityOf(settings, password)
            throw SubtitleDownloadException(texts.get(R.string.subtitle_search_error_login_failed))
        }
        if (response.code == 403) throw SubtitleDownloadException(texts.get(R.string.subtitle_search_error_invalid_key))
        if (response.code == 429) throw SubtitleDownloadException(texts.get(R.string.subtitle_search_error_rate_limited))
        if (!response.isSuccessful) throw SubtitleDownloadException(texts.httpError(response.code))
        val json = runCatching { JSONObject(response.text()) }.getOrNull()
            ?: throw SubtitleDownloadException(texts.get(R.string.subtitle_search_error_login_failed))
        val token = json.optString("token").takeIf { it.isNotBlank() && it != "null" }
            ?: throw SubtitleDownloadException(texts.get(R.string.subtitle_search_error_login_failed))
        val baseUrl = normalizeBaseUrl(json.optString("base_url"))
        val allowed = json.optJSONObject("user")?.let { user ->
            if (user.has("allowed_downloads")) user.optInt("allowed_downloads") else null
        }
        val newSession = Session(
            token = token,
            baseUrl = baseUrl,
            identity = identityOf(settings),
            expiresAtMs = SystemClock.elapsedRealtime() + TOKEN_LIFETIME_MS,
            allowedDownloads = allowed
        )
        failedLoginIdentity = null
        session = newSession
        return newSession
    }

    private fun normalizeBaseUrl(raw: String?): String {
        val host = raw?.trim()?.takeIf { it.isNotEmpty() && it != "null" } ?: return DEFAULT_BASE_URL
        val withScheme = if (host.startsWith("http://") || host.startsWith("https://")) host else "https://$host"
        val parsed = withScheme.toHttpUrlOrNull() ?: return DEFAULT_BASE_URL
        // Only accept OpenSubtitles hosts: the token must never go anywhere else.
        val parsedHost = parsed.host.lowercase(Locale.ROOT)
        if (parsedHost != "opensubtitles.com" && !parsedHost.endsWith(".opensubtitles.com")) return DEFAULT_BASE_URL
        val path = parsed.encodedPath.trimEnd('/')
        val apiPath = if (path.endsWith("/api/v1")) path else "$path/api/v1"
        return "https://${parsed.host}$apiPath"
    }

    // ------------------------------------------------------------------ test

    suspend fun test(settings: SubtitleSourceSettings): SourceTestResult {
        val key = settings.openSubtitlesApiKey
        if (key.isBlank()) return SourceTestResult(false, texts.get(R.string.subtitle_search_error_no_key))
        if (settings.hasOpenSubtitlesLogin) {
            val password = settingsStore.openSubtitlesPassword()
                ?: return SourceTestResult(false, texts.get(R.string.subtitle_search_error_password_lost))
            val newSession = try {
                loginMutex.withLock { login(settings, password) }
            } catch (e: SubtitleDownloadException) {
                return SourceTestResult(false, e.message.orEmpty())
            }
            val info = runCatching {
                http.execute(
                    apiRequest("${newSession.baseUrl}/infos/user", key, newSession.token).get().build(),
                    SubtitleSearchHttp.SEARCH_TIMEOUT_MS,
                    SubtitleSearchHttp.MAX_JSON_BYTES
                )
            }.getOrNull()
            val data = info?.takeIf { it.isSuccessful }
                ?.let { runCatching { JSONObject(it.text()).optJSONObject("data") }.getOrNull() }
            val remaining = data?.takeIf { it.has("remaining_downloads") }?.optInt("remaining_downloads")
            val allowed = data?.takeIf { it.has("allowed_downloads") }?.optInt("allowed_downloads")
                ?: newSession.allowedDownloads
            val user = settings.openSubtitlesUsername
            val message = if (remaining != null && allowed != null) {
                texts.get(R.string.subtitle_search_test_os_logged_in, user, remaining, allowed)
            } else {
                texts.get(R.string.subtitle_search_test_os_logged_in_basic, user)
            }
            return SourceTestResult(true, message)
        }
        val response = http.execute(
            apiRequest("$DEFAULT_BASE_URL/infos/formats", key, token = null).get().build(),
            SubtitleSearchHttp.SEARCH_TIMEOUT_MS,
            SubtitleSearchHttp.MAX_JSON_BYTES
        )
        return when {
            response.isSuccessful -> SourceTestResult(true, texts.get(R.string.subtitle_search_test_os_anonymous))
            response.code == 401 || response.code == 403 ->
                SourceTestResult(false, texts.get(R.string.subtitle_search_error_invalid_key))
            response.code == 429 -> SourceTestResult(false, texts.get(R.string.subtitle_search_error_rate_limited))
            else -> SourceTestResult(false, texts.httpError(response.code))
        }
    }

    private fun apiRequest(url: String, apiKey: String, token: String?): Request.Builder {
        val builder = Request.Builder()
            .url(url)
            .header("Api-Key", apiKey)
            .header("Accept", "application/json")
        if (!token.isNullOrBlank()) builder.header("Authorization", "Bearer $token")
        return builder
    }

    companion object {
        const val DEFAULT_BASE_URL = "https://api.opensubtitles.com/api/v1"
        private const val TOKEN_LIFETIME_MS = 23L * 60 * 60 * 1000
        private val JSON = "application/json".toMediaType()
        private val IDENTITY_PARAMS = setOf(
            "imdb_id", "tmdb_id", "parent_imdb_id", "parent_tmdb_id", "query", "moviehash"
        )
    }
}
