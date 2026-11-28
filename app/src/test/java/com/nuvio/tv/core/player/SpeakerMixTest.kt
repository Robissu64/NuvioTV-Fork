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
    @Test fun outputGainsWithoutPreserveAreTheMix() {
        val mix = SpeakerMix(center = 4, lfe = -6)
        assertArrayEquals(mix.toArray(), mix.outputGains(preserveDynamics = false))
    }
    @Test fun preserveDynamicsShiftsByLargestBoost() {
        val mix = SpeakerMix(frontLeft = -5, frontRight = -5, center = 6, lfe = 4)
        assertEquals(6, mix.maxBoostDb)
        assertArrayEquals(intArrayOf(-11, -11, 0, -2, -6, -6), mix.outputGains(preserveDynamics = true))
    }
    @Test fun preserveDynamicsKeepsCutOnlyMixesUnchanged() {
        val night = SpeakerMix(lfe = -8, surroundLeft = -4)
        assertEquals(0, night.maxBoostDb)
        assertArrayEquals(night.toArray(), night.outputGains(preserveDynamics = true))
    }
    @Test fun preserveDynamicsNeverGoesBelowNativeFloor() {
        val mix = SpeakerMix(frontLeft = -12, center = 6)
        val out = mix.outputGains(preserveDynamics = true)
        assertEquals(-18, out[0])
        assertTrue(out.all { it >= SpeakerMix.OUTPUT_MIN_DB && it <= 0 })
    }
}
