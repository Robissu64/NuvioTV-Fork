// SPDX-License-Identifier: GPL-3.0-only
#ifndef NUVIO_CHANNEL_GAIN_H
#define NUVIO_CHANNEL_GAIN_H

#include <cmath>

namespace nuvio_gain {
// Per-speaker gain for the 5.1 mixer (-12 to +6 dB per channel).
// V1.7: plain linear gain, by the user's choice: the V1.4-V1.6 safety limiter
// is gone, so a boosted channel is never held back on peaks. Overs above
// 0 dBFS go into the AC-3 encoder as they are (they may distort; the user
// accepts that for full dynamics on the Sony HT-S700RF).
// What stays: gain changes ramp in (no zipper noise on remote-control
// clicks) and non-finite samples are silenced.

constexpr float kRiseDbPerSecond = 10.0f;  // ramp-up speed when the gain rises
constexpr int kMinDb = -12;
constexpr int kMaxDb = 6;

// Mixer channel order shared with Java (FfmpegAudioDecoder) and Kotlin
// (SpeakerMix.toArray): FL, FR, FC, LFE, SL, SR.
constexpr int kMixerChannels = 6;

// Plain data: DecoderContext is calloc'ed, and all-zero is a valid initial
// state (initialized=false makes the first block start at the target gain).
struct State {
  float gain;
  bool initialized;
};

enum Result { kBypassed = 0, kApplied = 1 };

inline int clampDb(int db) {
  return db < kMinDb ? kMinDb : (db > kMaxDb ? kMaxDb : db);
}

inline float dbToGain(int db) {
  return std::pow(10.0f, static_cast<float>(clampDb(db)) / 20.0f);
}

inline void reset(State* state) {
  if (!state) return;
  state->gain = 1.0f;
  state->initialized = false;
}

/**
 * Processes one block of one channel plane in place.
 * `db` is clamped to [kMinDb, kMaxDb].
 * Returns kBypassed when the samples were left untouched.
 */
inline Result process(float* plane, int samples, int db, int sampleRate,
                      State* state) {
  if (!plane || samples <= 0 || !state) return kBypassed;
  if (sampleRate <= 0) sampleRate = 48000;
  const float desired = dbToGain(db);
  const float start = state->initialized ? state->gain : desired;
  state->initialized = true;
  if (start == 1.0f && desired == 1.0f) {
    state->gain = 1.0f;
    return kBypassed;
  }

  float end = desired;
  if (end > start) {
    // Rising: bounded rate so a jump to +6 dB never pops.
    const float seconds = static_cast<float>(samples) / static_cast<float>(sampleRate);
    const float maxRise = std::pow(10.0f, kRiseDbPerSecond * seconds / 20.0f);
    if (end > start * maxRise) end = start * maxRise;
  }
  // Falling (or the bounded rise) ramps over the whole block.
  for (int i = 0; i < samples; ++i) {
    const float gain = start + (end - start) * static_cast<float>(i + 1) / static_cast<float>(samples);
    const float output = plane[i] * gain;
    plane[i] = std::isfinite(output) ? output : 0.0f;
  }
  state->gain = end;
  return kApplied;
}
}  // namespace nuvio_gain
#endif
