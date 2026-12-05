package com.nuvio.tv.core.subtitles.search

import com.nuvio.tv.core.subtitles.sources.SubtitleSourceSettings

/** One online subtitle source. Implementations do their own IO on Dispatchers.IO. */
internal interface SubtitleSearchProvider {
    val id: String
    val displayName: String

    /** Credentials needed by this source are present. */
    fun isConfigured(settings: SubtitleSourceSettings): Boolean

    /** The query carries enough identity for this source (e.g. an IMDb id). */
    fun canHandle(query: SubtitleSearchQuery): Boolean

    suspend fun search(query: SubtitleSearchQuery, settings: SubtitleSourceSettings): List<SubtitleSearchResult>

    /** Throws [SubtitleDownloadException] with a short user-facing message. */
    suspend fun download(
        result: SubtitleSearchResult,
        query: SubtitleSearchQuery,
        settings: SubtitleSourceSettings
    ): DownloadedSubtitle
}

/** A provider failure whose message is already user-facing. */
internal class SubtitleProviderException(message: String) : Exception(message)
