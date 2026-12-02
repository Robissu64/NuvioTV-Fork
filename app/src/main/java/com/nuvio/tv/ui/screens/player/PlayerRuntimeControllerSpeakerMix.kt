package com.nuvio.tv.ui.screens.player

import android.util.Log
import com.nuvio.tv.core.player.SpeakerChannel
import com.nuvio.tv.core.player.SpeakerMixPolicy
import com.nuvio.tv.data.local.PlayerSettings
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** The test tone stops by itself after this long, so it can never be left playing. */
private const val SPEAKER_TEST_MAX_MS = 30_000L

/** The 5.1 mixer lives in the FFmpeg/ExoPlayer AC-3 path: not MPV, not device-only decoders, not Bluetooth. */
internal fun PlayerRuntimeController.isSpeakerMixRouteEligible(settings: PlayerSettings): Boolean =
    !isUsingMpvEngine() && settings.decoderPriority != 0 &&
        currentAudioOutputRoute?.isBluetooth != true &&
        !AudioOutputRouteDetector.isBluetoothMediaOutput(context)

internal fun PlayerRuntimeController.applySpeakerMixSettings(settings: PlayerSettings) {
    val eligible = isSpeakerMixRouteEligible(settings)
    val retained = centerGainAc3StreamUrl == currentStreamUrl
    val mix = settings.speakerMix
    val wantsRoute = SpeakerMixPolicy.wantsRoute(mix, settings.stereoUpmixEnabled, settings.subwoofer.isActive)
    val forceAc3 = SpeakerMixPolicy.forceAc3(wantsRoute, retained, eligible)
    _uiState.update {
        it.copy(
            speakerMix = mix,
            isSpeakerMixAvailable = eligible,
            stereoUpmixEnabled = settings.stereoUpmixEnabled,
            subwoofer = settings.subwoofer,
            speakerTestNeedsRoute = it.speakerTestNeedsRoute && !wantsRoute
        )
    }
    if (!eligible && _uiState.value.speakerTestChannel != null) setSpeakerTestChannel(null)
    ffmpegAudioRenderer?.setChannelGainsDb(mix.clamped().toArray())
    ffmpegAudioRenderer?.setStereoUpmix(settings.stereoUpmixEnabled)
    ffmpegAudioRenderer?.setBassManagement(
        settings.subwoofer.redirectHz, settings.subwoofer.boostDb, settings.subwoofer.harmonics)
    ffmpegAudioRenderer?.setForceOpticalPassthrough(forceAc3)
    val previousUpmix = lastAppliedStereoUpmix
    lastAppliedStereoUpmix = settings.stereoUpmixEnabled
    val upmixChanged = previousUpmix != null && previousUpmix != settings.stereoUpmixEnabled
    val routeBuilt = lastExoConstructionFingerprint?.forceOpticalPassthroughActive == true
    val player = _exoPlayer
    val upmixRebuild = SpeakerMixPolicy.upmixChangeNeedsRebuild(
        upmixChanged, routeBuilt, eligible, player?.audioFormat?.channelCount?.takeIf { it > 0 }
    )
    if (player == null || centerGainRebuildInFlight ||
        !(SpeakerMixPolicy.needsRouteRebuild(wantsRoute, routeBuilt, eligible) || upmixRebuild)) return
    centerGainRebuildJob?.cancel()
    val stream = currentStreamUrl
    centerGainRebuildJob = scope.launch {
        // Coalesce remote-control clicks; re-read the persisted value before rebuilding.
        delay(150)
        if (currentStreamUrl != stream || _exoPlayer == null || centerGainRebuildInFlight) return@launch
        val latest = currentPlayerSettingsForReport
        if (!isSpeakerMixRouteEligible(latest)) return@launch
        if (!upmixRebuild && !SpeakerMixPolicy.wantsRoute(
                latest.speakerMix, latest.stereoUpmixEnabled, latest.subwoofer.isActive)) {
            return@launch
        }
        val livePlayer = _exoPlayer ?: return@launch
        val position = livePlayer.currentPosition.coerceAtLeast(0L)
        val paused = !livePlayer.playWhenReady || userPausedManually
        rememberCurrentTrackPreferenceForEngineSwitch()
        livePlayer.playWhenReady = false
        centerGainAc3StreamUrl = stream
        centerGainRebuildInFlight = true
        pendingResumeProgress = null
        _uiState.update { it.copy(pendingSeekPosition = position) }
        Log.i(PlayerRuntimeController.TAG,
            "CENTER_GAIN_ROUTE: rebuild AC3 mix=${latest.speakerMix.toArray().joinToString()} " +
                "upmix=${latest.stereoUpmixEnabled} sub=${latest.subwoofer} " +
                "position=$position paused=$paused")
        initializePlayer(stream, currentHeaders, startPaused = paused, preserveCenterGainPlayback = true)
    }
}

/**
 * V1.6 per-speaker test tone: pink noise replaces the film audio on [channel]
 * (null stops it). Needs the AC-3 5.1 route to be live; otherwise the UI is told
 * to ask for a preset or the upmix first.
 */
internal fun PlayerRuntimeController.setSpeakerTestChannel(channel: SpeakerChannel?) {
    speakerTestStopJob?.cancel()
    speakerTestStopJob = null
    val renderer = ffmpegAudioRenderer
    if (channel != null && (renderer == null || !renderer.isAc3TranscodeActive())) {
        renderer?.setTestToneChannel(-1)
        _uiState.update { it.copy(speakerTestChannel = null, speakerTestNeedsRoute = true) }
        Log.i(PlayerRuntimeController.TAG, "CENTER_GAIN_TEST: tone refused, AC3 route not active")
        return
    }
    renderer?.setTestToneChannel(channel?.ordinal ?: -1)
    _uiState.update { it.copy(speakerTestChannel = channel, speakerTestNeedsRoute = false) }
    Log.i(PlayerRuntimeController.TAG, "CENTER_GAIN_TEST: tone ${channel?.name ?: "off"}")
    if (channel != null) {
        speakerTestStopJob = scope.launch {
            delay(SPEAKER_TEST_MAX_MS)
            setSpeakerTestChannel(null)
        }
    }
}
