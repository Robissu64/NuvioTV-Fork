package com.nuvio.tv.core.subtitles.storage

import java.text.Normalizer
import java.util.Locale

/** Cheap similarity between a media name (title or file name) and a subtitle file name. */
object SubtitleNameMatcher {

    private val knownExtensions = setOf(
        "srt", "vtt", "ass", "ssa", "sub", "mkv", "mp4", "avi", "m4v", "mov", "ts", "webm", "wmv"
    )

    private val noiseTokens = setOf(
        "480p", "576p", "720p", "1080p", "1080i", "2160p", "4k", "uhd", "hd", "fhd", "sd",
        "x264", "x265", "h264", "h265", "hevc", "avc", "av1", "10bit", "8bit", "hdr", "hdr10", "dv",
        "web", "webrip", "webdl", "dl", "bluray", "bdrip", "brrip", "remux", "hdrip", "dvdrip", "hdtv",
        "aac", "ac3", "eac3", "ddp", "dd", "dts", "atmos", "truehd",
        "the", "a", "an", "of", "and", "o", "os", "as", "e", "de", "da", "do", "das", "dos",
        "legenda", "legendas", "subtitle", "subtitles", "subs", "sub"
    )

    private val episodeRegex = Regex("(?i)\\bs(\\d{1,2})[ ._-]?e(\\d{1,3})\\b")
    private val altEpisodeRegex = Regex("(?i)\\b(\\d{1,2})x(\\d{2,3})\\b")
    private val splitRegex = Regex("[^\\p{L}\\p{N}]+")
    private val diacriticsRegex = Regex("\\p{Mn}+")

    fun score(hint: String?, candidate: String): Double {
        if (hint.isNullOrBlank()) return 0.0
        val hintTokens = tokens(hint)
        val candidateTokens = tokens(candidate)
        var score = 0.0
        if (hintTokens.isNotEmpty() && candidateTokens.isNotEmpty()) {
            val common = hintTokens.intersect(candidateTokens).size.toDouble()
            val coverage = common / hintTokens.size
            val jaccard = common / hintTokens.union(candidateTokens).size
            score = coverage * 0.7 + jaccard * 0.3
        }
        val hintEpisode = episodeOf(hint)
        val candidateEpisode = episodeOf(candidate)
        if (hintEpisode != null && candidateEpisode != null) {
            score += if (hintEpisode == candidateEpisode) 0.5 else -0.5
        }
        return score
    }

    internal fun tokens(value: String): Set<String> {
        val base = stripExtension(value)
        val normalized = Normalizer.normalize(base, Normalizer.Form.NFD)
            .replace(diacriticsRegex, "")
            .lowercase(Locale.ROOT)
        return normalized.split(splitRegex)
            .asSequence()
            .filter { it.isNotBlank() }
            .filter { it !in noiseTokens }
            .filter { it.length >= 2 || it.all(Char::isDigit) }
            .filterNot { episodeRegex.matches(it) }
            .toSet()
    }

    private fun episodeOf(value: String): Pair<Int, Int>? {
        val match = episodeRegex.find(value) ?: altEpisodeRegex.find(value) ?: return null
        val season = match.groupValues[1].toIntOrNull() ?: return null
        val episode = match.groupValues[2].toIntOrNull() ?: return null
        return season to episode
    }

    private fun stripExtension(value: String): String {
        var current = value.trim()
        repeat(2) {
            val extension = current.substringAfterLast('.', "").lowercase(Locale.ROOT)
            if (extension in knownExtensions) current = current.substringBeforeLast('.')
        }
        return current
    }
}
