package com.nuvio.tv.ui.screens.player

import android.net.Uri
import android.util.Log
import androidx.media3.common.Player
import com.nuvio.tv.R
import com.nuvio.tv.core.player.LocalSubtitleFiles
import com.nuvio.tv.core.player.OpenSubtitlesHasher
import com.nuvio.tv.core.subtitles.search.ReleaseNameParser
import com.nuvio.tv.core.subtitles.search.SubtitleDownloadException
import com.nuvio.tv.core.subtitles.search.SubtitleLanguageCodes
import com.nuvio.tv.core.subtitles.search.SubtitleMediaKind
import com.nuvio.tv.core.subtitles.search.SubtitleProviderIds
import com.nuvio.tv.core.subtitles.search.SubtitleSearchQuery
import com.nuvio.tv.core.subtitles.search.SubtitleSearchResult
import com.nuvio.tv.core.subtitles.search.SubtitleSearchUpdate
import com.nuvio.tv.core.subtitles.sources.SubtitleSourceSettings
import com.nuvio.tv.data.local.SUBTITLE_LANGUAGE_FORCED
import com.nuvio.tv.domain.model.Subtitle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import java.util.concurrent.TimeUnit

// V1.9: online subtitle search, downloaded subtitles kept per media and restored on reopen.

internal const val DOWNLOADED_SUBTITLE_ID_PREFIX = "local:dl:"
internal const val MAX_LOCAL_SUBTITLE_IMPORTS = 5
private const val SEARCH_TAG = "SubtitleSearchUi"
private const val SEARCH_HASH_TIMEOUT_MS = 6_000L
private val IMDB_ID_PATTERN = Regex("^tt\\d{5,10}$")
private val YEAR_PATTERN = Regex("(19|20)\\d{2}")

internal fun Subtitle.isDownloadedSubtitle(): Boolean = id.startsWith(DOWNLOADED_SUBTITLE_ID_PREFIX)

/**
 * Identity of the current title/episode for downloaded subtitles: the stremio video id
 * (Cinemeta "tt...:S:E", "tmdb:..."), else content id + episode, else the file name or
 * title (externally opened files), else the stream URL without its query.
 */
internal fun PlayerRuntimeController.downloadedSubtitleMediaKey(): String {
    currentVideoId?.trim()?.takeIf { it.isNotBlank() }?.let { return "id:${it.lowercase(Locale.ROOT)}" }
    contentId?.trim()?.takeIf { it.isNotBlank() }?.let { id ->
        val season = currentSeason
        val episode = currentEpisode
        val suffix = if (season != null && episode != null && !id.contains(':')) ":$season:$episode" else ""
        return "id:${id.lowercase(Locale.ROOT)}$suffix"
    }
    currentFilename?.trim()?.takeIf { it.isNotBlank() }?.let { return "file:${it.lowercase(Locale.ROOT)}" }
    title.trim().takeIf { it.isNotBlank() }?.let { return "title:${it.lowercase(Locale.ROOT)}" }
    return "stream:${currentStreamUrl.substringBefore('?')}"
}

/** Preferred + secondary subtitle language (normalized), then English as the last fallback. */
internal fun PlayerRuntimeController.subtitleSearchLanguages(): List<String> {
    val style = _uiState.value.subtitleStyle
    val configured = listOfNotNull(style.preferredLanguage, style.secondaryPreferredLanguage)
        .map { it.trim() }
        .filter { it.isNotBlank() && !it.equals("none", true) && !it.equals(SUBTITLE_LANGUAGE_FORCED, true) }
        .map { SubtitleLanguageCodes.normalize(it) }
        .filter { it != SubtitleLanguageCodes.UNDETERMINED }
    val primary = configured.ifEmpty {
        listOf(SubtitleLanguageCodes.normalize(Locale.getDefault().toLanguageTag()))
            .filter { it != SubtitleLanguageCodes.UNDETERMINED }
    }
    return (primary + "en").distinct()
}

/**
 * Builds the search query from what the player already knows: Cinemeta/tmdb ids from
 * the video/content id, season/episode, title/year from the navigation args (parsed from
 * the file name for externally opened files), the OpenSubtitles hash and the exact
 * type/id pair the addon subtitle fetch uses.
 */
internal suspend fun PlayerRuntimeController.buildSubtitleSearchQuery(): SubtitleSearchQuery {
    var imdbId: String? = null
    var tmdbId: Int? = null
    var season: Int? = null
    var episode: Int? = null
    listOfNotNull(currentVideoId, contentId).map { it.trim() }.filter { it.isNotBlank() }.forEach { raw ->
        val parts = raw.split(':')
        val head = parts.first().lowercase(Locale.ROOT)
        if (imdbId == null && tmdbId == null) {
            if (IMDB_ID_PATTERN.matches(head)) {
                imdbId = head
                if (parts.size >= 3) {
                    season = season ?: parts[1].toIntOrNull()
                    episode = episode ?: parts[2].toIntOrNull()
                }
            } else if (head == "tmdb" && parts.size >= 2) {
                tmdbId = parts[1].toIntOrNull()?.takeIf { it > 0 }
                if (parts.size >= 4) {
                    season = season ?: parts[2].toIntOrNull()
                    episode = episode ?: parts[3].toIntOrNull()
                }
            }
        }
    }
    if (season == null) season = currentSeason
    if (episode == null) episode = currentEpisode

    val type = contentType?.lowercase(Locale.ROOT)
    val fileName = currentFilename?.takeIf { it.isNotBlank() }
    val navTitle = title.takeIf { it.isNotBlank() }
    val parsed = (fileName ?: navTitle)?.let { runCatching { ReleaseNameParser.parse(it) }.getOrNull() }
    val hasIds = imdbId != null || tmdbId != null
    if (!hasIds) {
        if (season == null) season = parsed?.season
        if (episode == null) episode = parsed?.episode
    }
    val isEpisode = type == "series" || type == "tv" || (season != null && episode != null)
    val baseTitle = if (isEpisode) contentName?.takeIf { it.isNotBlank() } ?: navTitle else navTitle ?: contentName
    val titleLooksLikeFile = baseTitle == null ||
        LocalSubtitleFiles.extension(baseTitle) != null ||
        baseTitle.substringAfterLast('.', "").lowercase(Locale.ROOT) in setOf("mkv", "mp4", "avi", "m4v", "ts", "webm") ||
        (baseTitle.count { it == '.' } >= 3 && !baseTitle.contains(' '))
    val searchTitle = if (!hasIds && titleLooksLikeFile) parsed?.title ?: baseTitle else baseTitle ?: parsed?.title
    val searchYear = year?.let { YEAR_PATTERN.find(it)?.value?.toIntOrNull() } ?: parsed?.year

    val hashUrl = currentStreamUrl
    if (currentVideoHash == null && hashUrl.startsWith("http", ignoreCase = true) &&
        subtitleSearchHashAttemptedUrl != hashUrl
    ) {
        val hashHeaders = currentHeaders
        // Blocking OkHttp calls ignore coroutine cancellation: every call gets a real
        // callTimeout, and the hash runs detached so the search waits at most
        // SEARCH_HASH_TIMEOUT_MS for it (a late result is dropped).
        val hashJob = scope.async(Dispatchers.IO) {
            try {
                val client = PlayerPlaybackNetworking.createHttpClient(hashHeaders).newBuilder()
                    .callTimeout(SEARCH_HASH_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                    .retryOnConnectionFailure(false)
                    .build()
                OpenSubtitlesHasher.compute(hashUrl, hashHeaders, client)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
        }
        val hashed = withTimeoutOrNull(SEARCH_HASH_TIMEOUT_MS) { hashJob.await() }
        subtitleSearchHashAttemptedUrl = hashUrl
        // A source switch meanwhile set its own hash: never overwrite it with this one.
        if (hashed != null && currentStreamUrl == hashUrl && currentVideoHash == null) {
            currentVideoHash = hashed.hash
            if (currentVideoSize == null) currentVideoSize = hashed.fileSize
        }
    }

    val request = buildSubtitleFetchRequest()
    return SubtitleSearchQuery(
        kind = if (isEpisode) SubtitleMediaKind.EPISODE else SubtitleMediaKind.MOVIE,
        imdbId = imdbId,
        tmdbId = tmdbId,
        season = if (isEpisode) season else null,
        episode = if (isEpisode) episode else null,
        title = searchTitle?.trim()?.takeIf { it.isNotBlank() },
        year = searchYear,
        fileName = fileName,
        videoHash = currentVideoHash,
        videoSize = currentVideoSize,
        stremioType = request?.type,
        stremioId = request?.let { it.videoId?.takeIf { v -> v.isNotBlank() } ?: it.id },
        languages = subtitleSearchLanguages()
    )
}

private fun sourcesSignature(settings: SubtitleSourceSettings): Int = listOf(
    settings.openSubtitlesApiKey,
    settings.openSubtitlesUsername,
    settings.hasOpenSubtitlesPassword.toString(),
    settings.subdlApiKey,
    settings.disabledProviders.sorted().joinToString(",")
).joinToString("\u0001").hashCode()

private fun openSubtitlesConfigured(settings: SubtitleSourceSettings): Boolean =
    !settings.isProviderEnabled(SubtitleProviderIds.OPENSUBTITLES) || settings.openSubtitlesApiKey.isNotBlank()

/**
 * Opens the search panel: keeps the results of the same media (a running search keeps
 * running) unless [forceRefresh] or the online sources changed since the last search
 * (e.g. after the phone setup saved an OpenSubtitles key).
 */
internal fun PlayerRuntimeController.openSubtitleSearch(forceRefresh: Boolean) {
    val mediaKey = downloadedSubtitleMediaKey()
    scope.launch {
        val settings = try {
            subtitleSourceSettingsStore.current()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        val state = _uiState.value.subtitleSearch
        val sourcesChanged = settings != null && subtitleSearchSourcesSignature != null &&
            sourcesSignature(settings) != subtitleSearchSourcesSignature
        val sameMedia = state.mediaKey == mediaKey && (state.isSearching || state.hasSearched)
        if (sameMedia && !forceRefresh && !sourcesChanged) {
            if (settings != null) {
                _uiState.update {
                    it.copy(subtitleSearch = it.subtitleSearch.copy(openSubtitlesConfigured = openSubtitlesConfigured(settings)))
                }
            }
            return@launch
        }
        // A re-run of the same media keeps a user-edited query.
        val keepQuery = if (sameMedia) state.query else null
        startSubtitleSearch(mediaKey = mediaKey, query = keepQuery)
    }
}

internal fun PlayerRuntimeController.editSubtitleSearch(event: PlayerEvent.OnEditSubtitleSearch) {
    val mediaKey = downloadedSubtitleMediaKey()
    scope.launch {
        val state = _uiState.value.subtitleSearch
        val base = state.query?.takeIf { state.mediaKey == mediaKey } ?: buildSubtitleSearchQuery()
        val newTitle = event.title?.trim()?.takeIf { it.isNotBlank() }
        val titleChanged = newTitle != null && !newTitle.equals(base.title, ignoreCase = true)
        val season = event.season?.takeIf { it >= 0 }
        val episode = event.episode?.takeIf { it > 0 }
        val isEpisode = season != null && episode != null
        val identityChanged = titleChanged || isEpisode != (base.kind == SubtitleMediaKind.EPISODE)
        // Same show, another episode: the ids stay, but the stremio video id must point at
        // the edited episode and the playing file's hash/size/name no longer describe it.
        val episodeChanged = !identityChanged && isEpisode && (season != base.season || episode != base.episode)
        val fileChanged = identityChanged || episodeChanged
        val stremioId = when {
            identityChanged -> null
            episodeChanged -> base.stremioId?.let { id ->
                val parts = id.split(':')
                val looksEpisode = parts.size >= 3 &&
                    parts[parts.size - 1].toIntOrNull() != null && parts[parts.size - 2].toIntOrNull() != null
                // null lets the providers rebuild "<imdb>:S:E" from the ids.
                if (looksEpisode) (parts.dropLast(2) + listOf(season.toString(), episode.toString())).joinToString(":") else null
            }
            else -> base.stremioId
        }
        val edited = base.copy(
            kind = if (isEpisode) SubtitleMediaKind.EPISODE else SubtitleMediaKind.MOVIE,
            title = newTitle ?: base.title,
            year = event.year?.takeIf { it in 1900..2100 },
            season = if (isEpisode) season else null,
            episode = if (isEpisode) episode else null,
            // A typed title replaces the ids the player had: they described another media.
            imdbId = if (identityChanged) null else base.imdbId,
            tmdbId = if (identityChanged) null else base.tmdbId,
            stremioType = if (identityChanged) null else base.stremioType,
            stremioId = stremioId,
            videoHash = if (fileChanged) null else base.videoHash,
            videoSize = if (fileChanged) null else base.videoSize,
            fileName = if (fileChanged) null else base.fileName
        )
        startSubtitleSearch(mediaKey = mediaKey, query = edited)
    }
}

/** Starts a search; [query] null builds the default one from the player state. */
internal fun PlayerRuntimeController.startSubtitleSearch(mediaKey: String, query: SubtitleSearchQuery?) {
    subtitleSearchJob?.cancel()
    val generation = ++subtitleSearchGeneration
    _uiState.update {
        val previous = it.subtitleSearch
        it.copy(
            subtitleSearch = previous.copy(
                mediaKey = mediaKey,
                query = query ?: previous.query?.takeIf { previous.mediaKey == mediaKey },
                providers = emptyList(),
                results = emptyList(),
                isSearching = true,
                hasSearched = true,
                errorResultKey = null,
                errorMessage = null,
                downloadingResultKey = previous.downloadingResultKey?.takeIf { previous.mediaKey == mediaKey },
                appliedResultKeys = if (previous.mediaKey == mediaKey) previous.appliedResultKeys else emptySet()
            )
        )
    }
    subtitleSearchJob = scope.launch {
        try {
            val settings = try {
                subtitleSourceSettingsStore.current()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            subtitleSearchSourcesSignature = settings?.let(::sourcesSignature)
            val effectiveQuery = query ?: buildSubtitleSearchQuery()
            if (generation != subtitleSearchGeneration || downloadedSubtitleMediaKey() != mediaKey) return@launch
            _uiState.update {
                it.copy(
                    subtitleSearch = it.subtitleSearch.copy(
                        query = effectiveQuery,
                        openSubtitlesConfigured = settings?.let(::openSubtitlesConfigured) ?: true
                    )
                )
            }
            Log.d(SEARCH_TAG, "search kind=${effectiveQuery.kind} hasImdb=${effectiveQuery.imdbId != null} " +
                "hasTmdb=${effectiveQuery.tmdbId != null} hasHash=${effectiveQuery.videoHash != null} langs=${effectiveQuery.languages}")
            subtitleSearchService.search(effectiveQuery).collect { searchUpdate ->
                if (generation != subtitleSearchGeneration) return@collect
                _uiState.update { state ->
                    val search = state.subtitleSearch
                    val next = when (searchUpdate) {
                        is SubtitleSearchUpdate.ProviderStarted -> search.copy(
                            providers = search.providers.filterNot { it.providerId == searchUpdate.providerId } +
                                SubtitleSearchProviderStatus(searchUpdate.providerId, searchUpdate.providerName)
                        )
                        is SubtitleSearchUpdate.ProviderFinished -> {
                            val finished = SubtitleSearchProviderStatus(
                                providerId = searchUpdate.providerId,
                                providerName = searchUpdate.providerName,
                                finished = true,
                                count = searchUpdate.count,
                                error = searchUpdate.error
                            )
                            search.copy(
                                providers = if (search.providers.any { it.providerId == searchUpdate.providerId }) {
                                    search.providers.map { if (it.providerId == searchUpdate.providerId) finished else it }
                                } else {
                                    search.providers + finished
                                }
                            )
                        }
                        is SubtitleSearchUpdate.Results -> search.copy(results = searchUpdate.all)
                        SubtitleSearchUpdate.Done -> search.copy(isSearching = false)
                    }
                    state.copy(subtitleSearch = next)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(SEARCH_TAG, "search failed: ${e.javaClass.simpleName}")
        } finally {
            if (generation == subtitleSearchGeneration) {
                _uiState.update { state ->
                    state.copy(
                        subtitleSearch = state.subtitleSearch.copy(
                            isSearching = false,
                            providers = state.subtitleSearch.providers.map { it.copy(finished = true) }
                        )
                    )
                }
            }
        }
    }
}

/**
 * Downloads [result] in the controller scope, stores it persistently for this media,
 * adds it to the subtitle list and selects it (both engines take the same path as a
 * local import: ExoPlayer sidecar/reload with the file:// URL, MPV sub-add of the path).
 * Errors stay in the search panel next to the row.
 */
internal fun PlayerRuntimeController.downloadSubtitleSearchResult(result: SubtitleSearchResult) {
    val key = result.searchResultKey()
    val search = _uiState.value.subtitleSearch
    if (search.downloadingResultKey == key) return
    val query = search.query ?: return
    val mediaKey = downloadedSubtitleMediaKey()
    val streamAtStart = currentStreamUrl
    val videoAtStart = currentVideoId
    subtitleDownloadJob?.cancel()
    _uiState.update {
        it.copy(subtitleSearch = it.subtitleSearch.copy(downloadingResultKey = key, errorResultKey = null, errorMessage = null))
    }
    subtitleDownloadJob = scope.launch {
        try {
            // Already downloaded for this media (this session or an earlier one): reuse the
            // stored file, no provider call, so OpenSubtitles/SubDL daily quotas are not spent.
            val stored = withContext(Dispatchers.IO) {
                try {
                    downloadedSubtitleStore.load(mediaKey)?.entries
                        ?.firstOrNull { it.resultKey == key }
                        ?.let { entry ->
                            val file = downloadedSubtitleStore.fileOf(mediaKey, entry)
                            if (file.isFile) entry.toSubtitle(file) else null
                        }
                } catch (_: Exception) {
                    null
                }
            }
            val subtitle = stored ?: run {
                val downloaded = subtitleSearchService.download(result, query)
                withContext(Dispatchers.IO) {
                    val extension = downloaded.extension.lowercase(Locale.ROOT)
                        .takeIf { it in setOf("srt", "vtt", "ass", "ssa") }
                        ?: LocalSubtitleFiles.extension(downloaded.fileName)
                        ?: "srt"
                    val text = try {
                        LocalSubtitleFiles.decodeAndValidate(downloaded.bytes, extension)
                    } catch (_: IllegalArgumentException) {
                        throw SubtitleDownloadException(context.getString(R.string.subtitle_search_error_invalid_file))
                    }
                    val language = SubtitleLanguageCodes.normalize(
                        downloaded.language.takeIf { SubtitleLanguageCodes.normalize(it) != SubtitleLanguageCodes.UNDETERMINED }
                            ?: result.language
                    )
                    val label = (result.release ?: result.fileName ?: downloaded.fileName).trim()
                    val entry = downloadedSubtitleStore.save(
                        mediaKey = mediaKey,
                        resultKey = key,
                        extension = extension,
                        text = text,
                        language = language,
                        providerName = result.providerName,
                        label = label
                    )
                    entry.toSubtitle(downloadedSubtitleStore.fileOf(mediaKey, entry))
                }
            }
            if (currentStreamUrl != streamAtStart || currentVideoId != videoAtStart) return@launch
            addLocalSubtitleEntries(listOf(subtitle))
            _uiState.update {
                it.copy(
                    subtitleSearch = it.subtitleSearch.copy(
                        downloadingResultKey = null,
                        appliedResultKeys = it.subtitleSearch.appliedResultKeys + key
                    )
                )
            }
            subtitleDownloadJob = null
            onEvent(PlayerEvent.OnSelectAddonSubtitle(subtitle))
        } catch (e: CancellationException) {
            throw e
        } catch (e: SubtitleDownloadException) {
            showSubtitleSearchError(key, e.message?.takeIf { it.isNotBlank() }
                ?: context.getString(R.string.subtitle_panel_search_download_error))
        } catch (e: Exception) {
            Log.w(SEARCH_TAG, "apply failed: ${e.javaClass.simpleName}")
            showSubtitleSearchError(key, context.getString(R.string.subtitle_panel_search_download_error))
        } finally {
            if (_uiState.value.subtitleSearch.downloadingResultKey == key) {
                _uiState.update { it.copy(subtitleSearch = it.subtitleSearch.copy(downloadingResultKey = null)) }
            }
        }
    }
}

private fun PlayerRuntimeController.showSubtitleSearchError(key: String, message: String) {
    _uiState.update {
        it.copy(
            subtitleSearch = it.subtitleSearch.copy(
                downloadingResultKey = null,
                errorResultKey = key,
                errorMessage = message
            )
        )
    }
}

private fun DownloadedSubtitleStore.Entry.toSubtitle(file: java.io.File): Subtitle = Subtitle(
    id = id,
    url = Uri.fromFile(file).toString(),
    lang = language,
    addonName = listOf(providerName, label).filter { it.isNotBlank() }.joinToString(": ").take(160),
    addonLogo = null,
    isLocal = true
)

/**
 * Adds imported/downloaded subtitles to this media's local list: an entry with the same
 * id is replaced, at most [MAX_LOCAL_SUBTITLE_IMPORTS] imported files and
 * [DownloadedSubtitleStore.MAX_ENTRIES_PER_MEDIA] downloads are kept (oldest dropped).
 */
internal fun PlayerRuntimeController.addLocalSubtitleEntries(added: List<Subtitle>) {
    if (added.isEmpty()) return
    val mediaKey = "$currentStreamUrl|$currentVideoId"
    val base = if (localSubtitleMediaKey == mediaKey) localSubtitles else emptyList()
    val addedIds = added.map { it.id }.toSet()
    val merged = base.filterNot { it.id in addedIds } + added.distinctBy { it.id }
    val keptDownloads = merged.filter { it.isDownloadedSubtitle() }
        .takeLast(DownloadedSubtitleStore.MAX_ENTRIES_PER_MEDIA).map { it.id }.toSet()
    val keptImports = merged.filterNot { it.isDownloadedSubtitle() }
        .takeLast(MAX_LOCAL_SUBTITLE_IMPORTS).map { it.id }.toSet()
    val selectedId = _uiState.value.selectedAddonSubtitle?.id
    localSubtitles = merged.filter { it.id in keptDownloads || it.id in keptImports || it.id == selectedId }
    localSubtitleMediaKey = mediaKey
    _uiState.update { state ->
        state.copy(addonSubtitles = state.addonSubtitles.filterNot { it.isLocal } + localSubtitles)
    }
}

/**
 * Re-adds the subtitles downloaded earlier for this title/episode and, once per stream,
 * schedules the one chosen last time; it is applied when the player is ready
 * ([maybeApplyPendingDownloadedSubtitleRestore], called from the auto-select pass).
 */
internal fun PlayerRuntimeController.restoreDownloadedSubtitlesForCurrentMedia() {
    val mediaKey = downloadedSubtitleMediaKey()
    val streamAtStart = currentStreamUrl
    val videoAtStart = currentVideoId
    scope.launch {
        val record = withContext(Dispatchers.IO) {
            try {
                downloadedSubtitleStore.load(mediaKey)
            } catch (_: Exception) {
                null
            }
        } ?: return@launch
        if (currentStreamUrl != streamAtStart || currentVideoId != videoAtStart) return@launch
        val subtitles = record.entries.map { it.toSubtitle(downloadedSubtitleStore.fileOf(mediaKey, it)) }
        addLocalSubtitleEntries(subtitles)
        val sessionKey = "$mediaKey|$streamAtStart"
        if (downloadedSubtitleRestoreSessionKey == sessionKey) return@launch
        downloadedSubtitleRestoreSessionKey = sessionKey
        val selected = subtitles.firstOrNull { it.id == record.selectedId } ?: return@launch
        if (isUserExplicitSubtitleSelection) return@launch
        if (_uiState.value.selectedAddonSubtitle?.id == selected.id) return@launch
        Log.d(SEARCH_TAG, "restoring downloaded subtitle lang=${selected.lang}")
        pendingDownloadedSubtitleRestore = selected
        maybeApplyPendingDownloadedSubtitleRestore()
    }
}

/**
 * Applies the pending restored download once the engine can take an external subtitle
 * (ExoPlayer READY, MPV file loaded and tracks scanned). Returns true when it selected
 * it, so the regular auto-select pass does not pick something else in the same call.
 */
internal fun PlayerRuntimeController.maybeApplyPendingDownloadedSubtitleRestore(): Boolean {
    val pending = pendingDownloadedSubtitleRestore ?: return false
    if (isUserExplicitSubtitleSelection || localSubtitles.none { it.id == pending.id }) {
        pendingDownloadedSubtitleRestore = null
        return false
    }
    val ready = if (isUsingMpvEngine()) {
        mpvView != null && hasScannedTextTracksOnce
    } else {
        _exoPlayer?.playbackState == Player.STATE_READY
    }
    if (!ready) return false
    pendingDownloadedSubtitleRestore = null
    // The per-episode download choice wins over the per-title persisted preference for
    // this stream only: the persisted preference itself is left intact (it is what
    // persistTrackPreference writes back), applyPersistedTrackPreference skips its
    // subtitle part and auto-select stops while this flag is set.
    downloadedSubtitleRestoredForStream = true
    subtitleDisabledByPersistedPreference = false
    pendingRestoredAddonSubtitle = null
    deferredAutoAddonSubtitle = null
    autoSubtitleSelected = true
    // nt6: an automatic restore must not reload the media mid-playback (ASS/SSA on
    // ExoPlayer+libass); reload cases are parked until the next pause.
    autoSelectAddonSubtitleDeferringReload(pending)
    return true
}

/** User picked [selected] (null = an embedded track or Off): remember it for this media. */
internal fun PlayerRuntimeController.rememberDownloadedSubtitleChoice(selected: Subtitle?) {
    pendingDownloadedSubtitleRestore = null
    downloadedSubtitleRestoredForStream = false
    // A real user choice supersedes a restore parked until the next pause (nt6).
    deferredAutoAddonSubtitle = null
    val mediaKey = downloadedSubtitleMediaKey()
    val entryId = selected?.id?.takeIf { it.startsWith(DOWNLOADED_SUBTITLE_ID_PREFIX) }
    scope.launch(Dispatchers.IO) {
        try {
            downloadedSubtitleStore.setSelected(mediaKey, entryId)
        } catch (_: Exception) {
        }
    }
}

/** "movie.pt-BR.srt" / "movie.por.srt" -> "pt-br" / "pt"; "und" when the name has no language tag. */
internal fun guessSubtitleLanguageFromFileName(name: String?): String {
    val base = name?.substringAfterLast('/')?.substringBeforeLast('.', "") ?: return SubtitleLanguageCodes.UNDETERMINED
    val token = base.substringAfterLast('.', "").trim()
    if (token.length !in 2..6 || token.any { it.isDigit() }) return SubtitleLanguageCodes.UNDETERMINED
    val normalized = SubtitleLanguageCodes.normalize(token)
    return if (token.length in 2..3 || token.contains('-') || token.contains('_')) normalized
    else SubtitleLanguageCodes.UNDETERMINED
}
