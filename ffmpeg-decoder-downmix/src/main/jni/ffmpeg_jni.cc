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
#include <android/log.h>
#include <jni.h>
#include <math.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include "channel_gain.h"
#include "test_tone.h"
#include "bass_manager.h"

extern "C" {
#ifdef __cplusplus
#define __STDC_CONSTANT_MACROS
#ifdef _STDINT_H
#undef _STDINT_H
#endif
#include <stdint.h>
#endif
#include <libavcodec/avcodec.h>
#include <libavutil/channel_layout.h>
#include <libavutil/downmix_info.h>
#include <libavutil/error.h>
#include <libavutil/opt.h>
#include <libswresample/swresample.h>
#include <libavutil/audio_fifo.h>
#include <libavfilter/avfilter.h>
#include <libavfilter/buffersink.h>
#include <libavfilter/buffersrc.h>
}

#define LOG_TAG "ffmpeg_jni"
#define LOGE(...) \
  ((void)__android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__))
#define LOGD(...) \
  ((void)__android_log_print(ANDROID_LOG_DEBUG, LOG_TAG, __VA_ARGS__))

#define LIBRARY_FUNC(RETURN_TYPE, NAME, ...)                               \
  extern "C" {                                                             \
  JNIEXPORT RETURN_TYPE                                                    \
  Java_androidx_media3_decoder_ffmpeg_FfmpegLibrary_##NAME(JNIEnv* env,    \
                                                           jobject thiz,   \
                                                           ##__VA_ARGS__); \
  }                                                                        \
  JNIEXPORT RETURN_TYPE                                                    \
  Java_androidx_media3_decoder_ffmpeg_FfmpegLibrary_##NAME(                \
      JNIEnv* env, jobject thiz, ##__VA_ARGS__)

#define AUDIO_DECODER_FUNC(RETURN_TYPE, NAME, ...)               \
  extern "C" {                                                   \
  JNIEXPORT RETURN_TYPE                                          \
  Java_androidx_media3_decoder_ffmpeg_FfmpegAudioDecoder_##NAME( \
      JNIEnv* env, jobject thiz, ##__VA_ARGS__);                 \
  }                                                              \
  JNIEXPORT RETURN_TYPE                                          \
  Java_androidx_media3_decoder_ffmpeg_FfmpegAudioDecoder_##NAME( \
      JNIEnv* env, jobject thiz, ##__VA_ARGS__)

#define ERROR_STRING_BUFFER_LENGTH 256

// Output formats corresponding to Android PCM encodings. Downmix-off uses
// 16-bit PCM to keep behavior aligned with the standard Media3 FFmpeg decoder.
static const AVSampleFormat OUTPUT_FORMAT_PCM_16BIT = AV_SAMPLE_FMT_S16;
static const AVSampleFormat OUTPUT_FORMAT_PCM_FLOAT = AV_SAMPLE_FMT_FLT;
// Default center level when no downmix metadata is present (-3 dB).
static const double DEFAULT_CENTER_MIX_LEVEL = M_SQRT1_2;

// LINT.IfChange
static const int AUDIO_DECODER_ERROR_INVALID_DATA = -1;
static const int AUDIO_DECODER_ERROR_OTHER = -2;
// LINT.ThenChange(../java/androidx/media3/decoder/ffmpeg/FfmpegAudioDecoder.java)

struct DecoderContext {
  AVCodecContext* codec_context;
  SwrContext* resample_context;
  // Input sample rate the resampler was configured with.
  int configured_input_sample_rate;
  // V1.6.3: rate of the AC-3 the transcode emits, reported to Java by
  // ffmpegGetSampleRate. Earlier versions wrote it into
  // codec_context->sample_rate instead, but FFmpeg stamps decoded frames with
  // that field, so a 44.1 kHz source was then labelled 48 kHz, never
  // resampled and played ~9% fast (invisible while sources were 48 kHz).
  int transcode_output_sample_rate;
  // Input sample format the resampler was configured with. The upmix graph
  // hands float-planar frames to the resampler whatever the decoder's own
  // format is, so codec_context->sample_fmt cannot be the comparator either.
  AVSampleFormat configured_input_sample_format;
  AVSampleFormat output_sample_format;
  AVChannelLayout input_layout;
  AVChannelLayout output_layout;
  jint requested_output_channel_count;
  char* requested_output_layout_name;
  double center_mix_level;
  bool downmix_normalization_enabled;
  bool has_input_layout;
  bool has_output_layout;
  bool has_center_mix_level;

  // AC3 Encoder fields
  bool transcode_to_ac3;
  AVCodecContext* encoder_context;
  AVAudioFifo* fifo;
  AVFrame* encoder_frame;
  AVPacket* encoder_packet;
  bool encoder_initialized;
  // 5.1 mixer (V1.5): per-channel gain state and last logged gains (so each
  // change shows up once in logcat).
  nuvio_gain::State channel_gain_state[nuvio_gain::kMixerChannels];
  int logged_gains_db[nuvio_gain::kMixerChannels];
  bool gains_logged_once;
  // V1.6 per-speaker test tone: generator state and the channel (+1, 0 = off)
  // currently playing, so starts/stops/switches are logged and faded in once.
  nuvio_tone::State tone_state;
  int tone_channel_plus1;
  // V1.7 subwoofer management: settings of the current decode call and the
  // filter state (bass_manager.h); logged_bass_* (+1 sentinel) log changes.
  int bass_crossover_hz;
  int sub_boost_db;
  int sub_harmonics;
  nuvio_bass::State bass_state;
  int logged_bass_crossover_plus1;
  int logged_sub_boost_plus1;
  int logged_sub_harmonics_plus1;
  // V1.6 stereo -> 5.1 upmix: libavfilter "surround" graph, rebuilt whenever
  // the stereo input format changes and dropped on flush/seek.
  AVFilterGraph* upmix_graph;
  AVFilterContext* upmix_source;
  AVFilterContext* upmix_sink;
  int upmix_sample_rate;
  int upmix_sample_format;
  AVChannelLayout upmix_layout;
  bool has_upmix_layout;
  bool upmix_failed;
  bool upmix_logged;
};

// Order shared with Java/Kotlin: FL, FR, FC, LFE, SL, SR.
static const AVChannel kMixerChannelIds[nuvio_gain::kMixerChannels] = {
    AV_CHAN_FRONT_LEFT, AV_CHAN_FRONT_RIGHT, AV_CHAN_FRONT_CENTER,
    AV_CHAN_LOW_FREQUENCY, AV_CHAN_SIDE_LEFT, AV_CHAN_SIDE_RIGHT};
static const char* const kMixerChannelNames[nuvio_gain::kMixerChannels] = {
    "FL", "FR", "C", "LFE", "SL", "SR"};

static jmethodID growOutputBufferMethod;

/**
 * Returns the AVCodec with the specified name, or NULL if it is not available.
 */
const AVCodec* getCodecByName(JNIEnv* env, jstring codecName);

/**
 * Allocates and opens a new decoder context for the specified codec.
 */
DecoderContext* createContext(JNIEnv* env, const AVCodec* codec,
                              jbyteArray extraData,
                              jint rawSampleRate, jint rawChannelCount,
                              jint outputChannelCount,
                              jstring requestedOutputLayoutName,
                              jboolean outputFloat,
                              jboolean transcodeToAc3);

struct GrowOutputBufferCallback {
  uint8_t* operator()(int requiredSize) const;

  JNIEnv* env;
  jobject thiz;
  jobject decoderOutputBuffer;
};

/**
 * Decodes the packet into the output buffer, returning the number of bytes
 * written, or a negative AUDIO_DECODER_ERROR constant value in the case of an
 * error.
 */
int decodePacket(DecoderContext* decoderContext, AVPacket* packet,
                 uint8_t* outputBuffer, int outputSize,
                 jint userCenterMixLevelDb,
                 jboolean downmixNormalizationEnabled,
                 const int* channelGainsDb,
                 int testToneChannel,
                 bool stereoUpmix,
                 GrowOutputBufferCallback growBuffer);

/**
 * Configures or recreates the resampler for the current frame.
 */
int configureResampler(DecoderContext* decoderContext, AVFrame* frame,
                       jint userCenterMixLevelDb,
                       jboolean downmixNormalizationEnabled);

/**
 * Transforms ffmpeg AVERROR into a negative AUDIO_DECODER_ERROR constant value.
 */
int transformError(int errorNumber);

/**
 * Outputs a log message describing the avcodec error number.
 */
void logError(const char* functionName, int errorNumber);

/**
 * Releases the specified decoder context.
 */
void releaseContext(DecoderContext* decoderContext);

void clearResampler(DecoderContext* decoderContext);

/** Frees the stereo upmix graph (buffered samples are dropped: flush/seek). */
void clearUpmix(DecoderContext* decoderContext);

// V1.6.1: the AC-3 stream always goes out at 48 kHz. 32/44.1 kHz are legal
// AC-3 rates, but the TCL TV sends them through a slow internal path (seen on
// the stereo upmix: 44.1 kHz AC-3 on the compress-offload output played about
// 800 ms late, while 48 kHz AC-3 from 5.1 sources stays in sync). Every film
// soundtrack and every HDMI/ARC/optical sink handles 48 kHz AC-3; anything
// else is resampled to it before encoding.
static int ac3TargetSampleRate(int /* inputRate */) {
  return 48000;
}

bool copyChannelLayout(const AVChannelLayout* source, AVChannelLayout* destination);

bool channelLayoutsEqual(const AVChannelLayout* left, const AVChannelLayout* right);

bool getInputChannelLayout(AVCodecContext* codecContext, AVFrame* frame,
                           AVChannelLayout* inputLayout);

bool getOutputChannelLayout(DecoderContext* decoderContext,
                            const AVChannelLayout* inputLayout,
                            AVChannelLayout* outputLayout);

bool applyRequestedOutputLayout(DecoderContext* decoderContext,
                                AVChannelLayout* outputLayout);

double getAdjustedCenterMixLevel(AVFrame* frame, jint userCenterMixLevelDb,
                                 bool isDownmixActive);

jint JNI_OnLoad(JavaVM* vm, void* reserved) {
  JNIEnv* env;
  if (vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6) != JNI_OK) {
    LOGE("JNI_OnLoad: GetEnv failed");
    return -1;
  }
  jclass clazz =
      env->FindClass("androidx/media3/decoder/ffmpeg/FfmpegAudioDecoder");
  if (!clazz) {
    LOGE("JNI_OnLoad: FindClass failed");
    return -1;
  }
  growOutputBufferMethod =
      env->GetMethodID(clazz, "growOutputBuffer",
                       "(Landroidx/media3/decoder/"
                       "SimpleDecoderOutputBuffer;I)Ljava/nio/ByteBuffer;");
  if (!growOutputBufferMethod) {
    LOGE("JNI_OnLoad: GetMethodID failed");
    return -1;
  }
  return JNI_VERSION_1_6;
}

LIBRARY_FUNC(jstring, ffmpegGetVersion) {
  return env->NewStringUTF(LIBAVCODEC_IDENT);
}

LIBRARY_FUNC(jint, ffmpegGetInputBufferPaddingSize) {
  return (jint)AV_INPUT_BUFFER_PADDING_SIZE;
}

LIBRARY_FUNC(jboolean, ffmpegHasDecoder, jstring codecName) {
  return getCodecByName(env, codecName) != NULL;
}

AUDIO_DECODER_FUNC(jlong, ffmpegInitialize, jstring codecName,
                   jbyteArray extraData,
                   jint rawSampleRate, jint rawChannelCount,
                   jint outputChannelCount,
                   jstring requestedOutputLayoutName,
                   jboolean outputFloat,
                   jboolean transcodeToAc3) {
  const AVCodec* codec = getCodecByName(env, codecName);
  if (!codec) {
    LOGE("Codec not found.");
    return 0L;
  }
  return (jlong)createContext(env, codec, extraData, rawSampleRate,
                              rawChannelCount, outputChannelCount,
                              requestedOutputLayoutName, outputFloat,
                              transcodeToAc3);
}

AUDIO_DECODER_FUNC(jint, ffmpegDecode, jlong context, jobject inputData,
                   jint inputSize, jobject decoderOutputBuffer,
                   jobject outputData, jint outputSize,
                   jint userCenterMixLevelDb,
                   jboolean downmixNormalizationEnabled,
                   jintArray channelGainsDb,
                   jint testToneChannel,
                   jboolean stereoUpmix,
                   jint bassCrossoverHz,
                   jint subBoostDb,
                   jint subHarmonics) {
  if (!context) {
    LOGE("Context must be non-NULL.");
    return -1;
  }
  if (!inputData || !decoderOutputBuffer || !outputData) {
    LOGE("Input and output buffers must be non-NULL.");
    return -1;
  }
  if (inputSize < 0) {
    LOGE("Invalid input buffer size: %d.", inputSize);
    return -1;
  }
  if (outputSize < 0) {
    LOGE("Invalid output buffer length: %d", outputSize);
    return -1;
  }
  uint8_t* inputBuffer = (uint8_t*)env->GetDirectBufferAddress(inputData);
  uint8_t* outputBuffer = (uint8_t*)env->GetDirectBufferAddress(outputData);
  AVPacket* packet = av_packet_alloc();
  if (!packet) {
    LOGE("Failed to allocate packet.");
    return -1;
  }
  packet->data = inputBuffer;
  packet->size = inputSize;
  // Mixer gains (FL, FR, FC, LFE, SL, SR). Missing/short array = all 0 dB.
  int gains[nuvio_gain::kMixerChannels] = {0, 0, 0, 0, 0, 0};
  if (channelGainsDb &&
      env->GetArrayLength(channelGainsDb) >= nuvio_gain::kMixerChannels) {
    jint values[nuvio_gain::kMixerChannels];
    env->GetIntArrayRegion(channelGainsDb, 0, nuvio_gain::kMixerChannels, values);
    for (int i = 0; i < nuvio_gain::kMixerChannels; ++i) {
      gains[i] = nuvio_gain::clampDb(values[i]);
    }
  }
  ((DecoderContext*)context)->bass_crossover_hz = nuvio_bass::clampCrossover(bassCrossoverHz);
  ((DecoderContext*)context)->sub_boost_db = nuvio_bass::clampBoost(subBoostDb);
  ((DecoderContext*)context)->sub_harmonics = nuvio_bass::clampHarmonics(subHarmonics);
  const int ret =
      decodePacket((DecoderContext*)context, packet, outputBuffer, outputSize,
                   userCenterMixLevelDb,
                   downmixNormalizationEnabled,
                   gains,
                   testToneChannel >= 0 && testToneChannel < nuvio_gain::kMixerChannels
                       ? (int)testToneChannel : -1,
                   stereoUpmix == JNI_TRUE,
                   GrowOutputBufferCallback{env, thiz, decoderOutputBuffer});
  av_packet_free(&packet);
  return ret;
}

uint8_t* GrowOutputBufferCallback::operator()(int requiredSize) const {
  jobject newOutputData = env->CallObjectMethod(
      thiz, growOutputBufferMethod, decoderOutputBuffer, requiredSize);
  if (env->ExceptionCheck()) {
    LOGE("growOutputBuffer() failed");
    env->ExceptionDescribe();
    return nullptr;
  }
  return static_cast<uint8_t*>(env->GetDirectBufferAddress(newOutputData));
}

AUDIO_DECODER_FUNC(jint, ffmpegGetChannelCount, jlong context) {
  if (!context) {
    LOGE("Context must be non-NULL.");
    return -1;
  }
  DecoderContext* decoderContext = (DecoderContext*)context;
  if (decoderContext->has_output_layout) {
    return decoderContext->output_layout.nb_channels;
  }
  if (decoderContext->requested_output_channel_count > 0) {
    return decoderContext->requested_output_channel_count;
  }
  return decoderContext->codec_context->ch_layout.nb_channels;
}

AUDIO_DECODER_FUNC(jint, ffmpegGetSampleRate, jlong context) {
  if (!context) {
    LOGE("Context must be non-NULL.");
    return -1;
  }
  DecoderContext* decoderContext = (DecoderContext*)context;
  if (decoderContext->transcode_to_ac3 && decoderContext->transcode_output_sample_rate > 0) {
    return decoderContext->transcode_output_sample_rate;
  }
  return decoderContext->codec_context->sample_rate;
}

AUDIO_DECODER_FUNC(jlong, ffmpegReset, jlong jContext, jbyteArray extraData) {
  DecoderContext* decoderContext = (DecoderContext*)jContext;
  if (!decoderContext || !decoderContext->codec_context) {
    LOGE("Tried to reset without a context.");
    return 0L;
  }

  AVCodecContext* codecContext = decoderContext->codec_context;
  AVCodecID codecId = codecContext->codec_id;
  if (codecId == AV_CODEC_ID_TRUEHD) {
    jint outputChannelCount = decoderContext->requested_output_channel_count;
    jboolean outputFloat =
        decoderContext->output_sample_format == OUTPUT_FORMAT_PCM_FLOAT;
    jboolean transcodeToAc3 = decoderContext->transcode_to_ac3;
    jstring requestedOutputLayoutName = NULL;
    if (decoderContext->requested_output_layout_name) {
      requestedOutputLayoutName =
          env->NewStringUTF(decoderContext->requested_output_layout_name);
    }
    releaseContext(decoderContext);
    const AVCodec* codec = avcodec_find_decoder(codecId);
    if (!codec) {
      LOGE("Unexpected error finding codec %d.", codecId);
      return 0L;
    }
    jlong context = (jlong)createContext(env, codec, extraData,
                                         /* rawSampleRate= */ -1,
                                         /* rawChannelCount= */ -1,
                                         outputChannelCount,
                                         requestedOutputLayoutName,
                                         outputFloat,
                                         transcodeToAc3);
    if (requestedOutputLayoutName) {
      env->DeleteLocalRef(requestedOutputLayoutName);
    }
    return context;
  }

  avcodec_flush_buffers(codecContext);
  clearUpmix(decoderContext);
  clearResampler(decoderContext);
  return (jlong)decoderContext;
}

AUDIO_DECODER_FUNC(void, ffmpegRelease, jlong context) {
  if (context) {
    releaseContext((DecoderContext*)context);
  }
}

const AVCodec* getCodecByName(JNIEnv* env, jstring codecName) {
  if (!codecName) {
    return NULL;
  }
  const char* codecNameChars = env->GetStringUTFChars(codecName, NULL);
  const AVCodec* codec = avcodec_find_decoder_by_name(codecNameChars);
  env->ReleaseStringUTFChars(codecName, codecNameChars);
  return codec;
}

DecoderContext* createContext(JNIEnv* env, const AVCodec* codec,
                              jbyteArray extraData,
                              jint rawSampleRate, jint rawChannelCount,
                              jint outputChannelCount,
                              jstring requestedOutputLayoutName,
                              jboolean outputFloat,
                              jboolean transcodeToAc3) {
  DecoderContext* decoderContext =
      static_cast<DecoderContext*>(calloc(1, sizeof(DecoderContext)));
  if (!decoderContext) {
    LOGE("Failed to allocate decoder context.");
    return NULL;
  }
  decoderContext->transcode_to_ac3 = transcodeToAc3;

  AVCodecContext* codecContext = avcodec_alloc_context3(codec);
  if (!codecContext) {
    LOGE("Failed to allocate codec context.");
    free(decoderContext);
    return NULL;
  }

  decoderContext->codec_context = codecContext;
  decoderContext->output_sample_format =
      outputFloat ? OUTPUT_FORMAT_PCM_FLOAT : OUTPUT_FORMAT_PCM_16BIT;
  decoderContext->requested_output_channel_count = outputChannelCount;
  if (requestedOutputLayoutName) {
    const char* outputLayoutNameChars =
        env->GetStringUTFChars(requestedOutputLayoutName, NULL);
    if (outputLayoutNameChars) {
      decoderContext->requested_output_layout_name = strdup(outputLayoutNameChars);
      env->ReleaseStringUTFChars(requestedOutputLayoutName, outputLayoutNameChars);
    }
  }
  if (extraData) {
    jsize size = env->GetArrayLength(extraData);
    codecContext->extradata_size = size;
    codecContext->extradata =
        (uint8_t*)av_malloc(size + AV_INPUT_BUFFER_PADDING_SIZE);
    if (!codecContext->extradata) {
      LOGE("Failed to allocate extradata.");
      releaseContext(decoderContext);
      return NULL;
    }
    env->GetByteArrayRegion(extraData, 0, size, (jbyte*)codecContext->extradata);
  }
  if (codecContext->codec_id == AV_CODEC_ID_PCM_MULAW ||
      codecContext->codec_id == AV_CODEC_ID_PCM_ALAW) {
    codecContext->sample_rate = rawSampleRate;
    av_channel_layout_default(&codecContext->ch_layout, rawChannelCount);
  }
  codecContext->err_recognition = AV_EF_IGNORE_ERR;
  // Preserve source dynamics when decoding Dolby audio for AC-3 transcoding.
  // FFmpeg defaults drc_scale to 1, applying stream DRC across channels.
  if (transcodeToAc3 &&
      (codecContext->codec_id == AV_CODEC_ID_AC3 ||
       codecContext->codec_id == AV_CODEC_ID_EAC3)) {
    const int drcResult = av_opt_set_double(
        codecContext->priv_data, "drc_scale", 0.0, 0);
    if (drcResult < 0) {
      logError("Disable AC3/EAC3 DRC", drcResult);
      releaseContext(decoderContext);
      return NULL;
    }
    LOGD("CENTER_TEST_V1_1: AC3/EAC3 decoder DRC disabled");
    // V1.4: apply the source dialnorm to the decoded PCM. FFmpeg leaves it
    // unapplied by default (target_level=0) while the AC-3 encoder writes
    // dialnorm -31 (no attenuation downstream), so without this the transcode
    // path played 4-7 dB louder than passthrough of the same track and spent
    // that headroom before the centre gain. -31 reproduces exactly what the
    // soundbar does in passthrough. Non-fatal: only the float decoder has it.
    const int levelResult = av_opt_set_int(
        codecContext->priv_data, "target_level", -31, 0);
    if (levelResult < 0) {
      logError("Set AC3/EAC3 target_level", levelResult);
    } else {
      LOGD("CENTER_TEST_V1_4: AC3/EAC3 dialnorm applied before transcode (target_level=-31)");
    }
  }
  int result = avcodec_open2(codecContext, codec, NULL);
  if (result < 0) {
    logError("avcodec_open2", result);
    releaseContext(decoderContext);
    return NULL;
  }
  return decoderContext;
}

// Output cursor shared by every frame a packet produces (the transcode path
// may emit several encoded AC-3 frames, and the upmix graph several frames).
struct OutputCursor {
  uint8_t* buffer;   // next write position
  int size;          // capacity of the whole output buffer
  int written;       // bytes written so far
};

void clearUpmix(DecoderContext* decoderContext) {
  if (!decoderContext) {
    return;
  }
  if (decoderContext->upmix_graph) {
    avfilter_graph_free(&decoderContext->upmix_graph);
  }
  decoderContext->upmix_source = NULL;
  decoderContext->upmix_sink = NULL;
  decoderContext->upmix_sample_rate = 0;
  decoderContext->upmix_sample_format = -1;
  if (decoderContext->has_upmix_layout) {
    av_channel_layout_uninit(&decoderContext->upmix_layout);
    decoderContext->has_upmix_layout = false;
  }
}

// V1.6: builds (or keeps) abuffer -> surround -> abuffersink for this stereo
// input. "surround" separates what is common to both sides (mostly voices)
// into the centre and the ambience into the surrounds in the frequency
// domain, and derives the LFE from the low end. win_size 2048 keeps its
// algorithmic delay near 21 ms at 48 kHz (default 4096 = ~43 ms) so lip sync
// stays inside what people can notice.
static int configureUpmix(DecoderContext* decoderContext, const AVFrame* frame) {
  const int sampleRate = frame->sample_rate > 0
      ? frame->sample_rate : decoderContext->codec_context->sample_rate;
  if (decoderContext->upmix_graph &&
      decoderContext->upmix_sample_rate == sampleRate &&
      decoderContext->upmix_sample_format == frame->format &&
      decoderContext->has_upmix_layout &&
      channelLayoutsEqual(&decoderContext->upmix_layout, &frame->ch_layout)) {
    return 0;
  }
  clearUpmix(decoderContext);
  const AVFilter* abuffer = avfilter_get_by_name("abuffer");
  const AVFilter* surround = avfilter_get_by_name("surround");
  const AVFilter* abuffersink = avfilter_get_by_name("abuffersink");
  const char* sampleFormatName = av_get_sample_fmt_name((AVSampleFormat)frame->format);
  if (!abuffer || !surround || !abuffersink || !sampleFormatName || sampleRate <= 0) {
    LOGE("CENTER_TEST_V1_6: upmix unavailable (filters missing or bad input format)");
    return AVERROR(ENOSYS);
  }
  AVFilterGraph* graph = avfilter_graph_alloc();
  if (!graph) {
    return AVERROR(ENOMEM);
  }
  graph->nb_threads = 1;
  char layoutName[64];
  if (av_channel_layout_describe(&frame->ch_layout, layoutName, sizeof(layoutName)) < 0) {
    avfilter_graph_free(&graph);
    return AVERROR(EINVAL);
  }
  char sourceArgs[256];
  snprintf(sourceArgs, sizeof(sourceArgs),
           "time_base=1/%d:sample_rate=%d:sample_fmt=%s:channel_layout=%s",
           sampleRate, sampleRate, sampleFormatName, layoutName);
  AVFilterContext* source = NULL;
  AVFilterContext* upmix = NULL;
  AVFilterContext* sink = NULL;
  int result = avfilter_graph_create_filter(&source, abuffer, "in", sourceArgs, NULL, graph);
  if (result >= 0) {
    result = avfilter_graph_create_filter(
        &upmix, surround, "upmix", "chl_out=5.1(side):chl_in=stereo:win_size=2048", NULL, graph);
  }
  if (result >= 0) {
    result = avfilter_graph_create_filter(&sink, abuffersink, "out", NULL, NULL, graph);
  }
  if (result >= 0) result = avfilter_link(source, 0, upmix, 0);
  if (result >= 0) result = avfilter_link(upmix, 0, sink, 0);
  if (result >= 0) result = avfilter_graph_config(graph, NULL);
  if (result < 0) {
    logError("upmix graph", result);
    avfilter_graph_free(&graph);
    return result;
  }
  decoderContext->upmix_graph = graph;
  decoderContext->upmix_source = source;
  decoderContext->upmix_sink = sink;
  decoderContext->upmix_sample_rate = sampleRate;
  decoderContext->upmix_sample_format = frame->format;
  decoderContext->has_upmix_layout =
      copyChannelLayout(&frame->ch_layout, &decoderContext->upmix_layout);
  if (!decoderContext->upmix_logged) {
    LOGD("CENTER_TEST_V1_6: stereo upmix to 5.1 active (surround, %d Hz, %s)",
         sampleRate, sampleFormatName);
    decoderContext->upmix_logged = true;
  }
  return 0;
}

// Resamples one decoded (or upmixed) frame to 5.1 float, applies the test
// tone and the mixer, and encodes whatever full AC-3 frames are ready.
// Takes ownership of `frame`.
static int transcodeFrame(DecoderContext* decoderContext, AVFrame* frame,
                          jboolean downmixNormalizationEnabled,
                          const int* channelGainsDb, int testToneChannel,
                          OutputCursor* out, GrowOutputBufferCallback& growBuffer) {
  AVCodecContext* codecContext = decoderContext->codec_context;
  int result = configureResampler(decoderContext, frame, 0, downmixNormalizationEnabled);
  if (result < 0) {
    av_frame_free(&frame);
    return transformError(result);
  }
  const int sampleRate =
      frame->sample_rate > 0 ? frame->sample_rate : codecContext->sample_rate;

  int outSamples = swr_get_out_samples(decoderContext->resample_context, frame->nb_samples);
  int nb_channels = decoderContext->output_layout.nb_channels;
  uint8_t** converted_data = (uint8_t**)calloc(nb_channels, sizeof(uint8_t*));
  if (!converted_data) {
    av_frame_free(&frame);
    return AUDIO_DECODER_ERROR_OTHER;
  }
  for (int i = 0; i < nb_channels; i++) {
    converted_data[i] = (uint8_t*)malloc((outSamples > 0 ? outSamples : 1) * sizeof(float));
    if (!converted_data[i]) {
      for (int j = 0; j < i; ++j) free(converted_data[j]);
      free(converted_data);
      av_frame_free(&frame);
      return AUDIO_DECODER_ERROR_OTHER;
    }
  }

  int convertedSamples =
      swr_convert(decoderContext->resample_context, converted_data, outSamples,
                  (const uint8_t**)frame->data, frame->nb_samples);
  av_frame_free(&frame);

  if (convertedSamples < 0) {
    logError("swr_convert", convertedSamples);
    for (int i = 0; i < nb_channels; i++) {
      free(converted_data[i]);
    }
    free(converted_data);
    return AUDIO_DECODER_ERROR_INVALID_DATA;
  }

  const int encoderRate = decoderContext->encoder_context->sample_rate;

  // V1.6 test tone: pink noise on one speaker, silence on the others. The
  // mixer gains below still apply, so the user hears their own setting.
  if (testToneChannel >= 0 && testToneChannel < nuvio_gain::kMixerChannels) {
    if (decoderContext->tone_channel_plus1 != testToneChannel + 1) {
      nuvio_tone::restart(&decoderContext->tone_state);
      decoderContext->tone_channel_plus1 = testToneChannel + 1;
      LOGD("CENTER_TEST_V1_6: test tone on %s", kMixerChannelNames[testToneChannel]);
    }
    for (int i = 0; i < nb_channels; i++) {
      memset(converted_data[i], 0, convertedSamples * sizeof(float));
    }
    const int index = av_channel_layout_index_from_channel(
        &decoderContext->output_layout, kMixerChannelIds[testToneChannel]);
    if (index >= 0 && index < nb_channels) {
      nuvio_tone::fillPink(reinterpret_cast<float*>(converted_data[index]), convertedSamples,
                           encoderRate, &decoderContext->tone_state);
    }
  } else if (decoderContext->tone_channel_plus1 != 0) {
    LOGD("CENTER_TEST_V1_6: test tone off");
    decoderContext->tone_channel_plus1 = 0;
  }

  // V1.7 subwoofer management, before the mixer so the Subwoofer gain also
  // scales the redirected bass. Skipped while a test tone plays (the tone must
  // stay on the one speaker being identified).
  nuvio_bass::configure(&decoderContext->bass_state, decoderContext->bass_crossover_hz,
                        decoderContext->sub_boost_db, decoderContext->sub_harmonics, encoderRate);
  if (decoderContext->logged_bass_crossover_plus1 != decoderContext->bass_state.crossoverHz + 1 ||
      decoderContext->logged_sub_boost_plus1 != decoderContext->bass_state.boostDb + 1 ||
      decoderContext->logged_sub_harmonics_plus1 != decoderContext->bass_state.harmonics + 1) {
    LOGD("CENTER_TEST_V1_7: subwoofer redirect %d Hz, sub-bass boost %+d dB, harmonics level %d",
         decoderContext->bass_state.crossoverHz, decoderContext->bass_state.boostDb,
         decoderContext->bass_state.harmonics);
    decoderContext->logged_bass_crossover_plus1 = decoderContext->bass_state.crossoverHz + 1;
    decoderContext->logged_sub_boost_plus1 = decoderContext->bass_state.boostDb + 1;
    decoderContext->logged_sub_harmonics_plus1 = decoderContext->bass_state.harmonics + 1;
  }
  if (testToneChannel < 0 && nuvio_bass::active(&decoderContext->bass_state)) {
    static const AVChannel kMainIds[nuvio_bass::kMains] = {
        AV_CHAN_FRONT_LEFT, AV_CHAN_FRONT_RIGHT, AV_CHAN_FRONT_CENTER,
        AV_CHAN_SIDE_LEFT, AV_CHAN_SIDE_RIGHT};
    float* mains[nuvio_bass::kMains];
    for (int m = 0; m < nuvio_bass::kMains; ++m) {
      const int index = av_channel_layout_index_from_channel(
          &decoderContext->output_layout, kMainIds[m]);
      mains[m] = index >= 0 && index < nb_channels
          ? reinterpret_cast<float*>(converted_data[index]) : nullptr;
    }
    const int lfeIndex = av_channel_layout_index_from_channel(
        &decoderContext->output_layout, AV_CHAN_LOW_FREQUENCY);
    float* lfe = lfeIndex >= 0 && lfeIndex < nb_channels
        ? reinterpret_cast<float*>(converted_data[lfeIndex]) : nullptr;
    nuvio_bass::process(&decoderContext->bass_state, mains, lfe, convertedSamples);
  }

  // 5.1 mixer: each speaker is found by layout, never by a fixed index.
  // Channels absent from the source are silent, so their gain is moot.
  for (int k = 0; k < nuvio_gain::kMixerChannels; ++k) {
    const int index = av_channel_layout_index_from_channel(
        &decoderContext->output_layout, kMixerChannelIds[k]);
    if (index < 0 || index >= nb_channels) continue;
    nuvio_gain::process(
        reinterpret_cast<float*>(converted_data[index]), convertedSamples,
        channelGainsDb[k], encoderRate, &decoderContext->channel_gain_state[k]);
  }
  bool gainsChanged = !decoderContext->gains_logged_once;
  for (int k = 0; k < nuvio_gain::kMixerChannels; ++k) {
    if (decoderContext->logged_gains_db[k] != channelGainsDb[k]) gainsChanged = true;
  }
  if (gainsChanged) {
    LOGD("CENTER_TEST_V1_7: mixer FL%+d FR%+d C%+d LFE%+d SL%+d SR%+d dB, AC3 5.1, no limiter",
         channelGainsDb[0], channelGainsDb[1], channelGainsDb[2],
         channelGainsDb[3], channelGainsDb[4], channelGainsDb[5]);
    for (int k = 0; k < nuvio_gain::kMixerChannels; ++k) {
      decoderContext->logged_gains_db[k] = channelGainsDb[k];
    }
    decoderContext->gains_logged_once = true;
  }
  int fifoWritten = av_audio_fifo_write(decoderContext->fifo, (void**)converted_data, convertedSamples);

  for (int i = 0; i < nb_channels; i++) {
    free(converted_data[i]);
  }
  free(converted_data);

  if (fifoWritten != convertedSamples) {
    LOGE("AC3 FIFO write failed or was incomplete.");
    return AUDIO_DECODER_ERROR_OTHER;
  }

  while (av_audio_fifo_size(decoderContext->fifo) >= decoderContext->encoder_context->frame_size) {
    if (av_frame_make_writable(decoderContext->encoder_frame) < 0) {
      return AUDIO_DECODER_ERROR_OTHER;
    }
    av_audio_fifo_read(decoderContext->fifo, (void**)decoderContext->encoder_frame->data,
                        decoderContext->encoder_context->frame_size);

    int ret = avcodec_send_frame(decoderContext->encoder_context, decoderContext->encoder_frame);
    if (ret < 0) {
      logError("avcodec_send_frame", ret);
      return AUDIO_DECODER_ERROR_OTHER;
    }

    while (true) {
      ret = avcodec_receive_packet(decoderContext->encoder_context, decoderContext->encoder_packet);
      if (ret == AVERROR(EAGAIN) || ret == AVERROR_EOF) {
        break;
      } else if (ret < 0) {
        logError("avcodec_receive_packet", ret);
        return AUDIO_DECODER_ERROR_OTHER;
      }

      int packetSize = decoderContext->encoder_packet->size;
      if (out->written + packetSize > out->size) {
        out->size = out->written + packetSize;
        uint8_t* newBase = growBuffer(out->size);
        if (!newBase) {
          LOGE("Failed to grow output buffer during encoding.");
          av_packet_unref(decoderContext->encoder_packet);
          return AUDIO_DECODER_ERROR_OTHER;
        }
        out->buffer = newBase + out->written;
      }

      memcpy(out->buffer, decoderContext->encoder_packet->data, packetSize);
      out->buffer += packetSize;
      out->written += packetSize;

      av_packet_unref(decoderContext->encoder_packet);
    }
  }
  // Report the encoder's output rate (may differ from the source rate) through
  // ffmpegGetSampleRate, never through codec_context (see the field comment).
  decoderContext->transcode_output_sample_rate = decoderContext->encoder_context != NULL
      ? decoderContext->encoder_context->sample_rate
      : sampleRate;
  return 0;
}

// Pushes a stereo frame through the upmix graph and transcodes every 5.1
// frame that comes out (zero while the filter fills its first window).
// Takes ownership of `frame`. Returns 1 if the graph is unusable, leaving
// `frame` untouched so the caller can transcode it directly.
static int upmixAndTranscode(DecoderContext* decoderContext, AVFrame* frame,
                             jboolean downmixNormalizationEnabled,
                             const int* channelGainsDb, int testToneChannel,
                             OutputCursor* out, GrowOutputBufferCallback& growBuffer) {
  if (decoderContext->upmix_failed || configureUpmix(decoderContext, frame) < 0) {
    decoderContext->upmix_failed = true;
    return 1;
  }
  frame->pts = AV_NOPTS_VALUE;
  int result = av_buffersrc_add_frame_flags(decoderContext->upmix_source, frame, 0);
  av_frame_free(&frame);
  if (result < 0) {
    logError("av_buffersrc_add_frame_flags", result);
    clearUpmix(decoderContext);
    return AUDIO_DECODER_ERROR_INVALID_DATA;
  }
  while (true) {
    AVFrame* upmixed = av_frame_alloc();
    if (!upmixed) {
      return AUDIO_DECODER_ERROR_OTHER;
    }
    result = av_buffersink_get_frame(decoderContext->upmix_sink, upmixed);
    if (result == AVERROR(EAGAIN) || result == AVERROR_EOF) {
      av_frame_free(&upmixed);
      return 0;
    }
    if (result < 0) {
      av_frame_free(&upmixed);
      logError("av_buffersink_get_frame", result);
      clearUpmix(decoderContext);
      return AUDIO_DECODER_ERROR_INVALID_DATA;
    }
    // V1.6.1: frames leaving the graph may carry no sample rate (seen on the TV:
    // 44.1 kHz audio was then taken for 48 kHz and played ~9% fast, pitched up).
    // The graph never changes the rate, so the source rate is the right one.
    if (upmixed->sample_rate <= 0) {
      upmixed->sample_rate = decoderContext->upmix_sample_rate;
    }
    if (upmixed->ch_layout.nb_channels <= 0) {
      av_channel_layout_from_mask(&upmixed->ch_layout, AV_CH_LAYOUT_5POINT1);
    }
    result = transcodeFrame(decoderContext, upmixed, downmixNormalizationEnabled,
                            channelGainsDb, testToneChannel,
                            out, growBuffer);
    if (result < 0) {
      return result;
    }
  }
}

int decodePacket(DecoderContext* decoderContext, AVPacket* packet,
                 uint8_t* outputBuffer, int outputSize,
                 jint userCenterMixLevelDb,
                 jboolean downmixNormalizationEnabled,
                 const int* channelGainsDb,
                 int testToneChannel,
                 bool stereoUpmix,
                 GrowOutputBufferCallback growBuffer) {
  AVCodecContext* codecContext = decoderContext->codec_context;
  int result = avcodec_send_packet(codecContext, packet);
  if (result) {
    logError("avcodec_send_packet", result);
    return transformError(result);
  }

  OutputCursor out = {outputBuffer, outputSize, 0};
  while (true) {
    AVFrame* frame = av_frame_alloc();
    if (!frame) {
      LOGE("Failed to allocate output frame.");
      return AUDIO_DECODER_ERROR_INVALID_DATA;
    }
    result = avcodec_receive_frame(codecContext, frame);
    if (result) {
      av_frame_free(&frame);
      if (result == AVERROR(EAGAIN)) {
        break;
      }
      logError("avcodec_receive_frame", result);
      return transformError(result);
    }

    if (decoderContext->transcode_to_ac3) {
      if (stereoUpmix && frame->ch_layout.nb_channels == 2) {
        result = upmixAndTranscode(decoderContext, frame, downmixNormalizationEnabled,
                                   channelGainsDb, testToneChannel,
                                   &out, growBuffer);
        if (result < 0) {
          return result;
        }
        if (result == 0) {
          continue;
        }
        // result == 1: no upmix available; fall through with the stereo frame
        // (front left/right only, as before V1.6).
      }
      result = transcodeFrame(decoderContext, frame, downmixNormalizationEnabled,
                              channelGainsDb, testToneChannel,
                              &out, growBuffer);
      if (result < 0) {
        return result;
      }
      continue;
    }

    result =
        configureResampler(decoderContext, frame, userCenterMixLevelDb,
                           downmixNormalizationEnabled);
    if (result < 0) {
      av_frame_free(&frame);
      return transformError(result);
    }

    int sampleRate =
        frame->sample_rate > 0 ? frame->sample_rate : codecContext->sample_rate;
    int outputChannelCount = decoderContext->output_layout.nb_channels;
    int outSampleSize =
        av_get_bytes_per_sample(decoderContext->output_sample_format);
    int outSamples =
        swr_get_out_samples(decoderContext->resample_context, frame->nb_samples);
    int bufferOutSize = outSampleSize * outputChannelCount * outSamples;
    if (out.written + bufferOutSize > out.size) {
      LOGD(
          "Output buffer size (%d) too small for output data (%d), "
          "reallocating buffer.",
          out.size, out.written + bufferOutSize);
      out.size = out.written + bufferOutSize;
      uint8_t* newBase = growBuffer(out.size);
      if (!newBase) {
        LOGE("Failed to reallocate output buffer.");
        av_frame_free(&frame);
        return AUDIO_DECODER_ERROR_OTHER;
      }
      out.buffer = newBase + out.written;
    }

    int convertedSamples =
        swr_convert(decoderContext->resample_context, &out.buffer, outSamples,
                    (const uint8_t**)frame->data, frame->nb_samples);
    av_frame_free(&frame);
    if (convertedSamples < 0) {
      logError("swr_convert", convertedSamples);
      return AUDIO_DECODER_ERROR_INVALID_DATA;
    }
    int writtenSize = outSampleSize * outputChannelCount * convertedSamples;
    out.buffer += writtenSize;
    out.written += writtenSize;
    codecContext->sample_rate = sampleRate;
  }
  return out.written;
}

int configureResampler(DecoderContext* decoderContext, AVFrame* frame,
                       jint userCenterMixLevelDb,
                       jboolean downmixNormalizationEnabled) {
  AVCodecContext* codecContext = decoderContext->codec_context;
  AVChannelLayout inputLayout = {};
  if (!getInputChannelLayout(codecContext, frame, &inputLayout)) {
    LOGE("Unable to resolve input channel layout.");
    return AUDIO_DECODER_ERROR_OTHER;
  }

  AVChannelLayout outputLayout = {};
  if (decoderContext->transcode_to_ac3) {
    av_channel_layout_default(&outputLayout, 6);
    decoderContext->output_sample_format = AV_SAMPLE_FMT_FLTP;
  } else {
    if (!getOutputChannelLayout(decoderContext, &inputLayout, &outputLayout)) {
      av_channel_layout_uninit(&inputLayout);
      LOGE("Unable to resolve output channel layout.");
      return AUDIO_DECODER_ERROR_OTHER;
    }
  }

  int inputSampleRate =
      frame->sample_rate > 0 ? frame->sample_rate : codecContext->sample_rate;
  // Audio review F3: resample hi-res sources down to an AC-3-legal rate before
  // encoding. Once the encoder is open its rate is fixed, so later input-rate
  // changes must keep feeding the encoder's rate rather than re-deriving one.
  int outputSampleRate = inputSampleRate;
  if (decoderContext->transcode_to_ac3) {
    outputSampleRate = decoderContext->encoder_initialized
        ? decoderContext->encoder_context->sample_rate
        : ac3TargetSampleRate(inputSampleRate);
  }
  AVSampleFormat inputSampleFormat = (AVSampleFormat)frame->format;
  bool isDownmixActive = outputLayout.nb_channels < inputLayout.nb_channels;
  bool applyNormalization = isDownmixActive && downmixNormalizationEnabled;
  double centerMixLevel =
      getAdjustedCenterMixLevel(frame, userCenterMixLevelDb, isDownmixActive);

  bool needsReconfigure =
      !decoderContext->resample_context ||
      !decoderContext->has_input_layout ||
      !decoderContext->has_output_layout ||
      !channelLayoutsEqual(&decoderContext->input_layout, &inputLayout) ||
      !channelLayoutsEqual(&decoderContext->output_layout, &outputLayout) ||
      decoderContext->configured_input_sample_format != inputSampleFormat ||
      decoderContext->configured_input_sample_rate != inputSampleRate ||
      decoderContext->downmix_normalization_enabled != applyNormalization ||
      (!decoderContext->has_center_mix_level && isDownmixActive) ||
      (decoderContext->has_center_mix_level != isDownmixActive) ||
      (isDownmixActive &&
       fabs(decoderContext->center_mix_level - centerMixLevel) > 0.000001);

  if (!needsReconfigure) {
    av_channel_layout_uninit(&inputLayout);
    av_channel_layout_uninit(&outputLayout);
    return 0;
  }

  clearResampler(decoderContext);

  SwrContext* resampleContext = NULL;
  int result = swr_alloc_set_opts2(&resampleContext, &outputLayout,
                                   decoderContext->output_sample_format,
                                   outputSampleRate, &inputLayout,
                                   inputSampleFormat, inputSampleRate, 0, NULL);
  if (result < 0) {
    logError("swr_alloc_set_opts2", result);
    av_channel_layout_uninit(&inputLayout);
    av_channel_layout_uninit(&outputLayout);
    return result;
  }

  if (isDownmixActive) {
    av_opt_set_double(resampleContext, "center_mix_level", centerMixLevel, 0);
    if ((decoderContext->output_sample_format == AV_SAMPLE_FMT_FLT ||
         decoderContext->output_sample_format == AV_SAMPLE_FMT_FLTP) &&
        (inputSampleFormat == AV_SAMPLE_FMT_FLT ||
         inputSampleFormat == AV_SAMPLE_FMT_FLTP) &&
        applyNormalization) {
      av_opt_set_double(resampleContext, "rematrix_maxval", 1.0, 0);
    }
  }

  result = swr_init(resampleContext);
  if (result < 0) {
    logError("swr_init", result);
    swr_free(&resampleContext);
    av_channel_layout_uninit(&inputLayout);
    av_channel_layout_uninit(&outputLayout);
    return result;
  }

  decoderContext->resample_context = resampleContext;
  decoderContext->configured_input_sample_rate = inputSampleRate;
  decoderContext->configured_input_sample_format = inputSampleFormat;
  if (decoderContext->has_input_layout) {
    av_channel_layout_uninit(&decoderContext->input_layout);
  }
  if (decoderContext->has_output_layout) {
    av_channel_layout_uninit(&decoderContext->output_layout);
  }
  copyChannelLayout(&inputLayout, &decoderContext->input_layout);
  copyChannelLayout(&outputLayout, &decoderContext->output_layout);
  decoderContext->has_input_layout = true;
  decoderContext->has_output_layout = true;
  decoderContext->center_mix_level = centerMixLevel;
  decoderContext->downmix_normalization_enabled = applyNormalization;
  decoderContext->has_center_mix_level = isDownmixActive;

  if (decoderContext->transcode_to_ac3 && !decoderContext->encoder_initialized) {
    const AVCodec* encoder = avcodec_find_encoder(AV_CODEC_ID_AC3);
    if (!encoder) {
      LOGE("AC3 encoder not found. Check FFmpeg build options.");
      av_channel_layout_uninit(&inputLayout);
      av_channel_layout_uninit(&outputLayout);
      return AUDIO_DECODER_ERROR_OTHER;
    }
    AVCodecContext* enc_ctx = avcodec_alloc_context3(encoder);
    if (!enc_ctx) {
      LOGE("Failed to allocate encoder context.");
      av_channel_layout_uninit(&inputLayout);
      av_channel_layout_uninit(&outputLayout);
      return AUDIO_DECODER_ERROR_OTHER;
    }
    enc_ctx->sample_fmt = AV_SAMPLE_FMT_FLTP;
    enc_ctx->sample_rate = outputSampleRate;
    av_channel_layout_copy(&enc_ctx->ch_layout, &outputLayout);
    enc_ctx->bit_rate = 640000;
    
    int ret = avcodec_open2(enc_ctx, encoder, NULL);
    if (ret < 0) {
      logError("avcodec_open2 (encoder)", ret);
      avcodec_free_context(&enc_ctx);
      av_channel_layout_uninit(&inputLayout);
      av_channel_layout_uninit(&outputLayout);
      return AUDIO_DECODER_ERROR_OTHER;
    }
    decoderContext->encoder_context = enc_ctx;
    LOGD("CENTER_TEST_V1_6: AC3 encoder %d Hz (source %d Hz)", enc_ctx->sample_rate, inputSampleRate);

    decoderContext->fifo = av_audio_fifo_alloc(enc_ctx->sample_fmt, enc_ctx->ch_layout.nb_channels, 1);
    if (!decoderContext->fifo) {
      LOGE("Failed to allocate AVAudioFifo.");
      avcodec_free_context(&enc_ctx);
      av_channel_layout_uninit(&inputLayout);
      av_channel_layout_uninit(&outputLayout);
      return AUDIO_DECODER_ERROR_OTHER;
    }

    decoderContext->encoder_frame = av_frame_alloc();
    if (!decoderContext->encoder_frame) {
      LOGE("Failed to allocate encoder frame.");
      av_audio_fifo_free(decoderContext->fifo);
      avcodec_free_context(&enc_ctx);
      av_channel_layout_uninit(&inputLayout);
      av_channel_layout_uninit(&outputLayout);
      return AUDIO_DECODER_ERROR_OTHER;
    }
    decoderContext->encoder_frame->nb_samples = enc_ctx->frame_size;
    decoderContext->encoder_frame->format = enc_ctx->sample_fmt;
    av_channel_layout_copy(&decoderContext->encoder_frame->ch_layout, &enc_ctx->ch_layout);
    ret = av_frame_get_buffer(decoderContext->encoder_frame, 0);
    if (ret < 0) {
      logError("av_frame_get_buffer (encoder)", ret);
      av_frame_free(&decoderContext->encoder_frame);
      av_audio_fifo_free(decoderContext->fifo);
      avcodec_free_context(&enc_ctx);
      av_channel_layout_uninit(&inputLayout);
      av_channel_layout_uninit(&outputLayout);
      return AUDIO_DECODER_ERROR_OTHER;
    }

    decoderContext->encoder_packet = av_packet_alloc();
    if (!decoderContext->encoder_packet) {
      LOGE("Failed to allocate encoder packet.");
      av_frame_free(&decoderContext->encoder_frame);
      av_audio_fifo_free(decoderContext->fifo);
      avcodec_free_context(&enc_ctx);
      av_channel_layout_uninit(&inputLayout);
      av_channel_layout_uninit(&outputLayout);
      return AUDIO_DECODER_ERROR_OTHER;
    }
    decoderContext->encoder_initialized = true;
  }

  av_channel_layout_uninit(&inputLayout);
  av_channel_layout_uninit(&outputLayout);
  return 0;
}

int transformError(int errorNumber) {
  return errorNumber == AVERROR_INVALIDDATA ? AUDIO_DECODER_ERROR_INVALID_DATA
                                            : AUDIO_DECODER_ERROR_OTHER;
}

void logError(const char* functionName, int errorNumber) {
  char* buffer = (char*)malloc(ERROR_STRING_BUFFER_LENGTH * sizeof(char));
  av_strerror(errorNumber, buffer, ERROR_STRING_BUFFER_LENGTH);
  LOGE("Error in %s: %s", functionName, buffer);
  free(buffer);
}

void clearResampler(DecoderContext* decoderContext) {
  if (!decoderContext) {
    return;
  }
  decoderContext->configured_input_sample_rate = 0;
  if (decoderContext->resample_context) {
    swr_free(&decoderContext->resample_context);
  }
  if (decoderContext->has_input_layout) {
    av_channel_layout_uninit(&decoderContext->input_layout);
    decoderContext->has_input_layout = false;
  }
  if (decoderContext->has_output_layout) {
    av_channel_layout_uninit(&decoderContext->output_layout);
    decoderContext->has_output_layout = false;
  }
  decoderContext->downmix_normalization_enabled = false;
  decoderContext->has_center_mix_level = false;
  for (int k = 0; k < nuvio_gain::kMixerChannels; ++k) {
    nuvio_gain::reset(&decoderContext->channel_gain_state[k]);
  }
  nuvio_bass::reset(&decoderContext->bass_state);

  // Free encoder resources on reset to allow reconfiguration with correct parameters
  if (decoderContext->encoder_context) {
    avcodec_free_context(&decoderContext->encoder_context);
    decoderContext->encoder_context = nullptr;
  }
  if (decoderContext->fifo) {
    av_audio_fifo_free(decoderContext->fifo);
    decoderContext->fifo = nullptr;
  }
  if (decoderContext->encoder_frame) {
    av_frame_free(&decoderContext->encoder_frame);
    decoderContext->encoder_frame = nullptr;
  }
  if (decoderContext->encoder_packet) {
    av_packet_free(&decoderContext->encoder_packet);
    decoderContext->encoder_packet = nullptr;
  }
  decoderContext->encoder_initialized = false;
}

void releaseContext(DecoderContext* decoderContext) {
  if (!decoderContext) {
    return;
  }
  clearUpmix(decoderContext);
  clearResampler(decoderContext);
  if (decoderContext->requested_output_layout_name) {
    free(decoderContext->requested_output_layout_name);
    decoderContext->requested_output_layout_name = NULL;
  }
  if (decoderContext->encoder_context) {
    avcodec_free_context(&decoderContext->encoder_context);
  }
  if (decoderContext->fifo) {
    av_audio_fifo_free(decoderContext->fifo);
  }
  if (decoderContext->encoder_frame) {
    av_frame_free(&decoderContext->encoder_frame);
  }
  if (decoderContext->encoder_packet) {
    av_packet_free(&decoderContext->encoder_packet);
  }
  if (decoderContext->codec_context) {
    avcodec_free_context(&decoderContext->codec_context);
  }
  free(decoderContext);
}

bool copyChannelLayout(const AVChannelLayout* source, AVChannelLayout* destination) {
  if (!source || !destination) {
    return false;
  }
  return av_channel_layout_copy(destination, source) >= 0;
}

bool channelLayoutsEqual(const AVChannelLayout* left, const AVChannelLayout* right) {
  if (!left || !right) {
    return false;
  }
  return av_channel_layout_compare(left, right) == 0;
}

bool getInputChannelLayout(AVCodecContext* codecContext, AVFrame* frame,
                           AVChannelLayout* inputLayout) {
  if (frame->ch_layout.nb_channels > 0) {
    return copyChannelLayout(&frame->ch_layout, inputLayout);
  }
  if (codecContext->ch_layout.nb_channels > 0) {
    return copyChannelLayout(&codecContext->ch_layout, inputLayout);
  }
  int channelCount = codecContext->ch_layout.nb_channels;
  if (channelCount <= 0) {
    return false;
  }
  av_channel_layout_default(inputLayout, channelCount);
  return inputLayout->nb_channels == channelCount;
}

bool getOutputChannelLayout(DecoderContext* decoderContext,
                            const AVChannelLayout* inputLayout,
                            AVChannelLayout* outputLayout) {
  if (decoderContext->requested_output_channel_count > 0 &&
      inputLayout->nb_channels >
          decoderContext->requested_output_channel_count) {
    return applyRequestedOutputLayout(decoderContext, outputLayout);
  }
  return copyChannelLayout(inputLayout, outputLayout);
}

bool applyRequestedOutputLayout(DecoderContext* decoderContext,
                                AVChannelLayout* outputLayout) {
  if (!decoderContext || !outputLayout) {
    return false;
  }

  if (decoderContext->requested_output_layout_name &&
      av_channel_layout_from_string(
          outputLayout, decoderContext->requested_output_layout_name) >= 0) {
    return outputLayout->nb_channels ==
        decoderContext->requested_output_channel_count;
  }

  av_channel_layout_default(outputLayout,
                            decoderContext->requested_output_channel_count);
  return outputLayout->nb_channels ==
      decoderContext->requested_output_channel_count;
}

double getAdjustedCenterMixLevel(AVFrame* frame, jint userCenterMixLevelDb,
                                 bool isDownmixActive) {
  if (!isDownmixActive) {
    return DEFAULT_CENTER_MIX_LEVEL;
  }

  double centerMixLevel = DEFAULT_CENTER_MIX_LEVEL;
  AVFrameSideData* sideData =
      av_frame_get_side_data(frame, AV_FRAME_DATA_DOWNMIX_INFO);
  if (sideData && sideData->size >= sizeof(AVDownmixInfo)) {
    AVDownmixInfo* downmixInfo = (AVDownmixInfo*)sideData->data;
    centerMixLevel = downmixInfo->center_mix_level;
  }

  if (centerMixLevel <= 0.0) {
    return centerMixLevel;
  }

  double currentDb = 20.0 * log10(centerMixLevel);
  return pow(10.0, (currentDb + userCenterMixLevelDb) / 20.0);
}
