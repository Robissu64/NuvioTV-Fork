package com.nuvio.tv.core.subtitles.search

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReleaseNameParserTest {

    @Test fun sceneMovieName() {
        val p = ReleaseNameParser.parse("Movie.Name.2019.1080p.WEB-DL.x264-GRP.mkv")
        assertEquals("Movie Name", p.title)
        assertEquals(2019, p.year)
        assertNull(p.season)
        assertNull(p.episode)
    }

    @Test fun sceneEpisodeName() {
        val p = ReleaseNameParser.parse("Show.Name.S01E02.720p.HDTV.x264-LOL.mkv")
        assertEquals("Show Name", p.title)
        assertEquals(1, p.season)
        assertEquals(2, p.episode)
        assertNull(p.year)
    }

    @Test fun dashedXNotation() {
        val p = ReleaseNameParser.parse("Show Name - 1x02 - The Title.srt")
        assertEquals("Show Name", p.title)
        assertEquals(1, p.season)
        assertEquals(2, p.episode)
    }

    @Test fun showWithYearBeforeEpisode() {
        val p = ReleaseNameParser.parse("Show.Name.2005.S03E10.1080p.BluRay.mkv")
        assertEquals("Show Name", p.title)
        assertEquals(2005, p.year)
        assertEquals(3, p.season)
        assertEquals(10, p.episode)
    }

    @Test fun bracketsUnderscoresAndParenthesizedYear() {
        val p = ReleaseNameParser.parse("[Group] Some_Movie_(1999)_[1080p].mp4")
        assertEquals("Some Movie", p.title)
        assertEquals(1999, p.year)
    }

    @Test fun yearAsTitleIsKept() {
        val p = ReleaseNameParser.parse("2012.2009.1080p.BluRay.x264.mkv")
        assertEquals("2012", p.title)
        assertEquals(2009, p.year)
    }

    @Test fun yearAfterEpisodeIsNotTheShowYear() {
        val p = ReleaseNameParser.parse("Show.Name.S02E05.Episode.Title.2019.720p.mkv")
        assertEquals("Show Name", p.title)
        assertNull(p.year)
        assertEquals(2, p.season)
        assertEquals(5, p.episode)
    }

    @Test fun titleWordsThatLookLikeTagsSurvive() {
        assertEquals("Mad Max Fury Road", ReleaseNameParser.parse("Mad.Max.Fury.Road.2015.2160p.mkv").title)
        assertEquals("Charlotte's Web", ReleaseNameParser.parse("Charlotte's Web (2006).avi").title)
    }

    @Test fun pathAndPlainName() {
        val p = ReleaseNameParser.parse("/storage/usb/Filmes/The Matrix 1080p.mkv")
        assertEquals("The Matrix", p.title)
        assertNull(p.year)
    }
}
