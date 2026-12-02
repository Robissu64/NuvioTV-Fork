package com.nuvio.tv.core.player

import org.junit.Assert.*
import org.junit.Test

class SpeakerMixTest {
    @Test fun arrayOrderMatchesNativeLayer() {
        val mix = SpeakerMix(1, 2, 3, 4, 5, 6)
        assertArrayEquals(intArrayOf(1, 2, 3, 4, 5, 6), mix.toArray())
    }
    @Test fun withClampsEveryChannel() {
        var mix = SpeakerMix()
        for (channel in SpeakerChannel.values()) {
            mix = mix.with(channel, 30)
            assertEquals(SpeakerMix.MAX_DB, mix[channel])
            mix = mix.with(channel, -40)
            assertEquals(SpeakerMix.MIN_DB, mix[channel])
        }
        assertEquals(SpeakerMix(-12, -12, -12, -12, -12, -12), mix)
    }
    @Test fun neutralAndPresetsAreDetected() {
        assertTrue(SpeakerMix().isNeutral)
        assertEquals(SpeakerMixPreset.ORIGINAL, SpeakerMix().preset)
        assertEquals(SpeakerMixPreset.DIALOGUE, SpeakerMix(center = 4).preset)
        assertNull(SpeakerMix(center = 5).preset)
        assertFalse(SpeakerMix(lfe = -1).isNeutral)
    }
    @Test fun presetsCycleAndCustomRestarts() {
        assertEquals(SpeakerMixPreset.DIALOGUE, SpeakerMixPreset.after(SpeakerMix()))
        assertEquals(SpeakerMixPreset.NIGHT, SpeakerMixPreset.after(SpeakerMix(center = 4)))
        assertEquals(SpeakerMixPreset.CINEMA, SpeakerMixPreset.after(SpeakerMixPreset.NIGHT.mix))
        assertEquals(SpeakerMixPreset.ORIGINAL, SpeakerMixPreset.after(SpeakerMixPreset.CINEMA.mix))
        assertEquals(SpeakerMixPreset.ORIGINAL, SpeakerMixPreset.after(SpeakerMix(center = 5)))
    }
    @Test fun presetsStayInsideTheNativeRange() {
        for (preset in SpeakerMixPreset.values()) assertEquals(preset.mix, preset.mix.clamped())
    }
    @Test fun summaryListsOnlyChangedChannels() {
        val text = SpeakerMix(center = 4, lfe = -6).summary { it.name }
        assertEquals("CENTER +4 dB · LFE -6 dB", text)
        assertEquals("", SpeakerMix().summary { it.name })
    }
    @Test fun subwooferDefaultsOffAndCycles() {
        val off = SubwooferSettings()
        assertFalse(off.isActive)
        assertEquals(listOf(80, 100, 120, 0), generateSequence(off) { it.nextRedirect() }.drop(1).take(4).map { it.redirectHz }.toList())
        assertEquals(listOf(3, 6, 9, 0), generateSequence(off) { it.nextBoost() }.drop(1).take(4).map { it.boostDb }.toList())
        assertTrue(SubwooferSettings(redirectHz = 100).isActive)
        assertTrue(SubwooferSettings(boostDb = 6).isActive)
    }
    @Test fun subwooferClampsToSupportedChoices() {
        assertEquals(SubwooferSettings(0, 9), SubwooferSettings(90, 20).clamped())
        assertEquals(SubwooferSettings(120, 3), SubwooferSettings(120, 4).clamped())
        assertEquals(SubwooferSettings(0, 0), SubwooferSettings(-5, -5).clamped())
        assertFalse(SubwooferSettings(90, 2).isActive)
    }
    @Test fun harmonicsCycleAndActivate() {
        val off = SubwooferSettings()
        assertEquals(listOf(1, 2, 3, 0), generateSequence(off) { it.nextHarmonics() }.drop(1).take(4).map { it.harmonics }.toList())
        assertTrue(SubwooferSettings(harmonics = 3).isActive)
        assertEquals(3, SubwooferSettings(harmonics = 9).clamped().harmonics)
        assertEquals(0, SubwooferSettings(harmonics = -2).clamped().harmonics)
    }
}
