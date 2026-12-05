package com.nuvio.tv.core.subtitles.search

import android.content.Context
import android.util.Log
import com.nuvio.tv.R
import com.nuvio.tv.core.subtitles.sources.SubtitleSourceSettingsStore
import com.nuvio.tv.domain.repository.SubtitleRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import org.json.JSONException
import java.io.IOException
import javax.inject.Inject
import javax.inject.Named
import javax.inject.Singleton

/**
 * Online subtitle search across OpenSubtitles.com, the keyless Stremio
 * OpenSubtitles v3 endpoint, SubDL and the user's Stremio subtitle addons.
 * Providers run in parallel; every finished provider emits a new ranked
 * snapshot. Nothing secret (keys, password, token, URLs with keys) is logged.
 */
@Singleton
class SubtitleSearchService @Inject constructor(
    @ApplicationContext context: Context,
    @Named("validated") okHttpClient: OkHttpClient,
    private val settingsStore: SubtitleSourceSettingsStore,
    subtitleRepository: SubtitleRepository
) {
    private val texts = SubtitleSearchTexts(context)
    private val http = SubtitleSearchHttp(okHttpClient)

    private val openSubtitles = OpenSubtitlesComProvider(http, texts, settingsStore)
    private val openSubtitlesV3 = OpenSubtitlesV3Provider(http, texts)
    private val subdl = SubDlProvider(http, texts)
    private val addons = AddonsProvider(http, texts, subtitleRepository)

    /** Display order of the progress rows. */
    private val providers: List<SubtitleSearchProvider> = listOf(openSubtitles, openSubtitlesV3, subdl, addons)

    fun search(query: SubtitleSearchQuery): Flow<SubtitleSearchUpdate> = channelFlow {
        val settings = settingsStore.current()
        val effective = SubtitleQueryIds.enrich(query)
        val active = providers.filter { provider ->
            settings.isProviderEnabled(provider.id) &&
                provider.isConfigured(settings) &&
                provider.canHandle(effective)
        }
        val v3Active = active.any { it.id == SubtitleProviderIds.OPENSUBTITLES_V3 }
        Log.d(TAG, "search kind=${effective.kind} providers=${active.map { it.id }} langs=${effective.languages}")

        val lock = Mutex()
        val collected = LinkedHashMap<String, List<SubtitleSearchResult>>()

        if (active.isEmpty()) {
            send(SubtitleSearchUpdate.Results(emptyList()))
            send(SubtitleSearchUpdate.Done)
            return@channelFlow
        }

        active.forEach { send(SubtitleSearchUpdate.ProviderStarted(it.id, it.displayName)) }

        val jobs = active.map { provider ->
            launch {
                var error: String? = null
                val found: List<SubtitleSearchResult> = try {
                    withTimeout(PROVIDER_SEARCH_TIMEOUT_MS) { provider.search(effective, settings) }
                } catch (e: TimeoutCancellationException) {
                    error = texts.get(R.string.subtitle_search_error_timeout)
                    emptyList()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    error = userMessage(e)
                    Log.w(TAG, "provider ${provider.id} failed: ${e.javaClass.simpleName}")
                    emptyList()
                }
                val snapshot = lock.withLock {
                    collected[provider.id] = found
                    merge(collected, effective, v3Active)
                }
                send(SubtitleSearchUpdate.Results(snapshot))
                val visibleCount = snapshot.count { it.providerId == provider.id }
                send(SubtitleSearchUpdate.ProviderFinished(provider.id, provider.displayName, visibleCount, error))
            }
        }
        jobs.forEach { it.join() }
        send(SubtitleSearchUpdate.Done)
    }.flowOn(Dispatchers.IO)

    private fun merge(
        collected: Map<String, List<SubtitleSearchResult>>,
        query: SubtitleSearchQuery,
        v3Active: Boolean
    ): List<SubtitleSearchResult> {
        val v3Urls = collected[SubtitleProviderIds.OPENSUBTITLES_V3].orEmpty().map { it.payload }.toHashSet()
        val all = collected.values.flatten().filter { result ->
            if (result.providerId != SubtitleProviderIds.ADDONS) return@filter true
            if (v3Active && addons.isOpenSubtitlesV3Result(result)) return@filter false
            val url = addons.urlOf(result)
            url == null || url !in v3Urls
        }
        return SubtitleRanking.rank(all, query)
    }

    suspend fun download(result: SubtitleSearchResult, query: SubtitleSearchQuery): DownloadedSubtitle =
        withContext(Dispatchers.IO) {
            val provider = providers.firstOrNull { it.id == result.providerId }
                ?: throw SubtitleDownloadException(texts.get(R.string.subtitle_search_error_not_found))
            val settings = settingsStore.current()
            val effective = SubtitleQueryIds.enrich(query)
            try {
                withTimeout(PROVIDER_DOWNLOAD_TIMEOUT_MS) { provider.download(result, effective, settings) }
            } catch (e: TimeoutCancellationException) {
                throw SubtitleDownloadException(texts.get(R.string.subtitle_search_error_timeout))
            } catch (e: CancellationException) {
                throw e
            } catch (e: SubtitleDownloadException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "download from ${provider.id} failed: ${e.javaClass.simpleName}")
                throw SubtitleDownloadException(userMessage(e))
            }
        }

    suspend fun testOpenSubtitles(): SourceTestResult = withContext(Dispatchers.IO) {
        runTest { openSubtitles.test(settingsStore.current()) }
    }

    suspend fun testSubdl(): SourceTestResult = withContext(Dispatchers.IO) {
        runTest { subdl.test(settingsStore.current()) }
    }

    private suspend fun runTest(block: suspend () -> SourceTestResult): SourceTestResult = try {
        withTimeout(PROVIDER_DOWNLOAD_TIMEOUT_MS) { block() }
    } catch (e: TimeoutCancellationException) {
        SourceTestResult(false, texts.get(R.string.subtitle_search_error_timeout))
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        SourceTestResult(false, userMessage(e))
    }

    private fun userMessage(e: Throwable): String = when (e) {
        is SubtitleProviderException -> e.message.orEmpty()
        is SubtitleDownloadException -> e.message.orEmpty()
        is SubtitleSearchHttp.ResponseTooLargeException -> texts.get(R.string.subtitle_search_error_too_large)
        is java.net.SocketTimeoutException, is java.io.InterruptedIOException ->
            texts.get(R.string.subtitle_search_error_timeout)
        is IOException -> texts.get(R.string.subtitle_search_error_network)
        is JSONException -> texts.get(R.string.subtitle_search_error_bad_response)
        else -> texts.get(R.string.subtitle_search_error_download_failed)
    }

    private companion object {
        const val TAG = "SubtitleSearch"
        // Slightly above the per-call OkHttp timeouts, which may run twice (retry / login).
        const val PROVIDER_SEARCH_TIMEOUT_MS = 15_000L
        const val PROVIDER_DOWNLOAD_TIMEOUT_MS = 30_000L
    }
}
