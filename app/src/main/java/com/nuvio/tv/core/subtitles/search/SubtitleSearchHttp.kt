package com.nuvio.tv.core.subtitles.search

import android.content.Context
import com.nuvio.tv.BuildConfig
import com.nuvio.tv.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Headers
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal class SubtitleHttpResponse(
    val code: Int,
    val headers: Headers,
    val body: ByteArray
) {
    val isSuccessful: Boolean get() = code in 200..299
    fun text(): String = body.toString(Charsets.UTF_8)
}

/**
 * Thin OkHttp wrapper for the subtitle sources: cancellable calls, per-call
 * timeout, bounded body reads. Never logs URLs, headers or bodies (they carry
 * API keys and tokens).
 */
internal class SubtitleSearchHttp(baseClient: OkHttpClient) {

    val userAgent: String = "NuvioTV v" + BuildConfig.VERSION_NAME.ifBlank { "dev" }

    private val client: OkHttpClient = baseClient.newBuilder()
        .cache(null)
        .followRedirects(true)
        .followSslRedirects(true)
        // Runs after the base client's interceptors, so this User-Agent wins
        // (OpenSubtitles requires "<app name> v<version>").
        .addInterceptor { chain ->
            chain.proceed(chain.request().newBuilder().header("User-Agent", userAgent).build())
        }
        .build()

    suspend fun execute(request: Request, timeoutMs: Long, maxBytes: Int): SubtitleHttpResponse =
        withContext(Dispatchers.IO) {
            val call = client.newCall(request)
            call.timeout().timeout(timeoutMs, TimeUnit.MILLISECONDS)
            call.await().use { response ->
                SubtitleHttpResponse(
                    code = response.code,
                    headers = response.headers,
                    body = readBounded(response, maxBytes)
                )
            }
        }

    private fun readBounded(response: Response, maxBytes: Int): ByteArray {
        val body = response.body ?: return ByteArray(0)
        val declared = body.contentLength()
        if (declared > maxBytes) throw ResponseTooLargeException()
        val out = ByteArrayOutputStream(if (declared in 1..maxBytes) declared.toInt() else 8192)
        body.byteStream().use { input ->
            val buffer = ByteArray(16 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                if (out.size().toLong() + n > maxBytes) throw ResponseTooLargeException()
                out.write(buffer, 0, n)
            }
        }
        return out.toByteArray()
    }

    class ResponseTooLargeException : IOException("response too large")

    private suspend fun Call.await(): Response = suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation {
            try {
                cancel()
            } catch (_: Throwable) {
            }
        }
        enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (continuation.isActive) continuation.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                if (continuation.isActive) continuation.resume(response) else response.close()
            }
        })
    }

    companion object {
        const val SEARCH_TIMEOUT_MS = 12_000L
        const val DOWNLOAD_TIMEOUT_MS = 20_000L
        const val MAX_JSON_BYTES = 4 * 1024 * 1024
    }
}

/** Localized user-facing texts for the search service and providers. */
internal class SubtitleSearchTexts(private val context: Context) {
    fun get(resId: Int, vararg args: Any): String =
        if (args.isEmpty()) context.getString(resId) else context.getString(resId, *args)

    val archiveMessages: SubtitleArchive.Messages
        get() = SubtitleArchive.Messages(
            tooLarge = get(R.string.subtitle_search_error_too_large),
            emptyArchive = get(R.string.subtitle_search_error_empty_archive),
            episodeMissing = get(R.string.subtitle_search_error_episode_missing),
            invalid = get(R.string.subtitle_search_error_invalid_file)
        )

    fun httpError(code: Int): String = get(R.string.subtitle_search_error_http, code)
}
