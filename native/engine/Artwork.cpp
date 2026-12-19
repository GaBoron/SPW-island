// SPDX-License-Identifier: GPL-3.0-only
#include <jni.h>
#include <algorithm>
#include <array>
#include <cstdint>

namespace {
struct Average {
    std::int64_t r = 0, g = 0, b = 0;
    int count = 0;
    void add(int red, int green, int blue) {
        r += red;
        g += green;
        b += blue;
        ++count;
    }
    jint color() const {
        if (!count) return 0; // An opaque result always has a nonzero alpha byte.
        return static_cast<jint>(0xff000000u | ((r / count) << 16) | ((g / count) << 8) | (b / count));
    }
};

struct Palette {
    std::array<Average, 12> families{};
    Average neutral, all;

    void visit(jint pixel) {
        if (pixel >= 0) return; // ARGB alpha below 128.
        const int r = (pixel >> 16) & 255, g = (pixel >> 8) & 255, b = pixel & 255;
        all.add(r, g, b);
        const int high = std::max({r, g, b});
        const float brightness = high / 255.f;
        if (brightness < .08f) return;
        const float span = static_cast<float>(high - std::min({r, g, b}));
        const float saturation = span / high;
        if (brightness > .92f && saturation < .12f) return;
        neutral.add(r, g, b);
        if (saturation < .12f) return;

        // Keep the float operation order at hue boundaries. Red straddles 0 and 1.
        const float rc = (high - r) / span, gc = (high - g) / span, bc = (high - b) / span;
        float hue = (high == r ? bc - gc : high == g ? 2.f + rc - bc : 4.f + gc - rc) / 6.f;
        if (hue < 0) hue += 1.f;
        families[static_cast<int>(hue * 12 + .5f) % 12].add(r, g, b);
    }

    jint dominant() const {
        const Average* best = nullptr;
        for (const auto& family : families)
            if (family.count && (!best || family.count > best->count)) best = &family;
        return best ? best->color() : neutral.count ? neutral.color() : all.color();
    }
};
}

extern "C" JNIEXPORT jint JNICALL
Java_io_github_gaboron_spwisland_platform_LocalTrackMetadata_dominant(
        JNIEnv* env, jobject, jintArray pixels) {
    Palette palette;
    std::array<jint, 1024> batch;
    const auto count = env->GetArrayLength(pixels);
    for (jsize offset = 0; offset < count;) {
        const auto n = std::min(count - offset, static_cast<jsize>(batch.size()));
        env->GetIntArrayRegion(pixels, offset, n, batch.data());
        if (env->ExceptionCheck()) return 0;
        for (jsize i = 0; i < n; ++i) palette.visit(batch[i]);
        offset += n;
    }
    return palette.dominant();
}
