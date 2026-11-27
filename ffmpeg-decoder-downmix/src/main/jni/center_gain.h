// SPDX-License-Identifier: GPL-3.0-only
#ifndef NUVIO_CENTER_GAIN_H
#define NUVIO_CENTER_GAIN_H

#include <cmath>

namespace nuvio_center {
// V1.4: front-centre gain (0 to +6 dB) with
//  - smooth gain changes: a new setting ramps in instead of stepping, so
//    remote-control clicks do not produce zipper noise or clicks;
//  - a zero-latency safety limiter that only ever takes back the boost this
//    code added, and only when the boosted centre would exceed kCeiling.
//    Below that level the gain is exactly linear (same as V1.2). The limiter
//    never attenuates the original signal, never touches other channels and
//    adds no delay, so the centre stays in sync with the rest of the mix.
// Without it, boosted overs went straight into the AC-3 encoder, which does
// not clip in the time domain and turns them into spectral distortion.

constexpr float kCeiling = 0.944f;            // about -0.5 dBFS
constexpr float kReleaseDbPerSecond = 10.0f;  // gain recovery / ramp-up speed
constexpr int kAttackSamples = 48;            // 1 ms at 48 kHz
constexpr int kMaxDb = 6;

// Plain data: DecoderContext is calloc'ed, and all-zero is a valid initial
// state (initialized=false makes the first block start at the target gain).
struct State {
  float gain;
  bool initialized;
};

enum Result { kBypassed = 0, kApplied = 1, kLimited = 2 };

inline float dbToGain(int db) {
  if (db < 0) db = 0;
  if (db > kMaxDb) db = kMaxDb;
  return std::pow(10.0f, static_cast<float>(db) / 20.0f);
}

inline void reset(State* state) {
  if (!state) return;
  state->gain = 1.0f;
  state->initialized = false;
}

/**
 * Processes one block of the centre channel in place.
 * `db` is clamped to [0, kMaxDb]; negative values behave as 0 dB.
 * Returns kBypassed when the samples were left untouched.
 */
inline Result process(float* center, int samples, int db, int sampleRate,
                      State* state) {
  if (!center || samples <= 0 || !state) return kBypassed;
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
    const float magnitude = std::fabs(center[i]);
    if (std::isfinite(magnitude) && magnitude > peak) peak = magnitude;
  }

  // Largest gain (never below unity) that keeps this block under the ceiling.
  const bool peakLimited = peak * desired > kCeiling;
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
    const float input = center[i];
    float output = input * gain;
    if (!std::isfinite(output)) {
      output = 0.0f;
    } else {
      // Only reachable inside the 1 ms attack ramp: cap the added boost,
      // never the original sample.
      float cap = std::fabs(input);
      if (cap < kCeiling) cap = kCeiling;
      if (std::fabs(output) > cap) output = std::copysign(cap, output);
    }
    center[i] = output;
  }
  state->gain = end;
  return peakLimited ? kLimited : kApplied;
}
}  // namespace nuvio_center
#endif
