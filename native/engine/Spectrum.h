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
        if (peak < noiseFloor) {
            silence += frameSeconds;
            if (silence >= .5) reference = 0;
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
    }

    // Keep the latest complete window when WASAPI hands back a burst of packets.
    bool push(const int16_t* stereo, unsigned frames, Bands& output) noexcept {
        bool changed = false;
        for (unsigned i = 0; i < frames; ++i) {
            samples[used] = stereo ? Complex(stereo[2 * i], stereo[2 * i + 1]) * window[used] : Complex{};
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
