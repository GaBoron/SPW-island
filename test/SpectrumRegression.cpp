// SPDX-License-Identifier: GPL-3.0-only
#include "../native/engine/Spectrum.h"
#include <cassert>
#include <cstdio>

// A steady bass bed with upper-bass and midrange accompaniment. Sweep kick
// placement through an FFT window, including hits straddling its boundary.
static void checkImpacts() {
    constexpr int size = 2048;
    constexpr double tau = 2 * std::numbers::pi;
    audio::Spectrum spectrum;
    audio::Bands levels{};
    std::array<int16_t, size * 2> pcm{};
    for (int offset = 0; offset < size; offset += 128) {
        spectrum.reset();
        int hits = 0;
        float weakest = 1;
        for (int frame = 0; frame < 28; ++frame) {
            for (int i = 0; i < size; ++i) {
                const int sample = frame * size + i;
                const double t = sample / 44100.;
                double value = 3200 * std::sin(tau * 96 * t) + 4400 * std::sin(tau * 646 * t);
                if (frame >= 4 && frame < 8) value += 13000 * std::sin(tau * 210 * t);
                if (frame == 2) value += 900 * std::sin(tau * 70 * t);
                const int since = sample - 12 * size - offset;
                if (since >= 0 && since < 10 * size) {
                    const double age = (since % (2 * size)) / 44100.;
                    value += 21000 * std::exp(-age * 23) * std::sin(tau * (95 - 240 * age) * age);
                }
                pcm[i * 2] = pcm[i * 2 + 1] = static_cast<int16_t>(value);
            }
            assert(spectrum.push(pcm.data(), size, levels));
            const float impact = spectrum.takeImpact();
            assert(spectrum.takeImpact() == 0);
            if (impact > 0) {
                assert(frame >= 12 && frame < 22 && (frame - 12) / 2 == hits);
                ++hits;
                weakest = std::min(weakest, impact);
            }
        }
        assert(hits == 5 && weakest >= .8f);
    }
}

int main() {
    checkImpacts();
    std::puts("80 kick attacks across 16 offsets, sustained bass and weak accents passed");
    audio::Spectrum spectrum;
    audio::Bands levels{};
    std::array<int16_t, 4096> pcm{};
    constexpr int frequencies[] = {129, 646, 2003, 8000};
    for (int band = 0; band < 4; ++band) {
        for (int phase : {-1, 1}) {
            spectrum.reset();
            for (int i = 0; i < 2048; ++i) {
                const double t = i / 44100.;
                pcm[i * 2] = static_cast<int16_t>(16000 * std::sin(2 * std::numbers::pi * frequencies[band] * t));
                pcm[i * 2 + 1] = static_cast<int16_t>(pcm[i * 2] * phase);
            }
            assert(!spectrum.push(pcm.data(), 441, levels));
            assert(spectrum.push(pcm.data() + 882, 2048 - 441, levels));
            for (int i = 0; i < 4; ++i) {
                if (i == band) assert(levels[i] > .52f && levels[i] < .55f);
                else assert(levels[i] < .001f);
            }
        }
    }
    for (auto& sample : pcm) sample /= 8;
    assert(spectrum.push(pcm.data(), 2048, levels) && levels.back() < .1f);
    assert(spectrum.push(nullptr, 12 * 2048, levels) && levels == audio::Bands{});
    assert(spectrum.push(pcm.data(), 2048, levels) && levels.back() > .52f);
    assert(!spectrum.push(pcm.data(), 2047, levels));
    spectrum.reset();
    assert(!spectrum.push(pcm.data(), 1, levels));
    std::puts("Four bands, stereo phase, packet boundaries, adaptation, silence and reset passed");
}
