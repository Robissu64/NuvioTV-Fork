package com.nuvio.tv.core.subtitles.search

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class SubtitleLanguageCodesTest {

    @Test fun brazilianPortugueseAliases() {
        for (code in listOf("pob", "pb", "pt-BR", "pt_br", "BR_PT", "brazilian portuguese", "Portuguese (Brazil)", "PT-BR")) {
            assertEquals(code, "pt-br", SubtitleLanguageCodes.normalize(code))
        }
    }

    @Test fun europeanPortugueseAliases() {
        for (code in listOf("por", "pt", "pt-PT", "Portuguese", "PT")) {
            assertEquals(code, "pt", SubtitleLanguageCodes.normalize(code))
        }
    }

    @Test fun isoThreeLetterAndNames() {
        assertEquals("en", SubtitleLanguageCodes.normalize("eng"))
        assertEquals("en", SubtitleLanguageCodes.normalize("en"))
        assertEquals("en", SubtitleLanguageCodes.normalize("English"))
        assertEquals("es", SubtitleLanguageCodes.normalize("spa"))
        assertEquals("es", SubtitleLanguageCodes.normalize("Spanish"))
        assertEquals("fr", SubtitleLanguageCodes.normalize("fre"))
        assertEquals("fr", SubtitleLanguageCodes.normalize("fra"))
        assertEquals("de", SubtitleLanguageCodes.normalize("ger"))
        assertEquals("zh", SubtitleLanguageCodes.normalize("chi"))
        assertEquals("zh", SubtitleLanguageCodes.normalize("zh-TW"))
        assertEquals("he", SubtitleLanguageCodes.normalize("heb"))
        assertEquals("he", SubtitleLanguageCodes.normalize("iw"))
        assertEquals("es", SubtitleLanguageCodes.normalize("es-419"))
        assertEquals("fa", SubtitleLanguageCodes.normalize("farsi_persian"))
    }

    @Test fun unknownOrBlankIsUnd() {
        assertEquals("und", SubtitleLanguageCodes.normalize(null))
        assertEquals("und", SubtitleLanguageCodes.normalize(""))
        assertEquals("und", SubtitleLanguageCodes.normalize("   "))
        assertEquals("und", SubtitleLanguageCodes.normalize("xx-klingon-thing"))
        assertEquals("und", SubtitleLanguageCodes.normalize("und"))
    }

    @Test fun matchingIsLooseOnRegionButNotOnUnd() {
        assertTrue(SubtitleLanguageCodes.matches("pt", "pob"))
        assertTrue(SubtitleLanguageCodes.matches("pt-BR", "pb"))
        assertTrue(SubtitleLanguageCodes.matches("eng", "en"))
        assertFalse(SubtitleLanguageCodes.matches("en", "pt"))
        assertFalse(SubtitleLanguageCodes.matches("und", "und"))
        assertTrue(SubtitleLanguageCodes.matchesExactly("pob", "pt-br"))
        assertFalse(SubtitleLanguageCodes.matchesExactly("por", "pt-br"))
    }

    @Test fun providerCodes() {
        assertEquals("pt-br", SubtitleLanguageCodes.toOpenSubtitlesCode("pt-br"))
        assertEquals("pt-pt", SubtitleLanguageCodes.toOpenSubtitlesCode("pt"))
        assertEquals("en", SubtitleLanguageCodes.toOpenSubtitlesCode("eng"))
        assertNull(SubtitleLanguageCodes.toOpenSubtitlesCode("und"))
        assertEquals("BR_PT", SubtitleLanguageCodes.toSubdlCode("pt-br"))
        assertEquals("EN", SubtitleLanguageCodes.toSubdlCode("en"))
        assertEquals("PT", SubtitleLanguageCodes.toSubdlCode("por"))
    }

    @Test fun displayNames() {
        assertEquals("Portuguese (Brazil)", SubtitleLanguageCodes.displayName("pob", Locale.ENGLISH))
        assertEquals("English", SubtitleLanguageCodes.displayName("eng", Locale.ENGLISH))
        assertEquals("Inglês", SubtitleLanguageCodes.displayName("en", Locale.forLanguageTag("pt-BR")))
        assertEquals("Unknown", SubtitleLanguageCodes.displayName("", Locale.ENGLISH))
        assertEquals("Desconhecido", SubtitleLanguageCodes.displayName("und", Locale.forLanguageTag("pt-BR")))
    }
}
