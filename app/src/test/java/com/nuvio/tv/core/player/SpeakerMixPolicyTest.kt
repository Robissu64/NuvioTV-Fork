package com.nuvio.tv.core.player

import org.junit.Assert.*
import org.junit.Test

class SpeakerMixPolicyTest {
    private val neutral = SpeakerMix()
    private val dialogue = SpeakerMix(center = 4)
    private val bassCut = SpeakerMix(lfe = -6)

    @Test fun firstNonNeutralMixBuildsAc3Once() {
        assertTrue(SpeakerMixPolicy.needsRouteRebuild(dialogue, false, true))
        assertTrue(SpeakerMixPolicy.forceAc3(dialogue, false, true))
        assertFalse(SpeakerMixPolicy.needsRouteRebuild(dialogue, true, true))
    }
    @Test fun attenuationOnlyAlsoNeedsTheRoute() {
        assertTrue(SpeakerMixPolicy.needsRouteRebuild(bassCut, false, true))
        assertTrue(SpeakerMixPolicy.forceAc3(bassCut, false, true))
    }
    @Test fun liveChangesUseTheBuiltRoute() {
        assertFalse(SpeakerMixPolicy.needsRouteRebuild(SpeakerMixPreset.NIGHT.mix, true, true))
        assertTrue(SpeakerMixPolicy.forceAc3(SpeakerMixPreset.CINEMA.mix, true, true))
    }
    @Test fun backToNeutralKeepsAc3WithoutRebuild() {
        assertFalse(SpeakerMixPolicy.needsRouteRebuild(neutral, true, true))
        assertTrue(SpeakerMixPolicy.forceAc3(neutral, true, true))
        assertFalse(SpeakerMixPolicy.forceAc3(neutral, false, true))
    }
    @Test fun bluetoothAndDeviceOnlyNeverForceAc3() {
        assertFalse(SpeakerMixPolicy.needsRouteRebuild(dialogue, false, false))
        assertFalse(SpeakerMixPolicy.forceAc3(dialogue, true, false))
    }
}
