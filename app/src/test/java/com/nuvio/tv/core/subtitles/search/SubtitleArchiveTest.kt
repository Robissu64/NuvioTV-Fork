package com.nuvio.tv.core.subtitles.search

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class SubtitleArchiveTest {

    private val srt = "1\n00:00:01,000 --> 00:00:02,000\nAção, coração e você.\n"
    private val vtt = "WEBVTT\n\n00:01.000 --> 00:02.000\nOlá!\n"

    /** Simple decoder so this test does not depend on charset heuristics. */
    private val simpleDecoder: (ByteArray, String) -> String = { bytes, ext ->
        val text = String(bytes, Charsets.UTF_8)
        require(if (ext == "vtt") text.startsWith("WEBVTT") else text.contains("-->")) { "invalid" }
        text
    }

    private fun zip(vararg entries: Pair<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            for ((name, data) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(data)
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private fun gzip(data: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { it.write(data) }
        return out.toByteArray()
    }

    private fun expectFailure(block: () -> Unit): SubtitleDownloadException {
        try {
            block()
        } catch (e: SubtitleDownloadException) {
            return e
        }
        fail("expected SubtitleDownloadException")
        throw IllegalStateException()
    }

    @Test fun plainSrtIsReturnedAsUtf8WithNormalizedLanguage() {
        val out = SubtitleArchive.extract(srt.toByteArray(), "Movie.srt", null, null, null, "pob", decode = simpleDecoder)
        assertEquals("srt", out.extension)
        assertEquals("Movie.srt", out.fileName)
        assertEquals("pt-br", out.language)
        assertArrayEquals(srt.toByteArray(Charsets.UTF_8), out.bytes)
    }

    @Test fun defaultDecoderConvertsWindows1252ToUtf8() {
        val out = SubtitleArchive.extract(srt.toByteArray(charset("windows-1252")), "x.srt", null, null, null, "pt")
        assertEquals(srt, String(out.bytes, Charsets.UTF_8))
    }

    @Test fun mislabeledExtensionFallsBackToSniffing() {
        val out = SubtitleArchive.extract(vtt.toByteArray(), "Movie.srt", null, null, null, "en", decode = simpleDecoder)
        assertEquals("vtt", out.extension)
    }

    @Test fun gzipIsUnpacked() {
        val out = SubtitleArchive.extract(gzip(srt.toByteArray()), "Movie.srt.gz", null, null, null, "en", decode = simpleDecoder)
        assertEquals("Movie.srt", out.fileName)
        assertEquals(srt, String(out.bytes, Charsets.UTF_8))
    }

    @Test fun seasonPackPicksTheRightEpisodeAndIgnoresPaths() {
        val pack = zip(
            "../../evil/Show.S01E01.720p.srt" to srt.replace("Ação", "E01").toByteArray(),
            "Show.S01E02.720p.srt" to srt.replace("Ação", "E02").toByteArray(),
            "sub/Show.S01E03.720p.srt" to srt.replace("Ação", "E03").toByteArray(),
            "readme.txt" to "hello".toByteArray()
        )
        val out = SubtitleArchive.extract(pack, "pack.zip", 1, 3, "Show.S01E03.720p.WEB.mkv", "en", decode = simpleDecoder)
        assertEquals("Show.S01E03.720p.srt", out.fileName)
        assertTrue(String(out.bytes, Charsets.UTF_8).contains("E03"))
        val first = SubtitleArchive.extract(pack, "pack.zip", 1, 1, null, "en", decode = simpleDecoder)
        assertFalse(first.fileName.contains("/"))
        assertTrue(String(first.bytes, Charsets.UTF_8).contains("E01"))
    }

    @Test fun packWithoutTheEpisodeFails() {
        val pack = zip("Show.S01E01.srt" to srt.toByteArray(), "Show.S01E02.srt" to srt.toByteArray())
        expectFailure { SubtitleArchive.extract(pack, "pack.zip", 1, 9, null, "en", decode = simpleDecoder) }
    }

    @Test fun movieZipPrefersSrtAndBestNameMatch() {
        val pack = zip(
            "Movie.2019.720p.WEB-OTHER.ass" to "[Script Info]\n[Events]\nDialogue: x".toByteArray(),
            "Movie.2019.1080p.BluRay-GRP.srt" to srt.toByteArray(),
            "Movie.2019.720p.WEB-OTHER.srt" to srt.toByteArray()
        )
        val names = SubtitleArchive.orderCandidates(
            listOf("Movie.2019.720p.WEB-OTHER.ass", "Movie.2019.1080p.BluRay-GRP.srt", "Movie.2019.720p.WEB-OTHER.srt"),
            null, null, "Movie.2019.1080p.BluRay.x264-GRP.mkv"
        )
        assertEquals("Movie.2019.1080p.BluRay-GRP.srt", names.first())
        val out = SubtitleArchive.extract(pack, null, null, null, "Movie.2019.1080p.BluRay.x264-GRP.mkv", "en", decode = simpleDecoder)
        assertEquals("Movie.2019.1080p.BluRay-GRP.srt", out.fileName)
    }

    @Test fun invalidEntryIsSkippedForNextCandidate() {
        val pack = zip("a.srt" to "garbage".toByteArray(), "b.srt" to srt.toByteArray())
        val out = SubtitleArchive.extract(pack, null, null, null, null, "en", decode = simpleDecoder)
        assertEquals("b.srt", out.fileName)
    }

    @Test fun zipWithoutSubtitlesAndGarbageFail() {
        expectFailure { SubtitleArchive.extract(zip("x.nfo" to "x".toByteArray()), null, null, null, null, "en", decode = simpleDecoder) }
        expectFailure { SubtitleArchive.extract("not a subtitle".toByteArray(), "a.srt", null, null, null, "en", decode = simpleDecoder) }
        expectFailure { SubtitleArchive.extract(ByteArray(0), "a.srt", null, null, null, "en", decode = simpleDecoder) }
    }

    @Test fun sizeAndEntryCapsAreEnforced() {
        expectFailure {
            SubtitleArchive.extract(ByteArray(SubtitleArchive.MAX_COMPRESSED_BYTES + 1), "a.srt", null, null, null, "en", decode = simpleDecoder)
        }
        val many = zip(*Array(SubtitleArchive.MAX_ENTRIES + 1) { "e$it.srt" to srt.toByteArray() })
        expectFailure { SubtitleArchive.extract(many, null, null, null, null, "en", decode = simpleDecoder) }
        // Highly compressible oversized entry (zip-bomb shape) is skipped, the small one is used.
        val big = ByteArray(SubtitleArchive.MAX_ENTRY_BYTES + 1024) { 'a'.code.toByte() }
        val bomb = zip("huge.srt" to big, "ok.srt" to srt.toByteArray())
        assertTrue(bomb.size < 1024 * 1024)
        assertEquals("ok.srt", SubtitleArchive.extract(bomb, null, null, null, null, "en", decode = simpleDecoder).fileName)
        expectFailure { SubtitleArchive.extract(gzip(big), "big.srt.gz", null, null, null, "en", decode = simpleDecoder) }
    }

    @Test fun episodeMarkers() {
        assertEquals(1 to 2, SubtitleArchive.episodeOf("Show.S01E02.srt"))
        assertEquals(3 to 10, SubtitleArchive.episodeOf("Show 3x10.srt"))
        assertEquals(null, SubtitleArchive.episodeOf("Movie.2019.1080p.srt"))
    }
}
