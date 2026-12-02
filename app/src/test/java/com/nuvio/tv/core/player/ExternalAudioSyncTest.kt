package com.nuvio.tv.core.player

import com.nuvio.tv.core.player.ExternalAudioSync.DurationCheck
import org.junit.Assert.assertEquals
import org.junit.Test

class ExternalAudioSyncTest {
    private val film = 2L * 60 * 60 * 1000 + 7 * 60 * 1000 // 2h07m

    @Test fun sameLengthMatches() {
        assertEquals(DurationCheck.Match, ExternalAudioSync.checkDurations(film, film + 900))
        assertEquals(DurationCheck.Match, ExternalAudioSync.checkDurations(film, film - 1500))
    }

    @Test fun palSpeedUpIsDetectedEitherWay() {
        val pal = (film / ExternalAudioSync.PAL_SPEED_RATIO).toLong()
        assertEquals(DurationCheck.SpeedMismatch, ExternalAudioSync.checkDurations(film, pal))
        assertEquals(DurationCheck.SpeedMismatch, ExternalAudioSync.checkDurations(pal, film))
    }

    @Test fun otherDifferencesReportTheSignedDifference() {
        assertEquals(DurationCheck.LengthMismatch(8_000), ExternalAudioSync.checkDurations(film, film + 8_000))
        assertEquals(DurationCheck.LengthMismatch(-120_000), ExternalAudioSync.checkDurations(film, film - 120_000))
    }

    @Test fun unknownDurations() {
        assertEquals(DurationCheck.Unknown, ExternalAudioSync.checkDurations(-1, film))
        assertEquals(DurationCheck.Unknown, ExternalAudioSync.checkDurations(film, 0))
    }

    @Test fun offsetIsClampedAndFormatted() {
        assertEquals(60_000, ExternalAudioSync.clampOffset(90_000))
        assertEquals(-60_000, ExternalAudioSync.clampOffset(-61_000))
        assertEquals("0.0 s", ExternalAudioSync.formatOffset(0))
        assertEquals("+1.2 s", ExternalAudioSync.formatOffset(1200))
        assertEquals("-0.3 s", ExternalAudioSync.formatOffset(-300))
        assertEquals("+8.0 s", ExternalAudioSync.formatDifference(8_000))
    }

    @Test fun prefersALanguageTheVideoLacks() {
        // DUAL release: English + Portuguese, under an English-only 4K video.
        assertEquals(1, ExternalAudioSync.preferredTrack(listOf("eng", "por"), listOf("en")))
        assertEquals(0, ExternalAudioSync.preferredTrack(listOf("pt-BR"), listOf("eng", "spa")))
        // Nothing new: first track.
        assertEquals(0, ExternalAudioSync.preferredTrack(listOf("eng", "und"), listOf("eng")))
        assertEquals(-1, ExternalAudioSync.preferredTrack(emptyList(), listOf("eng")))
    }
}
