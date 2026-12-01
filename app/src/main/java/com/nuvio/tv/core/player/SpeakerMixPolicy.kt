package com.nuvio.tv.core.player

/**
 * When the 5.1 mixer needs the FFmpeg AC-3 route. The route is wanted by a
 * non-neutral mix or by the stereo upmix (V1.6). Once enabled, it is retained
 * for this media session even if it is no longer wanted, so live changes never
 * interrupt playback again.
 */
object SpeakerMixPolicy {
    fun wantsRoute(mix: SpeakerMix, stereoUpmix: Boolean, subwooferActive: Boolean = false): Boolean =
        !mix.clamped().isNeutral || stereoUpmix || subwooferActive

    fun needsRouteRebuild(wantsRoute: Boolean, routeBuiltForMix: Boolean, eligible: Boolean): Boolean =
        eligible && wantsRoute && !routeBuiltForMix

    fun forceAc3(wantsRoute: Boolean, retainedForSession: Boolean, eligible: Boolean): Boolean =
        eligible && (wantsRoute || retainedForSession)

    /**
     * A stereo track keeps the decoder it was opened with, so toggling the upmix
     * needs a rebuild while one is playing (or before the format is known).
     */
    fun upmixChangeNeedsRebuild(
        upmixChanged: Boolean,
        routeBuiltForMix: Boolean,
        eligible: Boolean,
        audioChannelCount: Int?
    ): Boolean = upmixChanged && routeBuiltForMix && eligible &&
        (audioChannelCount == null || audioChannelCount in 1..2)
}
