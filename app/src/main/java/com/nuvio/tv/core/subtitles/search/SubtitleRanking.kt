package com.nuvio.tv.core.subtitles.search

import java.util.Locale

/**
 * Orders search results: preferred language (by index; exact "pt-br" beats
 * loose "pt"), then hash match, then release-name similarity to the playing
 * file, then human over AI/machine translations, then download count.
 * Identical release+language pairs from different providers collapse to the
 * best one. Pure Kotlin.
 */
object SubtitleRanking {

    private const val NO_LANGUAGE_MATCH = 10_000

    private val resolutionTokens = setOf("2160p", "4k", "uhd", "1440p", "1080p", "1080i", "720p", "576p", "540p", "480p", "360p")

    private val sourceAliases = mapOf(
        "bluray" to "bluray", "blu" to "bluray", "bdrip" to "bluray", "brrip" to "bluray", "bdremux" to "bluray",
        "bd" to "bluray", "remux" to "bluray",
        "webdl" to "web", "webrip" to "web", "web" to "web", "dl" to "web", "amzn" to "web", "nf" to "web",
        "dsnp" to "web", "hmax" to "web", "atvp" to "web", "pcok" to "web", "hulu" to "web",
        "hdtv" to "hdtv", "dvdrip" to "dvd", "dvd" to "dvd", "hdrip" to "hdrip", "cam" to "cam", "hdcam" to "cam"
    )

    private val noiseTokens = setOf(
        "mkv", "mp4", "avi", "srt", "ass", "ssa", "vtt", "sub", "zip", "x264", "x265", "h264", "h265",
        "hevc", "avc", "aac", "ac3", "eac3", "ddp", "dd", "5", "1", "7", "2", "0", "the", "a", "and"
    )

    /** Lower is better. Exact match at index i -> 2i, same base language -> 2i+1. */
    fun languageTier(language: String, preferred: List<String>): Int {
        if (preferred.isEmpty()) return 0
        val normalized = SubtitleLanguageCodes.normalize(language)
        var best = NO_LANGUAGE_MATCH
        preferred.forEachIndexed { index, wanted ->
            val tier = when {
                SubtitleLanguageCodes.matchesExactly(normalized, wanted) -> index * 2
                SubtitleLanguageCodes.matches(normalized, wanted) -> index * 2 + 1
                else -> NO_LANGUAGE_MATCH
            }
            if (tier < best) best = tier
        }
        return best
    }

    fun tokens(name: String?): List<String> {
        if (name.isNullOrBlank()) return emptyList()
        return name.lowercase(Locale.ROOT)
            .split(Regex("[^\\p{L}\\p{N}]+"))
            .filter { it.isNotEmpty() }
    }

    private fun releaseGroup(name: String?): String? {
        if (name.isNullOrBlank()) return null
        val base = name.substringAfterLast('/').substringAfterLast('\\')
            .replace(Regex("(?i)\\.(mkv|mp4|avi|m4v|srt|ass|ssa|vtt|sub|zip)$"), "")
        val idx = base.lastIndexOf('-')
        if (idx <= 0 || idx == base.lastIndex) return null
        val group = base.substring(idx + 1).trim().lowercase(Locale.ROOT)
        return group.takeIf { it.length in 2..20 && it.all { c -> c.isLetterOrDigit() } }
    }

    /** 0.0..1.0 similarity between a subtitle release name and the playing file name. */
    fun nameSimilarity(candidate: String?, videoFileName: String?): Double {
        val videoTokens = tokens(videoFileName)
        val candTokens = tokens(candidate)
        if (videoTokens.isEmpty() || candTokens.isEmpty()) return 0.0
        val videoSet = videoTokens.filter { it !in noiseTokens }.toSet()
        val candSet = candTokens.filter { it !in noiseTokens }.toSet()
        if (videoSet.isEmpty() || candSet.isEmpty()) return 0.0
        val overlap = videoSet.intersect(candSet).size.toDouble()
        val union = videoSet.union(candSet).size.toDouble()
        var score = overlap / union

        val videoRes = videoTokens.firstOrNull { it in resolutionTokens }
        val candRes = candTokens.firstOrNull { it in resolutionTokens }
        if (videoRes != null && videoRes == candRes) score += 0.1

        val videoSource = videoTokens.firstNotNullOfOrNull { sourceAliases[it] }
        val candSource = candTokens.firstNotNullOfOrNull { sourceAliases[it] }
        if (videoSource != null && candSource != null) {
            score += if (videoSource == candSource) 0.15 else -0.05
        }

        val videoGroup = releaseGroup(videoFileName)
        val candGroup = releaseGroup(candidate)
        if (videoGroup != null && videoGroup == candGroup) score += 0.25

        return score.coerceIn(0.0, 1.0)
    }

    private class Scored(
        val result: SubtitleSearchResult,
        val tier: Int,
        val similarity: Double,
        val similarityBucket: Int
    )

    fun rank(results: List<SubtitleSearchResult>, query: SubtitleSearchQuery): List<SubtitleSearchResult> {
        if (results.isEmpty()) return emptyList()
        val scored = results.map { result ->
            val similarity = maxOf(
                nameSimilarity(result.release, query.fileName),
                nameSimilarity(result.fileName, query.fileName)
            )
            Scored(
                result = result,
                tier = languageTier(result.language, query.languages),
                similarity = similarity,
                similarityBucket = (similarity * 10).toInt()
            )
        }
        val comparator = compareBy<Scored> { it.tier }
            .thenByDescending { it.result.hashMatch }
            .thenByDescending { it.similarityBucket }
            .thenBy { it.result.aiTranslated }
            .thenByDescending { it.result.downloadCount ?: -1 }
            .thenByDescending { it.similarity }
        val sorted = scored.sortedWith(comparator)

        val seen = HashSet<String>()
        val output = ArrayList<SubtitleSearchResult>(sorted.size)
        for (item in sorted) {
            val key = dedupeKey(item.result)
            if (key != null && !seen.add(key)) continue
            output += item.result.copy(score = compositeScore(item))
        }
        return output
    }

    private fun compositeScore(item: Scored): Double {
        val languagePart = if (item.tier >= NO_LANGUAGE_MATCH) 0.0 else 1000.0 - item.tier * 10.0
        val hashPart = if (item.result.hashMatch) 100.0 else 0.0
        val aiPart = if (item.result.aiTranslated) 0.0 else 5.0
        val downloadsPart = kotlin.math.ln(1.0 + (item.result.downloadCount ?: 0).coerceAtLeast(0)) / 10.0
        return languagePart + hashPart + item.similarity * 50.0 + aiPart + downloadsPart.coerceAtMost(4.9)
    }

    /** Provider-insensitive identity: same release name (alphanumerics only) + same language. */
    fun dedupeKey(result: SubtitleSearchResult): String? {
        val name = (result.release?.takeIf { it.isNotBlank() } ?: result.fileName?.takeIf { it.isNotBlank() })
            ?: return null
        val base = name.lowercase(Locale.ROOT)
            .replace(Regex("(?i)\\.(srt|ass|ssa|vtt|sub|zip)$"), "")
            .filter { it.isLetterOrDigit() }
        if (base.length < 4) return null
        return base + "|" + SubtitleLanguageCodes.normalize(result.language) + "|" + (result.hearingImpaired == true)
    }
}
