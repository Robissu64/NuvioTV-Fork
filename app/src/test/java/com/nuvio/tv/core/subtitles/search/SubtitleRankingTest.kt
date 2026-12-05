package com.nuvio.tv.core.subtitles.search

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SubtitleRankingTest {

    private fun result(
        id: String,
        language: String,
        release: String? = null,
        provider: String = SubtitleProviderIds.OPENSUBTITLES,
        hash: Boolean = false,
        downloads: Int? = null,
        ai: Boolean = false
    ) = SubtitleSearchResult(
        providerId = provider,
        providerName = provider,
        resultId = id,
        language = language,
        release = release,
        fileName = null,
        hearingImpaired = null,
        downloadCount = downloads,
        hashMatch = hash,
        fps = null,
        format = "srt",
        aiTranslated = ai,
        payload = id
    )

    private val query = SubtitleSearchQuery(
        kind = SubtitleMediaKind.MOVIE,
        imdbId = "tt0133093",
        fileName = "The.Matrix.1999.1080p.BluRay.x264-SPARKS.mkv",
        languages = listOf("pt-br", "en")
    )

    @Test fun preferredLanguageOrderWithExactBeatingLoose() {
        val ranked = SubtitleRanking.rank(
            listOf(
                result("es", "es", downloads = 99999),
                result("en", "en", downloads = 5000),
                result("pt", "pt", downloads = 9000),
                result("ptbr", "pt-br", downloads = 1)
            ),
            query
        )
        assertEquals(listOf("ptbr", "pt", "en", "es"), ranked.map { it.resultId })
    }

    @Test fun hashMatchBeatsNameAndDownloadsWithinLanguage() {
        val ranked = SubtitleRanking.rank(
            listOf(
                result("popular", "pt-br", release = "The.Matrix.1999.1080p.BluRay.x264-SPARKS", downloads = 100000),
                result("hash", "pt-br", release = "Matrix", hash = true, downloads = 3)
            ),
            query
        )
        assertEquals("hash", ranked.first().resultId)
    }

    @Test fun releaseSimilarityThenHumanThenDownloads() {
        val ranked = SubtitleRanking.rank(
            listOf(
                result("other", "pt-br", release = "The.Matrix.1999.720p.WEBRip.x264-YTS", downloads = 50000),
                result("same", "pt-br", release = "The.Matrix.1999.1080p.BluRay.x264-SPARKS", downloads = 10),
                result("same-ai", "pt-br", release = "The Matrix 1999 1080p BluRay x264 SPARKS ai", downloads = 9999, ai = true)
            ),
            query
        )
        assertEquals("same", ranked.first().resultId)
        assertEquals("other", ranked.last().resultId)
    }

    @Test fun downloadsBreakTiesWhenNothingElseDiffers() {
        val ranked = SubtitleRanking.rank(
            listOf(result("a", "en", downloads = 10), result("b", "en", downloads = 500), result("c", "en")),
            query.copy(fileName = null)
        )
        assertEquals(listOf("b", "a", "c"), ranked.map { it.resultId })
    }

    @Test fun dedupesSameReleaseAndLanguageAcrossProvidersKeepingBest() {
        val ranked = SubtitleRanking.rank(
            listOf(
                result("os", "pob", release = "The.Matrix.1999.1080p.BluRay.x264-SPARKS", provider = SubtitleProviderIds.OPENSUBTITLES_V3),
                result("osc", "pt-BR", release = "The Matrix 1999 1080p BluRay x264-SPARKS", hash = true),
                result("en", "en", release = "The.Matrix.1999.1080p.BluRay.x264-SPARKS")
            ),
            query
        )
        assertEquals(listOf("osc", "en"), ranked.map { it.resultId })
    }

    @Test fun noPreferredLanguagesKeepsEverything() {
        val ranked = SubtitleRanking.rank(
            listOf(result("x", "und"), result("y", "fr", downloads = 3)),
            query.copy(languages = emptyList(), fileName = null)
        )
        assertEquals(listOf("y", "x"), ranked.map { it.resultId })
        assertTrue(ranked.all { it.score > 0.0 })
    }

    @Test fun similarityIsBoundedAndGroupAware() {
        val same = SubtitleRanking.nameSimilarity("The.Matrix.1999.1080p.BluRay.x264-SPARKS", query.fileName)
        val other = SubtitleRanking.nameSimilarity("Matrix.Reloaded.2003.720p.WEB-DL-GRP", query.fileName)
        assertTrue(same in 0.0..1.0)
        assertTrue(same > other)
        assertEquals(0.0, SubtitleRanking.nameSimilarity(null, query.fileName), 0.0)
    }
}
