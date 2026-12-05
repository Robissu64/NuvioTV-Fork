package com.nuvio.tv.core.subtitles.search

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SubtitleQueryIdsTest {

    @Test fun enrichFillsIdsAndEpisodeFromStremioId() {
        val q = SubtitleQueryIds.enrich(
            SubtitleSearchQuery(
                kind = SubtitleMediaKind.EPISODE,
                stremioId = "tt0903747:2:5",
                videoHash = "ABCDEF0123456789",
                languages = listOf("pob", "eng", "pt-BR", "xx-nothing")
            )
        )
        assertEquals("tt0903747", q.imdbId)
        assertEquals(2, q.season)
        assertEquals(5, q.episode)
        assertEquals("abcdef0123456789", q.videoHash)
        assertEquals(listOf("pt-br", "en"), q.languages)
        assertEquals("903747", SubtitleQueryIds.numericImdb(q.imdbId!!))
    }

    @Test fun tmdbFallbackIdAndInvalidHash() {
        val q = SubtitleQueryIds.enrich(
            SubtitleSearchQuery(kind = SubtitleMediaKind.MOVIE, stremioId = "tmdb:603", videoHash = "nothex")
        )
        assertNull(q.imdbId)
        assertEquals(603, q.tmdbId)
        assertNull(q.videoHash)
    }

    @Test fun externalFileOnlyUsesParsedNameForEpisodeAndTitle() {
        val q = SubtitleQueryIds.enrich(
            SubtitleSearchQuery(kind = SubtitleMediaKind.EPISODE, fileName = "Show.Name.S03E07.1080p.WEB-DL.mkv")
        )
        assertEquals(3, q.season)
        assertEquals(7, q.episode)
        assertEquals("Show Name" to null, SubtitleQueryIds.titleAndYear(q))
    }
}
