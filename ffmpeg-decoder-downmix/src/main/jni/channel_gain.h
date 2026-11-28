// SPDX-License-Identifier: GPL-3.0-only
#ifndef NUVIO_CHANNEL_GAIN_H
#define NUVIO_CHANNEL_GAIN_H

#include <cmath>

namespace nuvio_gain {
// V1.5: per-speaker gain for the 5.1 mixer (-12 to +6 dB per channel).
// Each channel plane is processed independently with
//  - smooth gain changes: a new setting ramps in instead of stepping, so
//    remote-control clicks do not produce zipper noise or clicks;
//  - a zero-latency safety limiter that only ever takes back the boost this
//    code added, and only when the boosted plane would exceed kCeiling.
//    Below that level the gain is exactly linear. It never attenuates below
//    the requested gain, never touches other channels and adds no delay, so
//    every speaker stays in sync with the rest of the mix.
// Attenuation (negative dB) is plain linear gain: it cannot overload.
// Without the limiter, boosted overs went straight into the AC-3 encoder,
// which does not clip in the time domain and turns them into distortion.

constexpr float kCeiling = 0.944f;            // about -0.5 dBFS
constexpr float kReleaseDbPerSecond = 10.0f;  // gain recovery / ramp-up speed
constexpr int kAttackSamples = 48;            // 1 ms at 48 kHz
// The UI offers -12..+6 dB; "Preserve dynamics" (V1.6) shifts the whole mix
// down by its largest boost, so the native floor goes to -24 dB.
constexpr int kMinDb = -24;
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

enum Result { kBypassed = 0, kApplied = 1, kLimited = 2 };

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

  float peak = 0.0f;
  for (int i = 0; i < samples; ++i) {
    const float magnitude = std::fabs(plane[i]);
    if (std::isfinite(magnitude) && magnitude > peak) peak = magnitude;
  }

  // Largest gain that keeps this block under the ceiling, but never below
  // unity: the limiter only takes back boost, it never adds attenuation.
  const bool peakLimited = desired > 1.0f && peak * desired > kCeiling;
  float limit = desired;
  if (peakLimited) {
    limit = kCeiling / peak;
    if (limit < 1.0f) limit = 1.0f;
  }

  float end = limit;
  if (end > start) {
    // Rising (release after a peak, or the user raised the gain): bounded rate.
    const float seconds = static_cast<float>(samples) / static_cast<float>(sampleRate);
    const float maxRise = std::pow(10.0f, kReleaseDbPerSecond * seconds / 20.0f);
    if (end > start * maxRise) end = start * maxRise;
  }
  // Peak attack is fast; a user lowering the gain ramps over the whole block.
  int rampLength = (end < start && peakLimited) ? kAttackSamples : samples;
  if (rampLength > samples) rampLength = samples;

  for (int i = 0; i < samples; ++i) {
    const float gain = i < rampLength
        ? start + (end - start) * static_cast<float>(i + 1) / static_cast<float>(rampLength)
        : end;
    const float input = plane[i];
    float output = input * gain;
    if (!std::isfinite(output)) {
      output = 0.0f;
    } else if (gain > 1.0f) {
      // Only reachable inside the 1 ms attack ramp: cap the added boost,
      // never the original sample.
      float cap = std::fabs(input);
      if (cap < kCeiling) cap = kCeiling;
      if (std::fabs(output) > cap) output = std::copysign(cap, output);
    }
    plane[i] = output;
  }
  state->gain = end;
  return peakLimited ? kLimited : kApplied;
}
}  // namespace nuvio_gain
#endif
