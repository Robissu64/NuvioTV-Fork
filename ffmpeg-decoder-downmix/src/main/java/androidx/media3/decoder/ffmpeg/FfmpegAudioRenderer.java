/*
 * SPDX-License-Identifier: GPL-3.0-only
 *
 * This modified decoder module is distributed with NuvioTV under GPL-3.0-only.
 * It is based on AndroidX Media3 decoder_ffmpeg; the original Apache-2.0 notice
 * is preserved below. Additional downmix behavior was adapted from Kodi
 * (GPL-2.0-or-later). See this module's NOTICE.md for provenance details.
 */
/*
 * Copyright (C) 2016 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package androidx.media3.decoder.ffmpeg;

import static com.google.common.base.Preconditions.checkNotNull;

import android.os.Handler;
import androidx.annotation.Nullable;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.audio.AudioProcessor;
import androidx.media3.common.util.TraceUtil;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.common.util.Util;
import androidx.media3.decoder.CryptoConfig;
import androidx.media3.exoplayer.ExoPlaybackException;
import androidx.media3.exoplayer.audio.AudioRendererEventListener;
import androidx.media3.exoplayer.audio.AudioSink;
import androidx.media3.exoplayer.audio.DecoderAudioRenderer;
import androidx.media3.exoplayer.audio.DefaultAudioSink;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/** Decodes and renders audio using FFmpeg. */
@UnstableApi
public final class FfmpegAudioRenderer extends DecoderAudioRenderer<FfmpegAudioDecoder> {

  private static final String TAG = "FfmpegAudioRenderer";

  /** The number of input and output buffers. */
  private static final int NUM_BUFFERS = 16;

  /** The default input buffer size. */
  private static final int DEFAULT_INPUT_BUFFER_SIZE = 960 * 6;

  private volatile int userCenterMixLevelDb;
  @Nullable private volatile String requestedOutputLayoutName;
  private volatile int requestedOutputChannelCount;
  private volatile boolean downmixNormalizationEnabled;
  @Nullable private volatile FfmpegAudioDecoder activeDecoder;
  private volatile boolean rendererEnabled;
  private volatile boolean downmixActive;
  private volatile boolean forceOpticalPassthrough;
  private static final int[] NEUTRAL_MIX = new int[FfmpegAudioDecoder.MIXER_CHANNELS];
  /** 5.1 mixer gains (FL, FR, FC, LFE, SL, SR), applied only while transcoding to AC-3. */
  private volatile int[] channelGainsDb = NEUTRAL_MIX;
  /** V1.6: stereo sources are upmixed to 5.1 and transcoded too. */
  private volatile boolean stereoUpmix;
  /** V1.6: mixer channel playing the test tone, or -1. */
  private volatile int testToneChannel = -1;
  /** V1.7: subwoofer management (redirect crossover Hz, 0 = off; sub-bass boost dB). */
  private volatile int bassCrossoverHz;
  private volatile int subBoostDb;
  private volatile int subHarmonics;
  private volatile Set<String> deniedTranscodeMimes = Collections.emptySet();

  public FfmpegAudioRenderer() {
    this(/* eventHandler= */ null, /* eventListener= */ null);
  }

  /**
   * Creates a new instance.
   *
   * @param eventHandler A handler to use when delivering events to {@code eventListener}. May be
   *     null if delivery of events is not required.
   * @param eventListener A listener of events. May be null if delivery of events is not required.
   * @param audioProcessors Optional {@link AudioProcessor}s that will process audio before output.
   */
  public FfmpegAudioRenderer(
      @Nullable Handler eventHandler,
      @Nullable AudioRendererEventListener eventListener,
      AudioProcessor... audioProcessors) {
    this(
        eventHandler,
        eventListener,
        new DefaultAudioSink.Builder().setAudioProcessors(audioProcessors).build());
  }

  /**
   * Creates a new instance.
   *
   * @param eventHandler A handler to use when delivering events to {@code eventListener}. May be
   *     null if delivery of events is not required.
   * @param eventListener A listener of events. May be null if delivery of events is not required.
   * @param audioSink The sink to which audio will be output.
   */
  public FfmpegAudioRenderer(
      @Nullable Handler eventHandler,
      @Nullable AudioRendererEventListener eventListener,
      AudioSink audioSink) {
    // V1.6.1: exact AC-3 access-unit accounting for the transcode (see Ac3TranscodeAudioSink).
    super(eventHandler, eventListener, new Ac3TranscodeAudioSink(audioSink));
  }

  @Override
  public String getName() {
    return TAG;
  }

  @Override
  protected void onEnabled(boolean joining, boolean mayRenderStartOfStream)
      throws ExoPlaybackException {
    super.onEnabled(joining, mayRenderStartOfStream);
    rendererEnabled = true;
  }

  @Override
  protected void onDisabled() {
    try {
      super.onDisabled();
    } finally {
      rendererEnabled = false;
      downmixActive = false;
      activeDecoder = null;
    }
  }

  @Override
  protected @C.FormatSupport int supportsFormatInternal(Format format) {
    String mimeType = checkNotNull(format.sampleMimeType);
    if (!FfmpegLibrary.isAvailable() || !MimeTypes.isAudio(mimeType)) {
      return C.FORMAT_UNSUPPORTED_TYPE;
    }
    if (!FfmpegLibrary.supportsFormat(mimeType)) {
      return C.FORMAT_UNSUPPORTED_SUBTYPE;
    }
    boolean transcodeToAc3 = shouldTranscodeToAc3(mimeType, format.channelCount);

    if (!transcodeToAc3 && (format.channelCount <= 0 || format.sampleRate <= 0)) {
      return format.cryptoType == C.CRYPTO_TYPE_NONE
          ? C.FORMAT_HANDLED
          : C.FORMAT_UNSUPPORTED_DRM;
    }
    boolean supportsConfiguredOutput;
    if (transcodeToAc3) {
      int sampleRate = format.sampleRate == 32000 || format.sampleRate == 44100
          ? format.sampleRate : 48000;
      supportsConfiguredOutput = sinkSupportsFormat(
          new Format.Builder()
              .setSampleMimeType(MimeTypes.AUDIO_AC3)
              .setChannelCount(6)
              .setSampleRate(sampleRate)
              .build());
    } else {
      int outputChannelCount = resolveOutputChannelCount(format.channelCount);
      boolean shouldRequestDownmix = shouldRequestDownmix(format.channelCount, outputChannelCount);
      @C.PcmEncoding int outputEncoding =
          shouldRequestDownmix ? C.ENCODING_PCM_FLOAT : C.ENCODING_PCM_16BIT;
      supportsConfiguredOutput = sinkSupportsFormat(format, outputEncoding, outputChannelCount);
    }
    if (!supportsConfiguredOutput) {
      return C.FORMAT_UNSUPPORTED_SUBTYPE;
    }
    if (format.cryptoType != C.CRYPTO_TYPE_NONE) {
      return C.FORMAT_UNSUPPORTED_DRM;
    }
    return C.FORMAT_HANDLED;
  }

  @Override
  public @AdaptiveSupport int supportsMixedMimeTypeAdaptation() {
    return ADAPTIVE_NOT_SEAMLESS;
  }

  @Override
  protected FfmpegAudioDecoder createDecoder(Format format, @Nullable CryptoConfig cryptoConfig)
      throws FfmpegDecoderException {
    TraceUtil.beginSection("createFfmpegAudioDecoder");
    String mimeType = checkNotNull(format.sampleMimeType);
    boolean transcodeToAc3 = shouldTranscodeToAc3(mimeType, format.channelCount);
    int initialInputBufferSize =
        format.maxInputSize != Format.NO_VALUE ? format.maxInputSize : DEFAULT_INPUT_BUFFER_SIZE;
    @C.PcmEncoding int outputEncoding;
    int nativeOutputChannelCount;
    @Nullable String outputLayoutName;
    if (transcodeToAc3) {
      outputEncoding = C.ENCODING_AC3;
      nativeOutputChannelCount = 6;
      outputLayoutName = "5.1";
      downmixActive = false;
    } else {
      int outputChannelCount = resolveOutputChannelCount(format.channelCount);
      boolean shouldRequestDownmix = shouldRequestDownmix(format.channelCount, outputChannelCount);
      outputEncoding = shouldRequestDownmix ? C.ENCODING_PCM_FLOAT : C.ENCODING_PCM_16BIT;
      outputLayoutName = shouldRequestDownmix ? requestedOutputLayoutName : null;
      nativeOutputChannelCount = shouldRequestDownmix ? outputChannelCount : 0;
      downmixActive = shouldRequestDownmix;
    }
    FfmpegAudioDecoder decoder =
        new FfmpegAudioDecoder(
            format,
            NUM_BUFFERS,
            NUM_BUFFERS,
            initialInputBufferSize,
            nativeOutputChannelCount,
            outputLayoutName,
            outputEncoding);
    decoder.setUserCenterMixLevelDb(userCenterMixLevelDb);
    decoder.setChannelGainsDb(transcodeToAc3 && forceOpticalPassthrough ? channelGainsDb : NEUTRAL_MIX);
    decoder.setStereoUpmix(transcodeToAc3 && forceOpticalPassthrough && stereoUpmix);
    decoder.setTestToneChannel(forceOpticalPassthrough ? testToneChannel : -1);
    decoder.setBassManagement(bassCrossoverHz, subBoostDb, subHarmonics);
    decoder.setDownmixNormalizationEnabled(downmixNormalizationEnabled);
    activeDecoder = decoder;
    TraceUtil.endSection();
    return decoder;
  }

  @Override
  protected Format getOutputFormat(FfmpegAudioDecoder decoder) {
    checkNotNull(decoder);
    int encoding = decoder.getEncoding();
    if (encoding == C.ENCODING_AC3) {
      return new Format.Builder()
          .setSampleMimeType(MimeTypes.AUDIO_AC3)
          .setChannelCount(decoder.getChannelCount())
          .setSampleRate(decoder.getSampleRate())
          .build();
    }
    return new Format.Builder()
        .setSampleMimeType(MimeTypes.AUDIO_RAW)
        .setChannelCount(decoder.getChannelCount())
        .setSampleRate(decoder.getSampleRate())
        .setPcmEncoding(encoding)
        .build();
  }

  /** Sets the center-mix offset in dB relative to FFmpeg metadata or the default (-3 dB). */
  public void setCenterMixLevelDb(int centerMixLevelDb) {
    userCenterMixLevelDb = centerMixLevelDb;
    @Nullable FfmpegAudioDecoder decoder = activeDecoder;
    if (decoder != null) {
      decoder.setUserCenterMixLevelDb(centerMixLevelDb);
    }
  }

  /** Sets the desired FFmpeg output layout used for explicit downmix decisions. */
  public void setAudioOutputChannels(@Nullable String outputLayoutName, int outputChannelCount) {
    requestedOutputLayoutName = outputLayoutName;
    requestedOutputChannelCount = outputChannelCount;
  }

  /** Sets whether downmix normalization should be enabled. */
  public void setDownmixNormalizationEnabled(boolean downmixNormalizationEnabled) {
    this.downmixNormalizationEnabled = downmixNormalizationEnabled;
    @Nullable FfmpegAudioDecoder decoder = activeDecoder;
    if (decoder != null) {
      decoder.setDownmixNormalizationEnabled(downmixNormalizationEnabled);
    }
  }

  public void setForceOpticalPassthrough(boolean enabled) {
    this.forceOpticalPassthrough = enabled;
    @Nullable FfmpegAudioDecoder decoder = activeDecoder;
    if (decoder != null) {
      decoder.setChannelGainsDb(enabled ? channelGainsDb : NEUTRAL_MIX);
      decoder.setTestToneChannel(enabled ? testToneChannel : -1);
    }
  }

  /**
   * Upmixes stereo sources to 5.1 on the AC-3 route. Only decoders created after this call
   * change route (a stereo track needs a new decoder); the active one keeps its mode.
   */
  public void setStereoUpmix(boolean enabled) {
    stereoUpmix = enabled;
  }

  /** Subwoofer management on the AC-3 transcode, applied live to the active decoder. */
  public void setBassManagement(int crossoverHz, int boostDb, int harmonics) {
    bassCrossoverHz = crossoverHz;
    subBoostDb = boostDb;
    subHarmonics = harmonics;
    @Nullable FfmpegAudioDecoder decoder = activeDecoder;
    if (decoder != null) decoder.setBassManagement(crossoverHz, boostDb, harmonics);
  }

  /** Plays the test tone on mixer channel 0..5 (FL, FR, FC, LFE, SL, SR), live; -1 stops it. */
  public void setTestToneChannel(int channel) {
    testToneChannel = channel >= 0 && channel < FfmpegAudioDecoder.MIXER_CHANNELS ? channel : -1;
    @Nullable FfmpegAudioDecoder decoder = activeDecoder;
    if (decoder != null) decoder.setTestToneChannel(forceOpticalPassthrough ? testToneChannel : -1);
  }

  /**
   * Sets the 5.1 mixer gains (dB, order FL, FR, FC, LFE, SL, SR) used while this renderer
   * transcodes to AC-3. Applied live to the active decoder; values are clamped there.
   */
  public void setChannelGainsDb(@Nullable int[] gainsDb) {
    int[] next = new int[FfmpegAudioDecoder.MIXER_CHANNELS];
    if (gainsDb != null) {
      System.arraycopy(gainsDb, 0, next, 0, Math.min(gainsDb.length, next.length));
    }
    channelGainsDb = next;
    @Nullable FfmpegAudioDecoder decoder = activeDecoder;
    if (decoder != null) decoder.setChannelGainsDb(forceOpticalPassthrough ? next : NEUTRAL_MIX);
  }

  // The app calls this API; the source module previously lagged behind its AAR.
  public void setDeniedTranscodeMimes(@Nullable Set<String> mimeTypes) {
    deniedTranscodeMimes = mimeTypes == null || mimeTypes.isEmpty()
        ? Collections.emptySet() : Collections.unmodifiableSet(new HashSet<>(mimeTypes));
  }

  private boolean shouldTranscodeToAc3(String mimeType, int channelCount) {
    // Unlike upstream, AC-3 multichannel must also be decoded for real FC gain.
    boolean requested = forceOpticalPassthrough
        || (!MimeTypes.AUDIO_AC3.equals(mimeType) && deniedTranscodeMimes.contains(mimeType));
    return requested && (channelCount > 2 || channelCount <= 0
        || (channelCount == 2 && stereoUpmix && forceOpticalPassthrough));
  }

  public boolean isAc3TranscodeActive() {
    @Nullable FfmpegAudioDecoder decoder = activeDecoder;
    return rendererEnabled && decoder != null && decoder.getEncoding() == C.ENCODING_AC3;
  }

  /** Returns whether this renderer is the active playback path for FFmpeg downmix + center mix. */
  public boolean isCenterMixActive() {
    return rendererEnabled && activeDecoder != null && downmixActive;
  }

  /** Returns whether this renderer is the active playback path for FFmpeg audio decoding. */
  public boolean isAudioPathActive() {
    return rendererEnabled && activeDecoder != null;
  }

  /**
   * Returns whether the renderer's {@link AudioSink} supports the PCM format that will be output
   * from the decoder for the given input format and requested output encoding.
   */
  private boolean sinkSupportsFormat(
      Format inputFormat, @C.PcmEncoding int pcmEncoding, int channelCount) {
    if (channelCount <= 0 || inputFormat.sampleRate <= 0) {
      return false;
    }
    return sinkSupportsFormat(Util.getPcmFormat(pcmEncoding, channelCount, inputFormat.sampleRate));
  }

  private int resolveOutputChannelCount(int inputChannelCount) {
    if (inputChannelCount <= 0) {
      return inputChannelCount;
    }
    int configuredChannelCount = requestedOutputChannelCount;
    if (configuredChannelCount <= 0 || configuredChannelCount >= inputChannelCount) {
      return inputChannelCount;
    }
    return configuredChannelCount;
  }

  private boolean shouldRequestDownmix(int inputChannelCount, int outputChannelCount) {
    return requestedOutputChannelCount > 0 && outputChannelCount < inputChannelCount;
  }
}
