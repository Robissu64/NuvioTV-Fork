package com.nuvio.tv.core.player

import org.junit.Assert.*
import org.junit.Test

class SpeakerMixPolicyTest {
    private val neutral = SpeakerMix()
    private val dialogue = SpeakerMix(center = 4)
    private val bassCut = SpeakerMix(lfe = -6)

    private fun wants(mix: SpeakerMix, upmix: Boolean = false) = SpeakerMixPolicy.wantsRoute(mix, upmix)

    @Test fun firstNonNeutralMixBuildsAc3Once() {
        assertTrue(SpeakerMixPolicy.needsRouteRebuild(wants(dialogue), false, true))
        assertTrue(SpeakerMixPolicy.forceAc3(wants(dialogue), false, true))
        assertFalse(SpeakerMixPolicy.needsRouteRebuild(wants(dialogue), true, true))
    }
    @Test fun attenuationOnlyAlsoNeedsTheRoute() {
        assertTrue(SpeakerMixPolicy.needsRouteRebuild(wants(bassCut), false, true))
        assertTrue(SpeakerMixPolicy.forceAc3(wants(bassCut), false, true))
    }
    @Test fun presetChangesAfterBuildDoNotRebuild() {
        assertFalse(SpeakerMixPolicy.needsRouteRebuild(wants(SpeakerMixPreset.NIGHT.mix), true, true))
        assertTrue(SpeakerMixPolicy.forceAc3(wants(SpeakerMixPreset.CINEMA.mix), true, true))
    }
    @Test fun neutralKeepsRetainedRouteButNeverStartsIt() {
        assertFalse(SpeakerMixPolicy.needsRouteRebuild(wants(neutral), true, true))
        assertTrue(SpeakerMixPolicy.forceAc3(wants(neutral), true, true))
        assertFalse(SpeakerMixPolicy.forceAc3(wants(neutral), false, true))
        assertFalse(SpeakerMixPolicy.needsRouteRebuild(wants(neutral), false, true))
    }
    @Test fun stereoUpmixAloneWantsTheRoute() {
        assertTrue(wants(neutral, upmix = true))
        assertTrue(SpeakerMixPolicy.needsRouteRebuild(wants(neutral, true), false, true))
        assertTrue(SpeakerMixPolicy.forceAc3(wants(neutral, true), false, true))
    }
    @Test fun ineligibleRouteNeverForcesAc3() {
        assertFalse(SpeakerMixPolicy.needsRouteRebuild(wants(dialogue, true), false, false))
        assertFalse(SpeakerMixPolicy.forceAc3(wants(dialogue, true), true, false))
    }
    @Test fun upmixToggleRebuildsOnlyForStereoOrUnknownTracks() {
        assertTrue(SpeakerMixPolicy.upmixChangeNeedsRebuild(true, true, true, 2))
        assertTrue(SpeakerMixPolicy.upmixChangeNeedsRebuild(true, true, true, 1))
        assertTrue(SpeakerMixPolicy.upmixChangeNeedsRebuild(true, true, true, null))
        assertFalse(SpeakerMixPolicy.upmixChangeNeedsRebuild(true, true, true, 6))
        assertFalse(SpeakerMixPolicy.upmixChangeNeedsRebuild(false, true, true, 2))
        assertFalse(SpeakerMixPolicy.upmixChangeNeedsRebuild(true, false, true, 2))
        assertFalse(SpeakerMixPolicy.upmixChangeNeedsRebuild(true, true, false, 2))
    }
    @Test fun subwooferManagementAloneWantsTheRoute() {
        assertTrue(SpeakerMixPolicy.wantsRoute(neutral, false, subwooferActive = true))
        assertTrue(SpeakerMixPolicy.needsRouteRebuild(SpeakerMixPolicy.wantsRoute(neutral, false, true), false, true))
        assertFalse(SpeakerMixPolicy.wantsRoute(neutral, false, subwooferActive = false))
    }
}
