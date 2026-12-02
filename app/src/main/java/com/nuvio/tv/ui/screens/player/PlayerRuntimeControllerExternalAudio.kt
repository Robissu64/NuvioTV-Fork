@file:androidx.annotation.OptIn(UnstableApi::class)

package com.nuvio.tv.ui.screens.player

import android.net.Uri
import android.util.Log
import android.widget.Toast
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import com.nuvio.tv.R
import com.nuvio.tv.core.player.ExternalAudioSync
import com.nuvio.tv.domain.model.Stream
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * External audio: the audio of one release played over the video of another
 * (e.g. a dubbed 1080p file under an English-only 4K video), without remuxing.
 *
 * The external file is merged next to the video with a MergingMediaSource; its
 * audio tracks join the audio menu (TrackInfo.isExternal) and the first one in a
 * language the video lacks is selected. The video keeps its own tracks, so the
 * original audio stays one click away. ExoPlayer only.
 */
internal data class ExternalAudioAttachment(
    /** The video stream this audio was attached to; another stream drops it. */
    val videoUrl: String,
    val url: String,
    val headers: Map<String, String>,
    val filename: String?,
    val sourceName: String
)

private const val EXTERNAL_AUDIO_TAG = "ExternalAudio"
private const val EXTERNAL_AUDIO_SEEK_DEBOUNCE_MS = 700L

internal fun PlayerRuntimeController.openExternalAudioPicker() {
    if (isUsingMpvEngine() || _exoPlayer == null) {
        showExternalAudioToast(R.string.audio_external_error_engine)
        return
    }
    showSourcesPanel()
    _uiState.update { it.copy(sourcesPanelPicksAudio = true) }
}

internal fun PlayerRuntimeController.toggleSourcesPanelAudioMode() {
    if (isUsingMpvEngine()) return
    _uiState.update { it.copy(sourcesPanelPicksAudio = !it.sourcesPanelPicksAudio, sourceStreamsError = null) }
}

/** A click in the sources panel: switch the whole source, or take only its audio. */
internal fun PlayerRuntimeController.onSourceStreamPicked(stream: Stream) {
    if (_uiState.value.sourcesPanelPicksAudio) {
        attachExternalAudio(stream)
    } else {
        _uiState.update { it.copy(sourcesPanelPicksAudio = false) }
        switchToSourceStream(stream)
    }
}

internal fun PlayerRuntimeController.attachExternalAudio(stream: Stream) {
    if (isUsingMpvEngine() || _exoPlayer == null) {
        showExternalAudioToast(R.string.audio_external_error_engine)
        return
    }
    externalAudioResolveJob?.cancel()
    _uiState.update { it.copy(isLoadingSourceStreams = true, sourceStreamsError = null) }
    externalAudioResolveJob = scope.launch {
        val needsResolve = stream.isTorrent() || (stream.getStreamUrl().isNullOrBlank() && stream.isDirectDebrid())
        val playable = if (needsResolve) {
            resolveDirectDebridStreamIfNeeded(stream, currentSeason, currentEpisode)
        } else {
            stream
        }
        externalAudioResolveJob = null
        val url = playable?.getStreamUrl()
        val error = when {
            url.isNullOrBlank() -> R.string.audio_external_error_no_link
            url == currentStreamUrl -> R.string.audio_external_error_same_source
            else -> null
        }
        if (error != null || url == null || playable == null) {
            _uiState.update {
                it.copy(
                    isLoadingSourceStreams = false,
                    sourceStreamsError = context.getString(error ?: R.string.audio_external_error_no_link)
                )
            }
            return@launch
        }
        val attachment = ExternalAudioAttachment(
            videoUrl = currentStreamUrl,
            url = url,
            headers = PlayerMediaSourceFactory.sanitizeHeaders(playable.behaviorHints?.proxyHeaders?.request),
            filename = playable.behaviorHints?.filename,
            sourceName = externalAudioSourceName(playable)
        )
        dismissSourcesPanel()
        externalAudioSeekJob?.cancel()
        externalAudio = attachment
        externalAudioOffsetUs.set(0L)
        externalAudioDurationMs = C.TIME_UNSET
        externalAudioSelected = true
        externalAudioInitialPickDone = false
        _uiState.update {
            it.copy(
                sourcesPanelPicksAudio = false,
                externalAudio = ExternalAudioUiState(sourceName = attachment.sourceName)
            )
        }
        Log.i(
            EXTERNAL_AUDIO_TAG,
            "EXTERNAL_AUDIO: attach host=${Uri.parse(url).host ?: "?"} name=${attachment.sourceName}"
        )
        reloadMediaSourceKeepingPosition()
    }
}

internal fun PlayerRuntimeController.removeExternalAudio() {
    if (externalAudio == null) return
    Log.i(EXTERNAL_AUDIO_TAG, "EXTERNAL_AUDIO: removed by the user")
    clearExternalAudioState()
    reloadMediaSourceKeepingPosition()
}

/** One press of the sync buttons; the seek that applies it waits for the last press. */
internal fun PlayerRuntimeController.adjustExternalAudioOffset(deltaMs: Int) {
    val current = _uiState.value.externalAudio ?: return
    val next = ExternalAudioSync.clampOffset(current.offsetMs + deltaMs)
    if (next == current.offsetMs) return
    externalAudioOffsetUs.set(next * 1000L)
    _uiState.update { it.copy(externalAudio = it.externalAudio?.copy(offsetMs = next)) }
    externalAudioSeekJob?.cancel()
    externalAudioSeekJob = scope.launch {
        delay(EXTERNAL_AUDIO_SEEK_DEBOUNCE_MS)
        val player = _exoPlayer ?: return@launch
        // ExoPlayer ignores a seek to the exact current position; -1 ms forces it.
        player.seekTo((player.currentPosition - 1L).coerceAtLeast(0L))
        Log.i(EXTERNAL_AUDIO_TAG, "EXTERNAL_AUDIO: offset ${ExternalAudioSync.formatOffset(next)} applied")
    }
}

/**
 * Wraps the video's source with the external audio when one is attached to this
 * very stream. Every place that builds the playback source goes through here, so
 * player rebuilds (speaker-mix route, tunnelled switches, error retries) keep it.
 */
internal fun PlayerRuntimeController.withExternalAudio(primary: MediaSource): MediaSource {
    val attachment = externalAudio ?: return primary
    if (attachment.videoUrl != currentStreamUrl) {
        Log.i(EXTERNAL_AUDIO_TAG, "EXTERNAL_AUDIO: video stream changed, dropping the external audio")
        clearExternalAudioState()
        return primary
    }
    val audio = ExternalAudioMediaSource(
        mediaSource = mediaSourceFactory.createExternalAudioSource(
            context = context,
            url = attachment.url,
            headers = attachment.headers,
            filename = attachment.filename
        ),
        offsetUsProvider = externalAudioOffsetUs::get,
        onDurationKnown = { externalAudioDurationMs = it }
    )
    return MergingMediaSource(primary, audio)
}

/** MergingMediaPeriod prefixes each child's track group ids with its index. */
internal fun PlayerRuntimeController.isExternalAudioGroupId(groupId: String): Boolean =
    externalAudio != null && groupId.startsWith("1:")

/**
 * Called from updateAvailableTracks once the audio list is built: marks the
 * attachment ready, runs the duration check once, and keeps the external track
 * selected while the user wants it. Returns the index it selected, if any.
 */
internal fun PlayerRuntimeController.syncExternalAudioTracks(audioTracks: List<TrackInfo>): Int? {
    if (externalAudio == null) return null
    val state = _uiState.value.externalAudio ?: return null
    val external = audioTracks.filter { it.isExternal }
    if (external.isEmpty()) return null
    if (!state.ready) {
        val videoDurationMs = _exoPlayer?.duration?.takeIf { it != C.TIME_UNSET } ?: -1L
        val check = ExternalAudioSync.checkDurations(videoDurationMs, externalAudioDurationMs)
        Log.i(
            EXTERNAL_AUDIO_TAG,
            "EXTERNAL_AUDIO: ready tracks=" +
                external.joinToString(prefix = "[", postfix = "]") { "${it.language}${if (it.isSelected) "*" else ""}" } +
                " videoMs=$videoDurationMs audioMs=$externalAudioDurationMs check=$check"
        )
        _uiState.update { it.copy(externalAudio = it.externalAudio?.copy(ready = true, durationCheck = check)) }
    }
    if (!externalAudioSelected) return null
    val pick = ExternalAudioSync.preferredTrack(
        externalLanguages = external.map { it.language },
        videoLanguages = audioTracks.filterNot { it.isExternal }.map { it.language }
    )
    val target = external.getOrNull(pick) ?: return null
    // First time: the preferred external track (the player's own default may
    // have taken the original-language track of a DUAL file). After that, any
    // external track the user picked is fine.
    val satisfied = if (externalAudioInitialPickDone) external.any { it.isSelected } else target.isSelected
    externalAudioInitialPickDone = true
    if (satisfied) return null
    // Restored preferences would flip back to the video's own track on the next
    // tracks update and fight this selection; the user's pick of the external
    // source supersedes them.
    persistedTrackPreference = persistedTrackPreference?.copy(audio = null)
    pendingEngineSwitchTrackPreference = pendingEngineSwitchTrackPreference?.let {
        it.copy(preference = it.preference.copy(audio = null))
    }
    losslessAudioDefaultAppliedForStream = true
    Log.i(EXTERNAL_AUDIO_TAG, "EXTERNAL_AUDIO: selecting ${target.name} lang=${target.language}")
    selectAudioTrack(target.index)
    return target.index
}

/** The user picked a track in the audio menu: remember whether it is the external one. */
internal fun PlayerRuntimeController.noteUserAudioTrackChoice(trackIndex: Int) {
    if (externalAudio == null) return
    val track = _uiState.value.audioTracks.getOrNull(trackIndex) ?: return
    externalAudioSelected = track.isExternal
}

/**
 * A playback error with external audio attached: drop the external audio and
 * carry on with the video's own audio. If the video itself was at fault, the
 * normal recovery runs on its next error.
 */
internal fun PlayerRuntimeController.recoverFromExternalAudioError(error: PlaybackException): Boolean {
    if (externalAudio == null || _exoPlayer == null) return false
    Log.w(EXTERNAL_AUDIO_TAG, "EXTERNAL_AUDIO: playback error ${error.errorCodeName}, dropping it", error)
    clearExternalAudioState()
    showExternalAudioToast(R.string.audio_external_error_playback)
    reloadMediaSourceKeepingPosition()
    return true
}

internal fun PlayerRuntimeController.clearExternalAudioState() {
    externalAudio = null
    externalAudioSelected = false
    externalAudioOffsetUs.set(0L)
    externalAudioDurationMs = C.TIME_UNSET
    externalAudioSeekJob?.cancel()
    externalAudioSeekJob = null
    externalAudioResolveJob?.cancel()
    externalAudioResolveJob = null
    _uiState.update { it.copy(externalAudio = null) }
}

/** Rebuilds the playback source in place (with or without external audio). */
private fun PlayerRuntimeController.reloadMediaSourceKeepingPosition() {
    val player = _exoPlayer ?: return
    val position = player.currentPosition.coerceAtLeast(0L)
    val playWhenReady = player.playWhenReady
    val subtitleConfigurations = _uiState.value.addonSubtitles
        .filter { attachedAddonSubtitleKeys.contains(addonSubtitleKey(it)) }
        .distinctBy { "${it.id}|${it.url}" }
        .map { toSubtitleConfiguration(it) }
    val primary = mediaSourceFactory.createMediaSource(
        context = context,
        url = currentStreamUrl,
        headers = currentHeaders,
        subtitleConfigurations = subtitleConfigurations,
        filename = currentFilename,
        responseHeaders = currentStreamResponseHeaders,
        mimeTypeOverride = currentStreamMimeType,
        audioDelayUsProvider = audioDelayUs::get
    )
    player.setMediaSource(withExternalAudio(primary), position)
    player.prepare()
    player.playWhenReady = playWhenReady
}

private fun PlayerRuntimeController.showExternalAudioToast(messageRes: Int) {
    Toast.makeText(context, context.getString(messageRes), Toast.LENGTH_LONG).show()
}

private fun externalAudioSourceName(stream: Stream): String {
    val candidates = listOfNotNull(
        stream.behaviorHints?.filename,
        stream.title,
        stream.description,
        stream.name
    )
    return candidates.firstNotNullOfOrNull { text ->
        text.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }
    } ?: stream.addonName
}
