// SPDX-License-Identifier: GPL-3.0-only
#pragma once
#include <algorithm>
#include <array>
#include <cmath>
#include <complex>
#include <cstdint>
#include <numbers>

namespace audio {
using Bands = std::array<float, 4>;

// Compare short low-frequency peaks before display normalization. A strong
// onset must stand out from both the preceding 23 ms and the rest of the mix.
template<int size>
class BassImpact {
    using Complex = std::complex<double>;
    // Two Butterworth sections at 140 Hz isolate the kick without a second FFT.
    // Filter both channels independently so opposite phases cannot cancel.
    struct LowPass {
        double b, a1, a2;
        Complex z1{}, z2{};

        explicit LowPass(double q) {
            const double w = 2 * std::numbers::pi * 140 / 44100;
            const double alpha = std::sin(w) / (2 * q);
            b = (1 - std::cos(w)) / (2 * (1 + alpha));
            a1 = -2 * std::cos(w) / (1 + alpha);
            a2 = (1 - alpha) / (1 + alpha);
        }

        Complex filter(Complex x) noexcept {
            const auto y = b * x + z1;
            z1 = (2 * b) * x - a1 * y + z2;
            z2 = b * x - a2 * y;
            return y;
        }
    };
    LowPass first{.5411961}, second{1.306563};
    double bassEnergy = 0;
    static constexpr int slice = 512;
    static_assert(size % slice == 0);
    std::array<double, size / slice> bass{};
    double earlierBass = -1;
    double previousBass = -1;
    float pendingImpact = 0;

public:
    void push(Complex sample, int index) noexcept {
        bassEnergy = std::max(bassEnergy, std::norm(second.filter(first.filter(sample))));
        if ((index + 1) % slice == 0) {
            bass[index / slice] = std::sqrt(bassEnergy / 2) / 32768;
            bassEnergy = 0;
        }
    }

    void finish(double mixLevel) noexcept {
        // 12 ms unwindowed peaks retain attacks at the Hann window boundary.
        // Require both prominence in the mix and a sharp rise, never a cooldown.
        // The absolute floor ignores near-silence. Relative gates are expressed
        // in units of the strongest band RMS, before display compression.
        const double scale = std::max(.016, mixLevel);
        for (const double energy : bass) {
            const double rise = (energy - std::max(previousBass, earlierBass)) / scale;
            if (previousBass >= 0 && energy >= 1.05 * scale && rise > .60) {
                const double strength = std::min(1., .8 + (rise - .60));
                pendingImpact = std::max(pendingImpact, static_cast<float>(strength));
            }
            earlierBass = previousBass;
            previousBass = energy;
        }
    }

    void clearTail() noexcept {
        first.z1 = first.z2 = second.z1 = second.z2 = {};
    }

    // Keep a short attack even when several audio windows arrive in one read.
    float takeImpact() noexcept {
        const float impact = pendingImpact;
        pendingImpact = 0;
        return impact;
    }
};

// A complex FFT packs stereo into a single transform. Adding mirrored bin
// powers cancels cross terms, preserving music with opposite channel phases.
class Spectrum {
    static constexpr int size = 2048;
    static constexpr double frameSeconds = size / 44100.;
    static constexpr double noiseFloor = .0003;
    using Complex = std::complex<double>;
    std::array<Complex, size> samples{};
    std::array<Complex, size / 2> roots{};
    std::array<double, size> window{};
    int used = 0;
    double reference = 0, silence = 0;
    BassImpact<size> impact;

    void transform() noexcept {
        for (int i = 1, j = 0; i < size; ++i) {
            int bit = size / 2;
            for (; j & bit; bit >>= 1) j ^= bit;
            j ^= bit;
            if (i < j) std::swap(samples[i], samples[j]);
        }
        for (int n = 2; n <= size; n *= 2) {
            for (int start = 0; start < size; start += n) {
                for (int j = 0; j < n / 2; ++j) {
                    auto& even = samples[start + j];
                    auto& odd = samples[start + j + n / 2];
                    const auto value = odd * roots[j * (size / n)];
                    odd = even - value;
                    even += value;
                }
            }
        }
    }

    Bands levels() noexcept {
        constexpr int edges[] = {40, 250, 1000, 4000, 16000};
        constexpr double windowPower = 3. * (size - 1) / 8;
        auto bin = [](int hz) { return (hz * size + 44099) / 44100; };
        std::array<double, 4> rms{};
        for (int band = 0; band < 4; ++band) {
            double power = 0;
            for (int k = bin(edges[band]); k < bin(edges[band + 1]); ++k)
                power += std::norm(samples[k]) + std::norm(samples[size - k]);
            rms[band] = std::sqrt(power / (2 * size * windowPower));
        }
        const double peak = *std::max_element(rms.begin(), rms.end());
        impact.finish(std::max(peak, reference));
        if (peak < noiseFloor) {
            silence += frameSeconds;
            if (silence >= .5) {
                reference = 0;
                // Avoid denormal filter tails during long digital silence.
                impact.clearTail();
            }
            return {};
        }
        silence = 0;
        const double target = std::max(.004, peak);
        const double seconds = target > reference ? .25 : 4.;
        if (!reference) reference = target;
        else reference += (target - reference) * (1 - std::exp(-frameSeconds / seconds));
        Bands result{};
        for (int i = 0; i < 4; ++i) {
            if (rms[i] >= noiseFloor)
                result[i] = static_cast<float>(1 - std::exp(-std::pow(rms[i] / (reference * 1.25), 1.2)));
        }
        return result;
    }

public:
    Spectrum() {
        constexpr double tau = 2 * std::numbers::pi;
        for (int i = 0; i < size; ++i)
            window[i] = (.5 - .5 * std::cos(tau * i / (size - 1))) / 32768;
        for (int i = 0; i < size / 2; ++i)
            roots[i] = std::polar(1., -tau * i / size);
    }

    void reset() noexcept {
        used = 0;
        silence = reference = 0;
        impact = {};
    }

    float takeImpact() noexcept { return impact.takeImpact(); }

    // Keep the latest complete window when WASAPI hands back a burst of packets.
    bool push(const int16_t* stereo, unsigned frames, Bands& output) noexcept {
        bool changed = false;
        for (unsigned i = 0; i < frames; ++i) {
            const auto sample = stereo ? Complex(stereo[2 * i], stereo[2 * i + 1]) : Complex{};
            samples[used] = sample * window[used];
            impact.push(sample, used);
            if (++used == size) {
                used = 0;
                transform();
                output = levels();
                changed = true;
            }
        }
        return changed;
    }
};
}
