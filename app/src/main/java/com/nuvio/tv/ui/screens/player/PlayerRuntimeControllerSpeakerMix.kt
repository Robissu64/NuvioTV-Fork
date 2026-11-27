package com.nuvio.tv.ui.screens.player

import android.util.Log
import com.nuvio.tv.core.player.SpeakerMixPolicy
import com.nuvio.tv.data.local.PlayerSettings
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** The 5.1 mixer lives in the FFmpeg/ExoPlayer AC-3 path: not MPV, not device-only decoders, not Bluetooth. */
internal fun PlayerRuntimeController.isSpeakerMixRouteEligible(settings: PlayerSettings): Boolean =
    !isUsingMpvEngine() && settings.decoderPriority != 0 &&
        currentAudioOutputRoute?.isBluetooth != true &&
        !AudioOutputRouteDetector.isBluetoothMediaOutput(context)

internal fun PlayerRuntimeController.applySpeakerMixSettings(settings: PlayerSettings) {
    val eligible = isSpeakerMixRouteEligible(settings)
    val retained = centerGainAc3StreamUrl == currentStreamUrl
    val mix = settings.speakerMix
    val forceAc3 = SpeakerMixPolicy.forceAc3(mix, retained, eligible)
    _uiState.update { it.copy(speakerMix = mix, isSpeakerMixAvailable = eligible) }
    ffmpegAudioRenderer?.setChannelGainsDb(mix.toArray())
    ffmpegAudioRenderer?.setForceOpticalPassthrough(forceAc3)
    val routeBuilt = lastExoConstructionFingerprint?.forceOpticalPassthroughActive == true
    if (_exoPlayer == null || centerGainRebuildInFlight ||
        !SpeakerMixPolicy.needsRouteRebuild(mix, routeBuilt, eligible)) return
    centerGainRebuildJob?.cancel()
    val stream = currentStreamUrl
    centerGainRebuildJob = scope.launch {
        // Coalesce remote-control clicks; re-read the persisted value before rebuilding.
        delay(150)
        if (currentStreamUrl != stream || _exoPlayer == null || centerGainRebuildInFlight) return@launch
        val latest = currentPlayerSettingsForReport
        if (!isSpeakerMixRouteEligible(latest) || latest.speakerMix.isNeutral) return@launch
        val player = _exoPlayer ?: return@launch
        val position = player.currentPosition.coerceAtLeast(0L)
        val paused = !player.playWhenReady || userPausedManually
        rememberCurrentTrackPreferenceForEngineSwitch()
        player.playWhenReady = false
        centerGainAc3StreamUrl = stream
        centerGainRebuildInFlight = true
        pendingResumeProgress = null
        _uiState.update { it.copy(pendingSeekPosition = position) }
        Log.i(PlayerRuntimeController.TAG,
            "CENTER_GAIN_ROUTE: rebuild AC3 mix=${latest.speakerMix.toArray().joinToString()} " +
                "position=$position paused=$paused")
        initializePlayer(stream, currentHeaders, startPaused = paused, preserveCenterGainPlayback = true)
    }
}
