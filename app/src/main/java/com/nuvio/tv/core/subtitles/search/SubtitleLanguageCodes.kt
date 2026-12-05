package com.nuvio.tv.core.subtitles.search

import java.util.Locale

/**
 * Normalizes the zoo of language codes used by subtitle sources (ISO 639-1,
 * 639-2/B, 639-2/T, OpenSubtitles legacy "pob"/"pb", SubDL "BR_PT", English
 * names) to one form: ISO 639-1 lowercase, plus "pt-br" as the only kept
 * regional variant. Unknown/blank -> "und". Pure Kotlin + java.util.
 */
object SubtitleLanguageCodes {

    const val UNDETERMINED = "und"
    const val PORTUGUESE_BRAZIL = "pt-br"

    private val brazilianAliases = setOf(
        "pob", "pb", "pt-br", "ptbr", "br-pt", "pt-brazil", "pt-bra",
        "brazilian", "brazilian portuguese", "brazillian portuguese",
        "portuguese brazil", "portuguese (brazil)", "portuguese-brazil",
        "portuguese (br)", "portuguese-br", "portugues brasil", "português brasil",
        "português (brasil)", "portugues (brasil)", "português do brasil", "portugues do brasil"
    )

    private val portugueseAliases = setOf(
        "por", "pt", "pt-pt", "ptpt", "pt-por", "portuguese", "portugues", "português",
        "portuguese (portugal)", "portuguese-portugal", "european portuguese"
    )

    /** Legacy/bibliographic or provider specific codes Java's Locale tables do not cover. */
    private val extraCodes = mapOf(
        // ISO 639-2/B
        "alb" to "sq", "arm" to "hy", "baq" to "eu", "bur" to "my", "chi" to "zh",
        "cze" to "cs", "dut" to "nl", "fre" to "fr", "geo" to "ka", "ger" to "de",
        "gre" to "el", "ice" to "is", "mac" to "mk", "mao" to "mi", "may" to "ms",
        "per" to "fa", "rum" to "ro", "slo" to "sk", "tib" to "bo", "wel" to "cy",
        // Old Java codes
        "iw" to "he", "in" to "id", "ji" to "yi",
        // OpenSubtitles / Stremio extras
        "zht" to "zh", "zhe" to "zh", "ze" to "zh", "zt" to "zh", "zh-cn" to "zh",
        "zh-tw" to "zh", "zh-hk" to "zh", "chs" to "zh", "cht" to "zh",
        "spn" to "es", "ea" to "es", "es-419" to "es", "es-la" to "es", "es-mx" to "es",
        "es-es" to "es", "scc" to "sr", "scr" to "hr", "mne" to "sr", "me" to "sr",
        "en-us" to "en", "en-gb" to "en", "fr-ca" to "fr", "fr-fr" to "fr",
        "farsi" to "fa", "farsi_persian" to "fa", "farsi/persian" to "fa", "persian" to "fa",
        "big 5 code" to "zh", "chinese bg code" to "zh", "zh_bg" to "zh", "zh-bg" to "zh",
        "latin american spanish" to "es", "spanish (latin america)" to "es",
        "spanish (spain)" to "es", "castilian" to "es", "flemish" to "nl",
        "norwegian bokmal" to "no", "norwegian bokmål" to "no", "nb" to "no", "nn" to "no",
        "nob" to "no", "nno" to "no", "fil" to "tl", "filipino" to "tl", "tagalog" to "tl",
        "kurdish" to "ku", "manipuri" to "mni", "mni" to "mni"
    )

    private val iso3ToIso1: Map<String, String> by lazy {
        val map = HashMap<String, String>()
        for (code in Locale.getISOLanguages()) {
            val iso1 = fixOldCode(code.lowercase(Locale.ROOT))
            try {
                val iso3 = Locale.forLanguageTag(code).isO3Language.lowercase(Locale.ROOT)
                if (iso3.isNotBlank()) map[iso3] = iso1
            } catch (_: Exception) {
            }
        }
        map
    }

    private val iso1Codes: Set<String> by lazy {
        Locale.getISOLanguages().map { fixOldCode(it.lowercase(Locale.ROOT)) }.toSet()
    }

    private val englishNames: Map<String, String> by lazy {
        val map = HashMap<String, String>()
        for (code in iso1Codes) {
            val name = Locale.forLanguageTag(code).getDisplayLanguage(Locale.ENGLISH).lowercase(Locale.ROOT)
            if (name.isNotBlank() && name != code) map[name] = code
        }
        map
    }

    private fun fixOldCode(code: String): String = when (code) {
        "iw" -> "he"
        "in" -> "id"
        "ji" -> "yi"
        else -> code
    }

    fun normalize(code: String?): String {
        val raw = code?.trim()?.lowercase(Locale.ROOT)?.replace('_', '-')
        if (raw.isNullOrEmpty()) return UNDETERMINED
        val compact = raw.replace(Regex("\\s+"), " ")
        if (compact in brazilianAliases) return PORTUGUESE_BRAZIL
        if (compact in portugueseAliases) return "pt"
        if (compact == UNDETERMINED || compact == "unknown" || compact == "none") return UNDETERMINED
        extraCodes[compact]?.let { return it }
        extraCodes[raw]?.let { return it }

        val codeMatch = Regex("^([a-z]{2,3})(?:-([a-z0-9]{2,4}))?$").find(compact)
        if (codeMatch != null) {
            val base = mapBaseCode(codeMatch.groupValues[1])
            val region = codeMatch.groupValues[2]
            if (base != null) {
                if (base == "pt") {
                    return if (region == "br") PORTUGUESE_BRAZIL else "pt"
                }
                return base
            }
        }

        // Names ("English", "Brazilian Portuguese", "Portuguese (Brazil)", "French - forced").
        if (compact.contains("brazil") || compact.contains("brasil")) return PORTUGUESE_BRAZIL
        englishNames[compact]?.let { return it }
        val firstWord = compact.substringBefore(' ').substringBefore('(').substringBefore('-').trim()
        if (firstWord.length > 3) {
            if (firstWord == "portuguese" || firstWord == "português" || firstWord == "portugues") return "pt"
            englishNames[firstWord]?.let { return it }
            extraCodes[firstWord]?.let { return it }
        }
        return UNDETERMINED
    }

    private fun mapBaseCode(base: String): String? {
        extraCodes[base]?.let { return it }
        if (base.length == 2) {
            val fixed = fixOldCode(base)
            return if (fixed in iso1Codes) fixed else null
        }
        iso3ToIso1[base]?.let { return it }
        return null
    }

    /** Loose match: same base language ("pt" matches "pt-br"); "und" matches nothing. */
    fun matches(a: String, b: String): Boolean {
        val na = normalize(a)
        val nb = normalize(b)
        if (na == UNDETERMINED || nb == UNDETERMINED) return false
        return baseOf(na) == baseOf(nb)
    }

    /** Exact normalized equality ("pt-br" != "pt"). */
    fun matchesExactly(a: String, b: String): Boolean {
        val na = normalize(a)
        return na != UNDETERMINED && na == normalize(b)
    }

    fun baseOf(normalized: String): String = normalized.substringBefore('-')

    fun displayName(code: String, locale: Locale): String {
        val normalized = normalize(code)
        if (normalized == UNDETERMINED) {
            return if (locale.language == "pt") "Desconhecido" else "Unknown"
        }
        val name = when (normalized) {
            PORTUGUESE_BRAZIL -> Locale.forLanguageTag("pt-BR").getDisplayName(locale)
            "pt" -> Locale.forLanguageTag("pt-PT").getDisplayName(locale)
            else -> Locale.forLanguageTag(normalized).getDisplayLanguage(locale)
        }
        if (name.isBlank() || name.equals(normalized, ignoreCase = true)) return normalized
        return name.replaceFirstChar { if (it.isLowerCase()) it.titlecase(locale) else it.toString() }
    }

    /** OpenSubtitles.com REST language codes ("pt-br", "pt-pt", "en", "zh-cn"). */
    fun toOpenSubtitlesCode(normalized: String): String? = when (val n = normalize(normalized)) {
        UNDETERMINED -> null
        PORTUGUESE_BRAZIL -> "pt-br"
        "pt" -> "pt-pt"
        "zh" -> "zh-cn"
        else -> n
    }

    /** SubDL language codes ("BR_PT", "EN", "PT"). */
    fun toSubdlCode(normalized: String): String? = when (val n = normalize(normalized)) {
        UNDETERMINED -> null
        PORTUGUESE_BRAZIL -> "BR_PT"
        else -> n.uppercase(Locale.ROOT)
    }
}
