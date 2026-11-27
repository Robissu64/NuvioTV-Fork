package com.nuvio.tv.core.player

/**
 * When the 5.1 mixer needs the FFmpeg AC-3 route. Once enabled, the route is
 * retained for this media session even if the mix returns to neutral, so live
 * changes never interrupt playback again.
 */
object SpeakerMixPolicy {
    fun needsRouteRebuild(mix: SpeakerMix, routeBuiltForMix: Boolean, eligible: Boolean): Boolean =
        eligible && !mix.clamped().isNeutral && !routeBuiltForMix

    fun forceAc3(mix: SpeakerMix, retainedForSession: Boolean, eligible: Boolean): Boolean =
        eligible && (!mix.clamped().isNeutral || retainedForSession)
}
