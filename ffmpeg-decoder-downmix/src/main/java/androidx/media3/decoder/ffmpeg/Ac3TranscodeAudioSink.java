/*
 * SPDX-License-Identifier: GPL-3.0-only
 */
package androidx.media3.decoder.ffmpeg;

import androidx.annotation.Nullable;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.util.Log;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.exoplayer.audio.AudioSink;
import androidx.media3.exoplayer.audio.ForwardingAudioSink;
import java.nio.ByteBuffer;

/**
 * V1.6.1: keeps the media clock exact while {@link FfmpegAudioRenderer} feeds AC-3 it
 * encoded itself.
 *
 * <p>{@code DecoderAudioRenderer} hands every decoder output buffer to the sink as ONE
 * encoded access unit, and calls {@link #handleDiscontinuity()} whenever the decoder
 * produced an empty buffer. Both assumptions hold for E-AC-3/AC-3 5.1 sources (each
 * packet becomes exactly one 1536-sample AC-3 frame) but not for sources whose frames
 * have another length (stereo upmix, MP3, AAC, DTS...): there a buffer carries zero or
 * two AC-3 frames. The sink then under-counts the audio it was given and re-anchors its
 * clock at every empty buffer, pushing the video ahead of the sound (measured on the TV:
 * about 0.6-0.8 s late, clock racing at 1.67x).
 *
 * <p>This wrapper counts the AC-3 syncframes actually present in each buffer, and drops
 * the renderer's "empty buffer" discontinuities while transcoding: the encoded stream is
 * continuous, an empty buffer only means "no full frame yet". Real seeks still go
 * through {@link #flush()}, and the wrapped sink keeps its own drift check.
 */
@UnstableApi
/* package */ final class Ac3TranscodeAudioSink extends ForwardingAudioSink {

  private static final String TAG = "FfmpegAc3Sink";
  // AC-3 bit rates (kbit/s) by frmsizecod / 2, and 44.1 kHz syncframe sizes in words.
  private static final int[] BITRATE_KBPS = {
    32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320, 384, 448, 512, 576, 640
  };
  private static final int[] WORDS_44_1 = {
    69, 87, 104, 121, 139, 174, 208, 243, 278, 348, 417, 487, 557, 696, 835, 975, 1114, 1253, 1393
  };

  private boolean ac3Input;
  private boolean loggedMultiFrame;
  private boolean loggedSuppressed;

  public Ac3TranscodeAudioSink(AudioSink sink) {
    super(sink);
  }

  @Override
  public void configure(Format inputFormat, int specifiedBufferSize, @Nullable int[] outputChannels)
      throws ConfigurationException {
    ac3Input = MimeTypes.AUDIO_AC3.equals(inputFormat.sampleMimeType);
    super.configure(inputFormat, specifiedBufferSize, outputChannels);
  }

  @Override
  public boolean handleBuffer(ByteBuffer buffer, long presentationTimeUs, int encodedAccessUnitCount)
      throws InitializationException, WriteException {
    if (ac3Input) {
      int frames = countSyncframes(buffer);
      if (frames > 0) {
        if (frames > 1 && !loggedMultiFrame) {
          Log.d(TAG, "CENTER_TEST_V1_6: AC3 buffer with " + frames + " syncframes counted as " + frames);
          loggedMultiFrame = true;
        }
        encodedAccessUnitCount = frames;
      }
    }
    return super.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount);
  }

  @Override
  public void handleDiscontinuity() {
    if (ac3Input) {
      if (!loggedSuppressed) {
        Log.d(TAG, "CENTER_TEST_V1_6: empty-buffer discontinuity ignored on the AC3 transcode");
        loggedSuppressed = true;
      }
      return;
    }
    super.handleDiscontinuity();
  }

  /** Number of whole AC-3 syncframes from the buffer's position, or 0 if it is not AC-3. */
  /* package */ static int countSyncframes(ByteBuffer buffer) {
    int position = buffer.position();
    int limit = buffer.limit();
    int count = 0;
    while (limit - position >= 5) {
      if ((buffer.get(position) & 0xFF) != 0x0B || (buffer.get(position + 1) & 0xFF) != 0x77) {
        break;
      }
      int size = syncframeSizeBytes(buffer.get(position + 4) & 0xFF);
      if (size <= 0 || position + size > limit) {
        break;
      }
      count++;
      position += size;
    }
    return count;
  }

  private static int syncframeSizeBytes(int fscodAndFrmsizecod) {
    int fscod = fscodAndFrmsizecod >> 6;
    int frmsizecod = fscodAndFrmsizecod & 0x3F;
    int half = frmsizecod / 2;
    if (half >= BITRATE_KBPS.length) {
      return 0;
    }
    switch (fscod) {
      case 0: // 48 kHz
        return BITRATE_KBPS[half] * 4;
      case 1: // 44.1 kHz
        return (WORDS_44_1[half] + (frmsizecod & 1)) * 2;
      case 2: // 32 kHz
        return BITRATE_KBPS[half] * 6;
      default:
        return 0;
    }
  }
}
