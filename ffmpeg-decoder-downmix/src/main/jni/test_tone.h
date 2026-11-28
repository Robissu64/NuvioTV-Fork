// SPDX-License-Identifier: GPL-3.0-only
#ifndef NUVIO_TEST_TONE_H
#define NUVIO_TEST_TONE_H

#include <stdint.h>

namespace nuvio_tone {
// V1.6: per-speaker test signal for the 5.1 mixer. While a test is active the
// transcode path replaces the film audio with pink noise on ONE speaker and
// silence on the other five, then the normal mixer gains run on top, so the
// user hears both "which box is this" and "how loud is it with my setting".
//
// Pink noise (equal energy per octave) is the usual speaker-calibration
// signal: it sounds even on tweeters and subwoofers alike. Level is about
// -30 dBFS RMS, roughly film dialogue loudness after dialnorm, so switching
// a test on never blasts the room. Each (re)start fades in over 20 ms.

constexpr float kLevel = 0.16f;
constexpr float kFadeSeconds = 0.02f;
// Paul Kellet's filter output peaks near +-9; this brings it to about +-1.
constexpr float kPinkNormalize = 0.11f;

// Plain data: lives inside the calloc'ed DecoderContext.
struct State {
  uint32_t seed;
  float b0, b1, b2, b3, b4, b5, b6;
  float fade;
};

inline void restart(State* s) {
  if (!s) return;
  s->fade = 0.0f;
  if (s->seed == 0) s->seed = 0x9E3779B9u;
}

inline float white(State* s) {
  s->seed = s->seed * 1664525u + 1013904223u;  // LCG, deterministic
  return static_cast<float>(s->seed >> 8) * (1.0f / 8388608.0f) - 1.0f;  // [-1, 1)
}

/** Writes `samples` of faded-in pink noise into `out`. */
inline void fillPink(float* out, int samples, int sampleRate, State* s) {
  if (!out || samples <= 0 || !s) return;
  if (s->seed == 0) s->seed = 0x9E3779B9u;
  const float rate = sampleRate > 0 ? static_cast<float>(sampleRate) : 48000.0f;
  const float fadeStep = 1.0f / (kFadeSeconds * rate);
  for (int i = 0; i < samples; ++i) {
    const float w = white(s);
    s->b0 = 0.99886f * s->b0 + w * 0.0555179f;
    s->b1 = 0.99332f * s->b1 + w * 0.0750759f;
    s->b2 = 0.96900f * s->b2 + w * 0.1538520f;
    s->b3 = 0.86650f * s->b3 + w * 0.3104856f;
    s->b4 = 0.55000f * s->b4 + w * 0.5329522f;
    s->b5 = -0.7616f * s->b5 - w * 0.0168980f;
    const float pink = s->b0 + s->b1 + s->b2 + s->b3 + s->b4 + s->b5 + s->b6 + w * 0.5362f;
    s->b6 = w * 0.115926f;
    if (s->fade < 1.0f) {
      s->fade += fadeStep;
      if (s->fade > 1.0f) s->fade = 1.0f;
    }
    out[i] = pink * kPinkNormalize * kLevel * s->fade;
  }
}
}  // namespace nuvio_tone

#endif  // NUVIO_TEST_TONE_H
