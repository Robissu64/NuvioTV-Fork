// SPDX-License-Identifier: GPL-3.0-only
// File name kept for the existing CI step; it now covers the 5.1 mixer gains.
#include "../ffmpeg-decoder-downmix/src/main/jni/channel_gain.h"
#include "../ffmpeg-decoder-downmix/src/main/jni/test_tone.h"
#include "../ffmpeg-decoder-downmix/src/main/jni/bass_manager.h"
#include <cassert>
#include <cmath>
#include <algorithm>
#include <cstring>
#include <iostream>
#include <limits>
#include <vector>

using nuvio_gain::State;
using nuvio_gain::process;

static const int kRate = 48000;
static const int kBlock = 1536;  // one AC-3 frame

static State fresh() {
  State s;
  std::memset(&s, 0, sizeof(s));  // same as the calloc'ed DecoderContext
  return s;
}

// Bass manager helpers: run `seconds` of sines through a fresh 5.1 state and
// return the steady-state peak of each plane (last half second).
struct Planes { std::vector<float> fl, fr, fc, lfe, sl, sr; };

static Planes runBass(int crossover, int boost, double hzMain, double ampMain, double hzLfe, double ampLfe,
                      int harmonics = 0) {
  nuvio_bass::State st;
  std::memset(&st, 0, sizeof(st));
  nuvio_bass::configure(&st, crossover, boost, harmonics, kRate);
  const int total = kRate * 3;
  Planes p;
  for (auto* v : {&p.fl, &p.fr, &p.fc, &p.lfe, &p.sl, &p.sr}) v->assign(total, 0.0f);
  for (int i = 0; i < total; ++i) {
    const double t = static_cast<double>(i) / kRate;
    p.fc[i] = static_cast<float>(ampMain * std::sin(2.0 * 3.141592653589793 * hzMain * t));
    p.lfe[i] = static_cast<float>(ampLfe * std::sin(2.0 * 3.141592653589793 * hzLfe * t));
  }
  for (int off = 0; off < total; off += kBlock) {
    const int n = std::min(kBlock, total - off);
    float* mains[nuvio_bass::kMains] = {&p.fl[off], &p.fr[off], &p.fc[off], &p.sl[off], &p.sr[off]};
    nuvio_bass::process(&st, mains, &p.lfe[off], n);
  }
  for (auto* v : {&p.fl, &p.fr, &p.fc, &p.lfe, &p.sl, &p.sr}) v->erase(v->begin(), v->end() - kRate / 2);
  return p;
}

static double toDb(double x) { return 20.0 * std::log10(x > 1e-12 ? x : 1e-12); }

static float maxAbs(const std::vector<float>& v) {
  float m = 0.0f;
  for (float x : v) m = std::fmax(m, std::fabs(x));
  return m;
}

int main() {
  const float gain4 = nuvio_gain::dbToGain(4);
  const float gain6 = nuvio_gain::dbToGain(6);

  // 1. Moderate signal: exactly linear gain from the first block (no ramp on
  //    a fresh state), identical to V1.2 below the ceiling.
  for (int db = 0; db <= 6; ++db) {
    State s = fresh();
    std::vector<float> block(kBlock);
    for (int i = 0; i < kBlock; ++i) block[i] = 0.25f * std::sin(i * 0.05f);
    std::vector<float> original = block;
    process(block.data(), kBlock, db, kRate, &s);
    const float g = nuvio_gain::dbToGain(db);
    for (int i = 0; i < kBlock; ++i) assert(std::fabs(block[i] - original[i] * g) < 1e-6f);
  }

  // 2. 0 dB on a fresh state is a strict bypass, even for invalid samples.
  {
    State s = fresh();
    float samples[] = {0.5f, -1.5f, std::numeric_limits<float>::quiet_NaN()};
    assert(process(samples, 3, 0, kRate, &s) == nuvio_gain::kBypassed);
    assert(samples[0] == 0.5f && samples[1] == -1.5f && std::isnan(samples[2]));
  }

  // 3. Invalid arguments are rejected without touching anything.
  {
    State s = fresh();
    float x[] = {0.1f};
    assert(process(nullptr, 1, 4, kRate, &s) == nuvio_gain::kBypassed);
    assert(process(x, 0, 4, kRate, &s) == nuvio_gain::kBypassed);
    assert(process(x, 1, 4, kRate, nullptr) == nuvio_gain::kBypassed);
    assert(x[0] == 0.1f);
  }

  // 4. Clamp: +30 dB behaves as +6 dB; -40 dB behaves as -12 dB.
  {
    State a = fresh(), b = fresh();
    float x[] = {0.1f}, y[] = {0.1f};
    process(x, 1, 30, kRate, &a);
    process(y, 1, -40, kRate, &b);
    assert(std::fabs(x[0] - 0.1f * gain6) < 1e-6f);
    assert(std::fabs(y[0] - 0.1f * nuvio_gain::dbToGain(-12)) < 1e-6f);
    assert(nuvio_gain::clampDb(-40) == -12 && nuvio_gain::clampDb(30) == 6);
  }

  // 5. Attenuation is exactly linear, even for loud input.
  for (int db = -12; db < 0; ++db) {
    State s = fresh();
    std::vector<float> block(kBlock);
    for (int i = 0; i < kBlock; ++i) block[i] = 0.99f * std::sin(i * 0.05f);
    std::vector<float> original = block;
    assert(process(block.data(), kBlock, db, kRate, &s) == nuvio_gain::kApplied);
    const float g = nuvio_gain::dbToGain(db);
    for (int i = 0; i < kBlock; ++i) assert(std::fabs(block[i] - original[i] * g) < 1e-6f);
    assert(std::fabs(s.gain - g) < 1e-6f);
  }

  // 6. V1.7, no limiter: a loud boosted channel is exactly linear, also above
  //    0 dBFS, block after block (the old safety limiter is gone on purpose).
  {
    State s = fresh();
    for (int frame = 0; frame < 20; ++frame) {
      std::vector<float> block(kBlock);
      for (int i = 0; i < kBlock; ++i) block[i] = 0.8f * std::sin((frame * kBlock + i) * 0.03f);
      std::vector<float> original = block;
      assert(process(block.data(), kBlock, 6, kRate, &s) == nuvio_gain::kApplied);
      for (int i = 0; i < kBlock; ++i) assert(std::fabs(block[i] - original[i] * gain6) < 1e-5f);
    }
    std::vector<float> burst(kBlock, 0.9f);
    process(burst.data(), kBlock, 6, kRate, &s);
    assert(maxAbs(burst) > 1.7f);  // 0.9 * 2 = 1.8: passed on, not limited
  }

  // 7. A raised gain still ramps in (bounded rate) instead of jumping.
  {
    State s = fresh();
    std::vector<float> warm(kBlock, 0.1f);
    process(warm.data(), kBlock, 0, kRate, &s);
    std::vector<float> next(kBlock, 0.1f);
    process(next.data(), kBlock, 6, kRate, &s);
    assert(s.gain > 1.0f && s.gain < gain6);
    for (int i = 0; i < 100; ++i) {
      std::vector<float> q(kBlock, 0.1f);
      process(q.data(), kBlock, 6, kRate, &s);
    }
    assert(std::fabs(s.gain - gain6) < 1e-5f);
  }

  // 8. Live changes ramp smoothly: no sample-to-sample jump beyond what the
  //    signal itself does, and each setting is eventually exact.
  {
    State s = fresh();
    const int settings[] = {0, 4, 6, 0, 6, -12, 3, -6, 0};
    for (int db : settings) {
      float previousGain = s.initialized ? s.gain : 1.0f;
      for (int frame = 0; frame < 60; ++frame) {
        std::vector<float> dc(kBlock, 0.2f);
        process(dc.data(), kBlock, db, kRate, &s);
        float last = previousGain * 0.2f;
        for (float v : dc) {
          assert(std::fabs(v - last) < 0.2f * 0.01f);  // < 1% step per sample
          last = v;
        }
        previousGain = dc.back() / 0.2f;
      }
      assert(std::fabs(s.gain - nuvio_gain::dbToGain(db)) < 1e-5f);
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
    nuvio_gain::reset(&s);
    float x[] = {0.1f};
    process(x, 1, 4, kRate, &s);
    assert(std::fabs(x[0] - 0.1f * gain4) < 1e-6f);
  }

  // 12. Test tone: finite, bounded, faded in, deterministic, about -30 dBFS RMS.
  {
    nuvio_tone::State a = {}, b = {};
    nuvio_tone::restart(&a);
    nuvio_tone::restart(&b);
    const int n = kRate * 2;
    std::vector<float> x(n), y(n);
    nuvio_tone::fillPink(x.data(), n, kRate, &a);
    nuvio_tone::fillPink(y.data(), n, kRate, &b);
    double energy = 0.0;
    for (int i = 0; i < n; ++i) {
      assert(std::isfinite(x[i]));
      assert(std::fabs(x[i]) <= nuvio_tone::kLevel * 1.5f);
      assert(x[i] == y[i]);
      if (i >= kRate / 10) energy += static_cast<double>(x[i]) * x[i];
    }
    const double rmsDb = 10.0 * std::log10(energy / (n - kRate / 10));
    assert(rmsDb > -36.0 && rmsDb < -24.0);
    // Fade-in: the first 1 ms is far quieter than the steady state.
    assert(maxAbs(std::vector<float>(x.begin(), x.begin() + kRate / 1000)) < nuvio_tone::kLevel * 0.2f);
    // Restart fades in again (switching speakers never clicks).
    nuvio_tone::restart(&a);
    float z[4];
    nuvio_tone::fillPink(z, 4, kRate, &a);
    for (float v : z) assert(std::fabs(v) < nuvio_tone::kLevel * 0.01f);
    nuvio_tone::fillPink(nullptr, 4, kRate, &a);  // no crash
  }

  // 13. Bass manager off: bit-exact bypass.
  {
    Planes p = runBass(0, 0, 30.0, 0.5, 30.0, 0.5);
    assert(std::fabs(maxAbs(p.fc) - 0.5f) < 1e-3f && std::fabs(maxAbs(p.lfe) - 0.5f) < 1e-3f);
    assert(nuvio_bass::clampCrossover(90) == 0 && nuvio_bass::clampCrossover(100) == 100);
    assert(nuvio_bass::clampBoost(20) == 9 && nuvio_bass::clampBoost(-3) == 0);
    assert(nuvio_bass::clampHarmonics(7) == 3 && nuvio_bass::clampHarmonics(-1) == 0);
  }
  // 14. Redirect at 100 Hz: a 30 Hz centre tone leaves the centre and arrives
  //     in the LFE at -10 dB (the decoder plays LFE +10 dB): same loudness.
  {
    Planes p = runBass(100, 0, 30.0, 0.5, 30.0, 0.0);
    assert(toDb(maxAbs(p.fc) / 0.5) < -25.0);
    const double lfeDb = toDb(maxAbs(p.lfe) / (0.5 * nuvio_bass::kLfeRedirectGain));
    assert(lfeDb > -0.5 && lfeDb < 0.5);
    assert(maxAbs(p.fl) == 0.0f && maxAbs(p.sr) == 0.0f);
  }
  // 15. Redirect leaves the mid range alone: 1 kHz stays in the centre, LFE silent.
  {
    Planes p = runBass(100, 0, 1000.0, 0.5, 30.0, 0.0);
    assert(std::fabs(toDb(maxAbs(p.fc) / 0.5)) < 0.1);
    assert(toDb(maxAbs(p.lfe)) < -60.0);
  }
  // 16. At the crossover the two LR4 halves are -6 dB each (they sum flat).
  {
    Planes p = runBass(100, 0, 100.0, 0.5, 30.0, 0.0);
    assert(std::fabs(toDb(maxAbs(p.fc) / 0.5) + 6.0) < 0.6);
    assert(std::fabs(toDb(maxAbs(p.lfe) / (0.5 * nuvio_bass::kLfeRedirectGain)) + 6.0) < 0.6);
  }
  // 17. Sub-bass boost +6: the sonar band (25-32 Hz) gains ~4-6 dB, 120 Hz
  //     barely moves, infrasound (8 Hz) is not boosted.
  {
    const double at25 = toDb(maxAbs(runBass(0, 6, 1000.0, 0.0, 25.0, 0.25).lfe) / 0.25);
    const double at32 = toDb(maxAbs(runBass(0, 6, 1000.0, 0.0, 32.0, 0.25).lfe) / 0.25);
    const double at120 = toDb(maxAbs(runBass(0, 6, 1000.0, 0.0, 120.0, 0.25).lfe) / 0.25);
    const double at8 = toDb(maxAbs(runBass(0, 6, 1000.0, 0.0, 8.0, 0.25).lfe) / 0.25);
    assert(at25 > 3.5 && at25 < 6.5);
    assert(at32 > 3.5 && at32 < 6.5);
    assert(at120 < 1.5);
    assert(at8 < 0.0);
    std::cout << "bass boost +6: 8 Hz " << at8 << " dB, 25 Hz " << at25 << " dB, 32 Hz " << at32
              << " dB, 120 Hz " << at120 << " dB\n";
  }

  // 18. Harmonic bass: a 30 Hz sub tone gains 60/90 Hz harmonics in the LFE,
  //     the fundamental itself is untouched, and higher levels add more.
  {
    auto bandPeak = [](const std::vector<float>& v, double lo, double hi) {
      nuvio_bass::Biquad f[4];
      std::memset(f, 0, sizeof(f));
      nuvio_bass::highPass(&f[0], lo, kRate, nuvio_bass::kButterworthQ);
      nuvio_bass::highPass(&f[1], lo, kRate, nuvio_bass::kButterworthQ);
      nuvio_bass::lowPass(&f[2], hi, kRate, nuvio_bass::kButterworthQ);
      nuvio_bass::lowPass(&f[3], hi, kRate, nuvio_bass::kButterworthQ);
      double peak = 0.0;
      for (size_t i = 0; i < v.size(); ++i) {
        double y = v[i];
        for (auto& bq : f) y = nuvio_bass::run(&bq, y);
        if (i > v.size() / 4) peak = std::fmax(peak, std::fabs(y));
      }
      return peak;
    };
    Planes off = runBass(0, 0, 1000.0, 0.0, 30.0, 0.3, 0);
    Planes soft = runBass(0, 0, 1000.0, 0.0, 30.0, 0.3, 1);
    Planes strong = runBass(0, 0, 1000.0, 0.0, 30.0, 0.3, 3);
    const double hOff = bandPeak(off.lfe, 50.0, 110.0);
    const double hSoft = bandPeak(soft.lfe, 50.0, 110.0);
    const double hStrong = bandPeak(strong.lfe, 50.0, 110.0);
    // hOff is only the 30 Hz tone leaking through the measuring band-pass.
    assert(hSoft > hOff * 1.5);       // harmonics really appear
    assert(hStrong > hSoft * 1.4);    // and grow with the level
    assert(std::fabs(bandPeak(strong.lfe, 22.0, 38.0) - bandPeak(off.lfe, 22.0, 38.0)) < 0.02);
    // No sub-bass, no harmonics: an 80 Hz LFE tone stays as it is.
    Planes clean = runBass(0, 0, 1000.0, 0.0, 80.0, 0.3, 3);
    assert(std::fabs(maxAbs(clean.lfe) - 0.3f) < 0.02f);
    std::cout << "harmonics 50-110 Hz peak: off " << hOff << ", soft " << hSoft << ", strong " << hStrong << "\n";
  }

  std::cout << "PASS: linear gain; attenuation; bypass; clamps; no limiter; ramped rise; "
               "smooth live changes; non-finite; reset; test tone; bass manager; harmonics\n";
  return 0;
}
