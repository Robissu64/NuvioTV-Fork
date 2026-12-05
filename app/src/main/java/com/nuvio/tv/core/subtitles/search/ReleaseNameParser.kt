package com.nuvio.tv.core.subtitles.search

import java.util.Locale

/**
 * Extracts title / year / season / episode from scene-like release or file
 * names ("Movie.Name.2019.1080p.WEB-DL.x264-GRP.mkv", "Show.Name.S01E02...",
 * "Show Name - 1x02 - Title", "[Group] Show_Name_2005_S03E10"). Pure Kotlin.
 */
object ReleaseNameParser {

    data class Parsed(val title: String?, val year: Int?, val season: Int?, val episode: Int?)

    private val knownExtensions = setOf(
        "mkv", "mp4", "avi", "m4v", "mov", "wmv", "ts", "m2ts", "mts", "webm", "flv",
        "mpg", "mpeg", "iso", "vob", "srt", "ass", "ssa", "vtt", "sub", "idx", "zip", "gz", "rar"
    )

    private val seasonEpisodePatterns = listOf(
        Regex("(?i)\\bS(\\d{1,2})\\s?E(\\d{1,3})(?:\\s?-?\\s?E\\d{1,3})*\\b"),
        Regex("(?i)\\b(\\d{1,2})x(\\d{2,3})\\b"),
        Regex("(?i)\\bSeason\\s?(\\d{1,2})\\s?Episode\\s?(\\d{1,3})\\b"),
        Regex("(?i)\\bTemporada\\s?(\\d{1,2})\\s?Epis[oó]dio\\s?(\\d{1,3})\\b")
    )

    /** Season-only markers ("S03", "Season 3") still end the title. */
    private val seasonOnlyPattern = Regex("(?i)\\b(?:S(\\d{1,2})|Season\\s?(\\d{1,2}))\\b")

    private val yearPattern = Regex("\\b(19[0-9]{2}|20[0-9]{2})\\b")

    private val qualityTokens = setOf(
        "2160p", "1440p", "1080p", "1080i", "720p", "576p", "540p", "480p", "360p", "4k", "uhd",
        "webdl", "web-dl", "webrip", "web-rip", "bluray", "blu-ray", "bdrip", "brrip", "bdremux",
        "remux", "hdtv", "hdrip", "dvdrip", "dvdscr", "hdcam", "x264", "x265",
        "h264", "h265", "h-264", "h-265", "hevc", "xvid", "divx", "hdr10", "dovi",
        "10bit", "8bit", "aac", "ac3", "eac3", "ddp", "dd5", "truehd", "proper", "repack",
        "unrated", "remastered", "dublado", "legendado", "amzn", "dsnp", "hmax", "atvp", "pcok"
    )

    fun parse(name: String): Parsed {
        var text = name.trim()
            .substringAfterLast('/')
            .substringAfterLast('\\')
        val ext = text.substringAfterLast('.', "").lowercase(Locale.ROOT)
        if (ext in knownExtensions) text = text.substringBeforeLast('.')

        // Leading group tags "[Group]" / "{x}" are noise; keep parenthesized years.
        text = text.replace(Regex("^\\s*(\\[[^\\]]*\\]\\s*)+"), " ")
        text = text.replace(Regex("\\[[^\\]]*\\]|\\{[^}]*\\}"), " ")
        text = text.replace(Regex("\\(([^)]*)\\)")) { m ->
            val inner = m.groupValues[1]
            if (yearPattern.matches(inner.trim())) " ${inner.trim()} " else " $inner "
        }
        text = text.replace('_', ' ').replace('.', ' ')
        text = text.replace(Regex("\\s+"), " ").trim()

        var season: Int? = null
        var episode: Int? = null
        var cut = text.length

        for (pattern in seasonEpisodePatterns) {
            val match = pattern.find(text) ?: continue
            season = match.groupValues[1].toIntOrNull()
            episode = match.groupValues[2].toIntOrNull()
            cut = minOf(cut, match.range.first)
            break
        }
        if (season == null) {
            seasonOnlyPattern.find(text)?.let { match ->
                if (match.range.first > 0) {
                    season = (match.groupValues[1].ifEmpty { match.groupValues[2] }).toIntOrNull()
                    cut = minOf(cut, match.range.first)
                }
            }
        }

        // The first year that is not the very first token (so "2012.2009.1080p" -> title 2012).
        var year: Int? = null
        for (match in yearPattern.findAll(text)) {
            if (match.range.first == 0) continue
            if (match.range.first > cut + 1 && cut < text.length && season != null) {
                // A year after SxxEyy belongs to the episode title, not the show.
                break
            }
            year = match.value.toInt()
            cut = minOf(cut, match.range.first)
            break
        }

        // Quality tokens end the title as well.
        var offset = 0
        for (token in text.split(' ')) {
            if (offset >= cut) break
            if (offset > 0 && token.lowercase(Locale.ROOT).trim('-') in qualityTokens) {
                cut = minOf(cut, offset)
                break
            }
            offset += token.length + 1
        }

        val title = cleanTitle(text.substring(0, cut.coerceIn(0, text.length)))
        return Parsed(title = title, year = year, season = season, episode = episode)
    }

    private fun cleanTitle(raw: String): String? {
        val cleaned = raw
            .replace(Regex("\\s+"), " ")
            .trim()
            .trimEnd('-', ' ', ',', ':', '(', '[')
            .trimStart('-', ' ')
            .trim()
        return cleaned.ifEmpty { null }
    }
}
