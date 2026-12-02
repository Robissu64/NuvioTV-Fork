// SPDX-License-Identifier: GPL-3.0-only
#ifndef NUVIO_BASS_MANAGER_H
#define NUVIO_BASS_MANAGER_H

#include <cmath>

namespace nuvio_bass {
// V1.7: subwoofer management on the AC-3 5.1 transcode.
//
// Analysis of a Whalefall scene (whale sonar, 25-32 Hz) showed that more than
// half of the deep bass sits in the centre and front channels, which a
// soundbar's small drivers cannot play. Two tools, both off by default:
//
//  - Bass redirect: like a cinema/AVR bass manager, everything below the
//    crossover is taken out of FL, FR, FC, SL, SR (Linkwitz-Riley 24 dB/oct
//    high-pass) and the same band (matching LR4 low-pass) is added to the LFE
//    at -10 dB, because the decoder plays the LFE channel 10 dB hotter than
//    the mains. LR4 halves sum back to a flat response, so nothing is lost
//    or doubled; the bass simply comes out of the subwoofer.
//  - Sub-bass boost: a low-shelf on the LFE (corner kShelfHz) for the region
//    where a soundbar subwoofer starts rolling off. While it is on, a gentle
//    16 Hz high-pass keeps the boost from spending excursion on infrasound.
//
//  - Harmonic bass (V1.7.2): the 20-45 Hz band of the subwoofer feed (a
//    whale sonar sits at 25-32 Hz, where a soundbar subwoofer barely moves
//    air) drives an amplitude-linear 2nd/3rd harmonic generator (Chebyshev
//    T2/T3 on the envelope-normalised band). The harmonics are band-limited to
//    45-120 Hz, where the subwoofer is strong, and added to the LFE, so the ear
//    hears the deep fundamental. Nothing is generated without sub-bass content.
//    Picked by the user in a blind-ish A/B on Whalefall (clip 5 = level 3).
//
// No limiter (the user chose full dynamics, see channel_gain.h). Coefficients
// and state are double: 25 Hz biquads at 48 kHz have poles very close to 1.

constexpr int kRedirectChoicesHz[] = {80, 100, 120};
constexpr int kMaxBoostDb = 9;
constexpr int kMaxHarmonicsLevel = 3;  // 0 off, 1 soft, 2 medium, 3 strong
constexpr double kHarmonicsGainDb[kMaxHarmonicsLevel + 1] = {0.0, 0.0, 3.0, 6.0};
constexpr double kShelfHz = 50.0;
constexpr double kSubsonicHz = 16.0;
constexpr double kLfeRedirectGain = 0.31622776601683794;  // -10 dB
constexpr int kMains = 5;  // FL, FR, FC, SL, SR
constexpr double kPi = 3.14159265358979323846;
constexpr double kButterworthQ = 0.70710678118654752440;

struct Biquad {
  double b0, b1, b2, a1, a2;
  double z1, z2;
};

inline void clearState(Biquad* f) { f->z1 = 0.0; f->z2 = 0.0; }

inline double run(Biquad* f, double x) {
  // Transposed direct form II.
  const double y = f->b0 * x + f->z1;
  f->z1 = f->b1 * x - f->a1 * y + f->z2;
  f->z2 = f->b2 * x - f->a2 * y;
  return y;
}

inline void setNormalized(Biquad* f, double b0, double b1, double b2, double a0, double a1, double a2) {
  f->b0 = b0 / a0; f->b1 = b1 / a0; f->b2 = b2 / a0;
  f->a1 = a1 / a0; f->a2 = a2 / a0;
}

// RBJ Audio EQ Cookbook, Butterworth Q for the LR4 halves.
inline void lowPass(Biquad* f, double hz, double rate, double q) {
  const double w = 2.0 * kPi * hz / rate, c = std::cos(w), alpha = std::sin(w) / (2.0 * q);
  setNormalized(f, (1 - c) / 2, 1 - c, (1 - c) / 2, 1 + alpha, -2 * c, 1 - alpha);
}
inline void highPass(Biquad* f, double hz, double rate, double q) {
  const double w = 2.0 * kPi * hz / rate, c = std::cos(w), alpha = std::sin(w) / (2.0 * q);
  setNormalized(f, (1 + c) / 2, -(1 + c), (1 + c) / 2, 1 + alpha, -2 * c, 1 - alpha);
}
inline void lowShelf(Biquad* f, double hz, double rate, double gainDb) {
  const double a = std::pow(10.0, gainDb / 40.0);
  const double w = 2.0 * kPi * hz / rate, c = std::cos(w), s = std::sin(w);
  const double alpha = s / 2.0 * std::sqrt(2.0);  // shelf slope S = 1
  const double sa = 2.0 * std::sqrt(a) * alpha;
  setNormalized(f,
                a * ((a + 1) - (a - 1) * c + sa),
                2 * a * ((a - 1) - (a + 1) * c),
                a * ((a + 1) - (a - 1) * c - sa),
                (a + 1) + (a - 1) * c + sa,
                -2 * ((a - 1) + (a + 1) * c),
                (a + 1) + (a - 1) * c - sa);
}

// Plain data (lives in the calloc'ed DecoderContext; all-zero = unconfigured).
struct State {
  int crossoverHz;  // 0 = redirect off
  int boostDb;      // 0 = boost off
  int sampleRate;
  bool configured;
  Biquad mainHigh[kMains][2];
  Biquad mainLow[kMains][2];
  Biquad lfeSubsonic;
  Biquad lfeShelf;
  int harmonics;  // 0 = off
  Biquad harmSrcHigh[2], harmSrcLow[2], harmOutHigh[2], harmOutLow[2], harmDc;
  double harmEnv, harmAttack, harmRelease, harmGain;
};

inline int clampCrossover(int hz) {
  for (int choice : kRedirectChoicesHz) {
    if (hz == choice) return hz;
  }
  return 0;
}

inline int clampBoost(int db) { return db < 0 ? 0 : (db > kMaxBoostDb ? kMaxBoostDb : db); }

inline int clampHarmonics(int level) {
  return level < 0 ? 0 : (level > kMaxHarmonicsLevel ? kMaxHarmonicsLevel : level);
}

inline void clearHarmonics(State* s) {
  for (int k = 0; k < 2; ++k) {
    clearState(&s->harmSrcHigh[k]);
    clearState(&s->harmSrcLow[k]);
    clearState(&s->harmOutHigh[k]);
    clearState(&s->harmOutLow[k]);
  }
  clearState(&s->harmDc);
  s->harmEnv = 0.0;
}

inline void reset(State* s) {
  if (!s) return;
  for (int m = 0; m < kMains; ++m) {
    for (int k = 0; k < 2; ++k) {
      clearState(&s->mainHigh[m][k]);
      clearState(&s->mainLow[m][k]);
    }
  }
  clearState(&s->lfeSubsonic);
  clearState(&s->lfeShelf);
  clearHarmonics(s);
}

/** Reconfigures only when a setting or the rate changed; filter memory survives a no-op. */
inline void configure(State* s, int crossoverHz, int boostDb, int harmonics, int sampleRate) {
  crossoverHz = clampCrossover(crossoverHz);
  boostDb = clampBoost(boostDb);
  harmonics = clampHarmonics(harmonics);
  if (sampleRate <= 0) sampleRate = 48000;
  if (s->configured && s->crossoverHz == crossoverHz && s->boostDb == boostDb &&
      s->harmonics == harmonics && s->sampleRate == sampleRate) {
    return;
  }
  const bool redirectChanged = !s->configured || s->crossoverHz != crossoverHz || s->sampleRate != sampleRate;
  const bool harmonicsStarted = harmonics > 0 && (!s->configured || s->harmonics == 0 || s->sampleRate != sampleRate);
  s->crossoverHz = crossoverHz;
  s->boostDb = boostDb;
  s->harmonics = harmonics;
  s->sampleRate = sampleRate;
  s->configured = true;
  const double rate = static_cast<double>(sampleRate);
  if (crossoverHz > 0) {
    for (int m = 0; m < kMains; ++m) {
      for (int k = 0; k < 2; ++k) {
        highPass(&s->mainHigh[m][k], crossoverHz, rate, kButterworthQ);
        lowPass(&s->mainLow[m][k], crossoverHz, rate, kButterworthQ);
        if (redirectChanged) {
          clearState(&s->mainHigh[m][k]);
          clearState(&s->mainLow[m][k]);
        }
      }
    }
  }
  highPass(&s->lfeSubsonic, kSubsonicHz, rate, kButterworthQ);
  lowShelf(&s->lfeShelf, kShelfHz, rate, static_cast<double>(boostDb));
  for (int k = 0; k < 2; ++k) {
    highPass(&s->harmSrcHigh[k], 20.0, rate, kButterworthQ);
    lowPass(&s->harmSrcLow[k], 45.0, rate, kButterworthQ);
    highPass(&s->harmOutHigh[k], 45.0, rate, kButterworthQ);
    lowPass(&s->harmOutLow[k], 120.0, rate, kButterworthQ);
  }
  highPass(&s->harmDc, 30.0, rate, kButterworthQ);
  s->harmAttack = 1.0 - std::exp(-1.0 / (0.005 * rate));
  s->harmRelease = 1.0 - std::exp(-1.0 / (0.120 * rate));
  s->harmGain = std::pow(10.0, kHarmonicsGainDb[harmonics] / 20.0);
  if (harmonicsStarted) clearHarmonics(s);
}

/** Harmonics (45-120 Hz) to add to the subwoofer feed sample `x`. */
inline double harmonicsFor(State* s, double x) {
  double band = x;
  for (int k = 0; k < 2; ++k) band = run(&s->harmSrcLow[k], run(&s->harmSrcHigh[k], band));
  const double magnitude = std::fabs(band);
  s->harmEnv += (magnitude > s->harmEnv ? s->harmAttack : s->harmRelease) * (magnitude - s->harmEnv);
  const double env = s->harmEnv > 1e-4 ? s->harmEnv : 1e-4;  // soft gate near silence
  double u = band / env;
  if (u > 1.0) u = 1.0; else if (u < -1.0) u = -1.0;  // envelope lag must not blow up T3
  const double h2 = (2.0 * u * u - 1.0) * env;
  const double h3 = (4.0 * u * u * u - 3.0 * u) * env;
  double h = run(&s->harmDc, 0.8 * h2 + 0.4 * h3);
  for (int k = 0; k < 2; ++k) h = run(&s->harmOutLow[k], run(&s->harmOutHigh[k], h));
  return h * s->harmGain;
}

inline bool active(const State* s) { return s->crossoverHz > 0 || s->boostDb > 0 || s->harmonics > 0; }

/**
 * Processes one block in place. `mains` are the FL, FR, FC, SL, SR planes (any may be
 * null when the layout lacks it), `lfe` the LFE plane (null: nothing to redirect into).
 */
inline void process(State* s, float* const mains[kMains], float* lfe, int samples) {
  if (!s || !s->configured || !active(s) || !lfe || samples <= 0) return;
  for (int i = 0; i < samples; ++i) {
    double low = 0.0;
    if (s->crossoverHz > 0) {
      for (int m = 0; m < kMains; ++m) {
        if (!mains[m]) continue;
        const double x = mains[m][i];
        double hi = run(&s->mainHigh[m][1], run(&s->mainHigh[m][0], x));
        low += run(&s->mainLow[m][1], run(&s->mainLow[m][0], x));
        mains[m][i] = std::isfinite(hi) ? static_cast<float>(hi) : 0.0f;
      }
    }
    double sub = static_cast<double>(lfe[i]) + low * kLfeRedirectGain;
    if (s->boostDb > 0) {
      sub = run(&s->lfeShelf, run(&s->lfeSubsonic, sub));
    }
    if (s->harmonics > 0) {
      sub += harmonicsFor(s, sub);
    }
    lfe[i] = std::isfinite(sub) ? static_cast<float>(sub) : 0.0f;
  }
}
}  // namespace nuvio_bass

#endif  // NUVIO_BASS_MANAGER_H
