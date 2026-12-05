package com.nuvio.tv.core.perf

import android.content.ComponentCallbacks2
import com.nuvio.tv.core.tmdb.TmdbMetadataService
import com.nuvio.tv.data.repository.StreamSearchSessionCache
import com.nuvio.tv.ui.screens.player.PrefetchWindowStore
import javax.inject.Inject
import javax.inject.Singleton

/**
 * V2.0: releases memory the app can rebuild on demand (warmed video windows,
 * completed scrape sessions, TMDB value caches) when the system asks the
 * process to trim. Called from NuvioApplication.onTrimMemory via
 * [MemoryTrimEntryPoint]. Safe to call from the main thread: each step is a
 * short in-memory clear or is posted to its owner's background scope.
 */
@Singleton
class MemoryTrimmer @Inject constructor(
    private val tmdbMetadataService: TmdbMetadataService
) {
    fun trim(level: Int) {
        val critical = level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL
        // UI_HIDDEN also fires for a short trip out of the app (external player, picker, Home):
        // only the large warmed video windows go then, they are cheap to rebuild.
        if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN || critical) {
            PrefetchWindowStore.clear()
        }
        // Real pressure only: keep finished scrapes and TMDB data across a quick trip out.
        if (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND || critical) {
            // Only completed sessions; searches still running are left alone.
            StreamSearchSessionCache.trimAllCompleted()
            tmdbMetadataService.trim()
        }
    }
}
