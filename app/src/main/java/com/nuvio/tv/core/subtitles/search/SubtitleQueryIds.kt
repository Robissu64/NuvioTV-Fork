package com.nuvio.tv.core.subtitles.search

/** Identity helpers shared by the providers. Pure Kotlin. */
internal object SubtitleQueryIds {

    private val imdbPattern = Regex("^tt\\d{5,10}$")
    private val hashPattern = Regex("^[0-9a-fA-F]{16}$")

    fun isValidHash(hash: String): Boolean = hashPattern.matches(hash)

    /** "tt0133093" from the query or from a Cinemeta-style stremio id; null otherwise. */
    fun imdbId(query: SubtitleSearchQuery): String? {
        query.imdbId?.trim()?.lowercase()?.substringBefore(':')?.takeIf { imdbPattern.matches(it) }?.let { return it }
        return query.stremioId?.trim()?.lowercase()?.substringBefore(':')?.takeIf { imdbPattern.matches(it) }
    }

    /** OpenSubtitles wants the numeric part without leading zeros. */
    fun numericImdb(imdb: String): String? =
        imdb.removePrefix("tt").trimStart('0').takeIf { it.isNotEmpty() && it.all(Char::isDigit) }

    fun tmdbId(query: SubtitleSearchQuery): Int? {
        query.tmdbId?.takeIf { it > 0 }?.let { return it }
        val sid = query.stremioId?.trim() ?: return null
        if (!sid.startsWith("tmdb:", ignoreCase = true)) return null
        return sid.substring(5).substringBefore(':').toIntOrNull()?.takeIf { it > 0 }
    }

    /**
     * Fills gaps from the stremio id ("tt0903747:1:1" / "tmdb:1396:1:1"):
     * imdb/tmdb ids and season/episode for episodes.
     */
    fun enrich(query: SubtitleSearchQuery): SubtitleSearchQuery {
        var q = query.copy(imdbId = imdbId(query))
        q = q.copy(tmdbId = tmdbId(q))
        val parts = q.stremioId?.split(':').orEmpty()
        if (q.kind == SubtitleMediaKind.EPISODE && parts.size >= 3) {
            val season = parts[parts.size - 2].toIntOrNull()
            val episode = parts[parts.size - 1].toIntOrNull()
            if (season != null && episode != null) {
                if (q.season == null) q = q.copy(season = season)
                if (q.episode == null) q = q.copy(episode = episode)
            }
        }
        if (q.kind == SubtitleMediaKind.EPISODE && (q.season == null || q.episode == null)) {
            val parsed = q.fileName?.let { ReleaseNameParser.parse(it) }
            if (parsed != null) {
                if (q.season == null && parsed.season != null) q = q.copy(season = parsed.season)
                if (q.episode == null && parsed.episode != null) q = q.copy(episode = parsed.episode)
            }
        }
        val hash = q.videoHash?.trim()?.lowercase()
        q = q.copy(videoHash = hash?.takeIf { isValidHash(it) })
        q = q.copy(languages = q.languages.map { SubtitleLanguageCodes.normalize(it) }
            .filter { it != SubtitleLanguageCodes.UNDETERMINED }.distinct())
        return q
    }

    /** Title/year for text searches: explicit values, else parsed from the file name. */
    fun titleAndYear(query: SubtitleSearchQuery): Pair<String?, Int?> {
        val parsed = query.fileName?.let { ReleaseNameParser.parse(it) }
        val title = query.title?.trim()?.takeIf { it.isNotEmpty() } ?: parsed?.title
        val year = query.year ?: parsed?.year
        return title to year
    }
}
