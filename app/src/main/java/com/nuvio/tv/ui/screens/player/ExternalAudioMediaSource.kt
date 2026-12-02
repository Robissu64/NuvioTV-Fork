@file:androidx.annotation.OptIn(UnstableApi::class)

package com.nuvio.tv.ui.screens.player

import androidx.media3.common.C
import androidx.media3.common.StreamKey
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.exoplayer.FormatHolder
import androidx.media3.exoplayer.LoadingInfo
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.source.FilteringMediaSource
import androidx.media3.exoplayer.source.MediaPeriod
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.SampleStream
import androidx.media3.exoplayer.source.TrackGroupArray
import androidx.media3.exoplayer.source.WrappingMediaSource
import androidx.media3.exoplayer.trackselection.ExoTrackSelection
import androidx.media3.exoplayer.upstream.Allocator

/**
 * The audio of another release, merged next to the current video with a
 * MergingMediaSource. Only its audio tracks are exposed, and its timeline is
 * shifted by the sync offset: a sample at time t of this file plays at t + offset.
 *
 * The offset is read when the period is prepared or seeks, and held fixed in
 * between, so a change takes effect on the next seek (the controller seeks in
 * place after the user stops adjusting). Shifting the audio itself, instead of
 * the video as AudioDelayMediaSource does, keeps this file's buffered position
 * honest, which matters for offsets of many seconds.
 *
 * MergingMediaPeriod requires every child to land exactly on the position it was
 * given, so seekToUs and selectTracks always return the requested position.
 */
internal class ExternalAudioMediaSource(
    mediaSource: MediaSource,
    private val offsetUsProvider: () -> Long,
    private val onDurationKnown: (Long) -> Unit
) : WrappingMediaSource(FilteringMediaSource(mediaSource, C.TRACK_TYPE_AUDIO)) {

    override fun createPeriod(
        id: MediaSource.MediaPeriodId,
        allocator: Allocator,
        startPositionUs: Long
    ): MediaPeriod {
        val childStartUs = (startPositionUs - offsetUsProvider()).coerceAtLeast(0L)
        return ExternalAudioMediaPeriod(
            child = mediaSource.createPeriod(id, allocator, childStartUs),
            offsetUsProvider = offsetUsProvider
        )
    }

    override fun releasePeriod(mediaPeriod: MediaPeriod) {
        mediaSource.releasePeriod((mediaPeriod as ExternalAudioMediaPeriod).child)
    }

    override fun onChildSourceInfoRefreshed(newTimeline: Timeline) {
        if (!newTimeline.isEmpty) {
            val window = newTimeline.getWindow(0, Timeline.Window())
            if (window.durationUs != C.TIME_UNSET) onDurationKnown(window.durationMs)
        }
        refreshSourceInfo(newTimeline)
    }
}

internal class ExternalAudioMediaPeriod(
    val child: MediaPeriod,
    private val offsetUsProvider: () -> Long
) : MediaPeriod, MediaPeriod.Callback {

    @Volatile
    var offsetUs: Long = offsetUsProvider()
        private set
    private var callback: MediaPeriod.Callback? = null

    fun toChild(positionUs: Long): Long = (positionUs - offsetUs).coerceAtLeast(0L)

    private fun fromChild(childUs: Long): Long =
        if (childUs == C.TIME_END_OF_SOURCE || childUs == C.TIME_UNSET) childUs else childUs + offsetUs

    override fun prepare(callback: MediaPeriod.Callback, positionUs: Long) {
        this.callback = callback
        offsetUs = offsetUsProvider()
        child.prepare(this, toChild(positionUs))
    }

    override fun maybeThrowPrepareError() {
        child.maybeThrowPrepareError()
    }

    override fun getTrackGroups(): TrackGroupArray = child.trackGroups

    override fun getStreamKeys(trackSelections: List<ExoTrackSelection>): List<StreamKey> =
        child.getStreamKeys(trackSelections)

    override fun selectTracks(
        selections: Array<ExoTrackSelection?>,
        mayRetainStreamFlags: BooleanArray,
        streams: Array<SampleStream?>,
        streamResetFlags: BooleanArray,
        positionUs: Long
    ): Long {
        val childStreams = arrayOfNulls<SampleStream>(streams.size)
        for (index in streams.indices) {
            childStreams[index] = (streams[index] as? OffsetSampleStream)?.child ?: streams[index]
        }
        child.selectTracks(selections, mayRetainStreamFlags, childStreams, streamResetFlags, toChild(positionUs))
        for (index in streams.indices) {
            val childStream = childStreams[index]
            val current = streams[index] as? OffsetSampleStream
            streams[index] = when {
                childStream == null -> null
                current?.child === childStream -> current
                else -> OffsetSampleStream(childStream, this)
            }
        }
        return positionUs
    }

    override fun discardBuffer(positionUs: Long, toKeyframe: Boolean) {
        child.discardBuffer(toChild(positionUs), toKeyframe)
    }

    override fun readDiscontinuity(): Long = fromChild(child.readDiscontinuity())

    override fun seekToUs(positionUs: Long): Long {
        offsetUs = offsetUsProvider()
        child.seekToUs(toChild(positionUs))
        return positionUs
    }

    // Audio has no sync points worth snapping to; the video child decides.
    override fun getAdjustedSeekPositionUs(positionUs: Long, seekParameters: SeekParameters): Long = positionUs

    override fun getBufferedPositionUs(): Long = fromChild(child.bufferedPositionUs)

    override fun getNextLoadPositionUs(): Long = fromChild(child.nextLoadPositionUs)

    override fun continueLoading(loadingInfo: LoadingInfo): Boolean =
        child.continueLoading(
            loadingInfo.buildUpon()
                .setPlaybackPositionUs(toChild(loadingInfo.playbackPositionUs))
                .build()
        )

    override fun isLoading(): Boolean = child.isLoading

    override fun reevaluateBuffer(positionUs: Long) {
        child.reevaluateBuffer(toChild(positionUs))
    }

    override fun onPrepared(mediaPeriod: MediaPeriod) {
        callback?.onPrepared(this)
    }

    override fun onContinueLoadingRequested(source: MediaPeriod) {
        callback?.onContinueLoadingRequested(this)
    }
}

private class OffsetSampleStream(
    val child: SampleStream,
    private val period: ExternalAudioMediaPeriod
) : SampleStream {

    override fun isReady(): Boolean = child.isReady

    override fun maybeThrowError() {
        child.maybeThrowError()
    }

    override fun readData(formatHolder: FormatHolder, buffer: DecoderInputBuffer, readFlags: Int): Int {
        val result = child.readData(formatHolder, buffer, readFlags)
        if (result == C.RESULT_BUFFER_READ && !buffer.isEndOfStream) {
            buffer.timeUs += period.offsetUs
        }
        return result
    }

    override fun skipData(positionUs: Long): Int = child.skipData(period.toChild(positionUs))
}
