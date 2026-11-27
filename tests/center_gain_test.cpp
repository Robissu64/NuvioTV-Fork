// SPDX-License-Identifier: GPL-3.0-only
#include "../ffmpeg-decoder-downmix/src/main/jni/center_gain.h"
#include <cassert>
#include <cmath>
#include <cstring>
#include <iostream>
#include <limits>
#include <vector>

using nuvio_center::State;
using nuvio_center::process;

static const int kRate = 48000;
static const int kBlock = 1536;  // one AC-3 frame

static State fresh() {
  State s;
  std::memset(&s, 0, sizeof(s));  // same as the calloc'ed DecoderContext
  return s;
}

static float maxAbs(const std::vector<float>& v) {
  float m = 0.0f;
  for (float x : v) m = std::fmax(m, std::fabs(x));
  return m;
}

int main() {
  const float gain4 = nuvio_center::dbToGain(4);
  const float gain6 = nuvio_center::dbToGain(6);

  // 1. Moderate signal: exactly linear gain from the first block (no ramp on
  //    a fresh state), identical to V1.2 below the ceiling.
  for (int db = 0; db <= 6; ++db) {
    State s = fresh();
    std::vector<float> block(kBlock);
    for (int i = 0; i < kBlock; ++i) block[i] = 0.25f * std::sin(i * 0.05f);
    std::vector<float> original = block;
    process(block.data(), kBlock, db, kRate, &s);
    const float g = nuvio_center::dbToGain(db);
    for (int i = 0; i < kBlock; ++i) assert(std::fabs(block[i] - original[i] * g) < 1e-6f);
  }

  // 2. 0 dB on a fresh state is a strict bypass, even for invalid samples.
  {
    State s = fresh();
    float samples[] = {0.5f, -1.5f, std::numeric_limits<float>::quiet_NaN()};
    assert(process(samples, 3, 0, kRate, &s) == nuvio_center::kBypassed);
    assert(samples[0] == 0.5f && samples[1] == -1.5f && std::isnan(samples[2]));
  }

  // 3. Invalid arguments are rejected without touching anything.
  {
    State s = fresh();
    float x[] = {0.1f};
    assert(process(nullptr, 1, 4, kRate, &s) == nuvio_center::kBypassed);
    assert(process(x, 0, 4, kRate, &s) == nuvio_center::kBypassed);
    assert(process(x, 1, 4, kRate, nullptr) == nuvio_center::kBypassed);
    assert(x[0] == 0.1f);
  }

  // 4. Clamp: +30 dB behaves as +6 dB; negative behaves as 0 dB.
  {
    State a = fresh(), b = fresh();
    float x[] = {0.1f}, y[] = {0.1f};
    process(x, 1, 30, kRate, &a);
    process(y, 1, -3, kRate, &b);
    assert(std::fabs(x[0] - 0.1f * gain6) < 1e-6f);
    assert(y[0] == 0.1f);
  }

  // 5. Safety limiter: loud centre never exceeds the ceiling after the
  //    1 ms attack, and never goes below the ORIGINAL sample level.
  {
    State s = fresh();
    for (int frame = 0; frame < 20; ++frame) {
      std::vector<float> block(kBlock);
      for (int i = 0; i < kBlock; ++i) block[i] = 0.8f * std::sin((frame * kBlock + i) * 0.03f);
      std::vector<float> original = block;
      nuvio_center::Result r = process(block.data(), kBlock, 6, kRate, &s);
      assert(r == nuvio_center::kLimited);
      for (int i = 0; i < kBlock; ++i) {
        assert(std::fabs(block[i]) <= std::fmax(nuvio_center::kCeiling, std::fabs(original[i])) + 1e-6f);
        assert(std::fabs(block[i]) + 1e-6f >= std::fabs(original[i]));  // boost only taken back
        assert(block[i] * original[i] >= 0.0f);                          // polarity preserved
      }
    }
  }

  // 6. A source already above the ceiling is passed through, never attenuated.
  {
    State s = fresh();
    std::vector<float> block(kBlock, 0.99f);
    process(block.data(), kBlock, 6, kRate, &s);
    for (float v : block) assert(std::fabs(v - 0.99f) < 1e-6f);
  }

  // 7. Release: after a loud passage the boost comes back gradually, not at once.
  {
    State s = fresh();
    std::vector<float> loud(kBlock, 0.7f);
    process(loud.data(), kBlock, 6, kRate, &s);
    const float limitedGain = s.gain;
    assert(limitedGain < gain6);
    std::vector<float> quiet(kBlock, 0.05f);
    process(quiet.data(), kBlock, 6, kRate, &s);
    assert(s.gain > limitedGain && s.gain < gain6);  // rising, rate-bounded
    for (int i = 0; i < 100; ++i) {
      std::vector<float> q(kBlock, 0.05f);
      process(q.data(), kBlock, 6, kRate, &s);
    }
    assert(std::fabs(s.gain - gain6) < 1e-5f);       // fully recovered
  }

  // 8. Live changes 0 -> 4 -> 6 -> 0 ramp smoothly: no sample-to-sample jump
  //    beyond what the signal itself does, and each setting is eventually exact.
  {
    State s = fresh();
    const int settings[] = {0, 4, 6, 0, 6};
    for (int db : settings) {
      float previousGain = s.initialized ? s.gain : 1.0f;
      for (int frame = 0; frame < 60; ++frame) {
        std::vector<float> dc(kBlock, 0.2f);
        process(dc.data(), kBlock, db, kRate, &s);
        // DC input: output equals the gain curve times 0.2; check continuity.
        float last = previousGain * 0.2f;
        for (float v : dc) {
          assert(std::fabs(v - last) < 0.2f * 0.01f);  // < 1% step per sample
          last = v;
        }
        previousGain = dc.back() / 0.2f;
      }
      assert(std::fabs(s.gain - nuvio_center::dbToGain(db)) < 1e-5f);
    }
  }

  // 9. Non-finite samples on the processed path are silenced, never propagated.
  {
    State s = fresh();
    float x[] = {std::numeric_limits<float>::infinity(), std::numeric_limits<float>::quiet_NaN(), 0.1f};
    process(x, 3, 4, kRate, &s);
    assert(x[0] == 0.0f && x[1] == 0.0f && std::fabs(x[2] - 0.1f * gain4) < 1e-6f);
  }

  // 10. Reset returns to the fresh behaviour (used on seek/flush).
  {
    State s = fresh();
    std::vector<float> loud(kBlock, 0.7f);
    process(loud.data(), kBlock, 6, kRate, &s);
    nuvio_center::reset(&s);
    float x[] = {0.1f};
    process(x, 1, 4, kRate, &s);
    assert(std::fabs(x[0] - 0.1f * gain4) < 1e-6f);
  }

  // 11. Peak of a loud block stays under the ceiling once attack is done.
  {
    State s = fresh();
    std::vector<float> warm(kBlock, 0.1f);
    process(warm.data(), kBlock, 6, kRate, &s);
    std::vector<float> burst(kBlock);
    for (int i = 0; i < kBlock; ++i) burst[i] = (i % 2 ? -0.9f : 0.9f);
    process(burst.data(), kBlock, 6, kRate, &s);
    std::vector<float> tail(burst.begin() + nuvio_center::kAttackSamples, burst.end());
    assert(maxAbs(tail) <= nuvio_center::kCeiling + 1e-6f);
    assert(maxAbs(burst) <= nuvio_center::kCeiling + 1e-6f);  // attack window capped too
  }

  std::cout << "PASS: linear below ceiling; bypass; clamps; safety limiter; release; "
               "smooth live changes; non-finite; reset\n";
  return 0;
}
