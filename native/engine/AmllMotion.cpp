// SPDX-License-Identifier: AGPL-3.0-only
// 2026-12-19: GaBoron adapted the Kotlin AmllMotion sampler for batched C++ evaluation.
// AMLL contributors, lyric-line.ts at 58ccd3ffae7ec4e9a6d1cdb0dd88ac8c767f68a8.
// See THIRD_PARTY_NOTICES.md.
#include <jni.h>
#include <algorithm>
#include <cmath>
#include <numbers>

namespace {
double unit(double x) noexcept {
    return std::clamp(x, 0.0, 1.0);
}

double curve(double t, double a, double b) noexcept {
    const double s = 1 - t;
    return 3 * (s * s) * t * a + 3 * s * t * t * b + t * t * t;
}

double bezier(double x, double x1, double y1) noexcept {
    if (x <= 0) return 0;
    if (x >= 1) return 1;
    double low = 0, high = 1;
    for (int i = 0; i < 18; ++i) {
        const double t = (low + high) / 2;
        if (curve(t, x1, .58) < x) low = t;
        else high = t;
    }
    return curve((low + high) / 2, y1, 1);
}

// Keep JVM long subtraction semantics, including for untrusted extreme timestamps.
double delta(jlong a, jlong b) noexcept {
    return static_cast<double>(static_cast<jlong>(static_cast<unsigned long long>(a) - b));
}

void sampleWord(double* poses, double elapsed, double duration, int count, bool last, bool longTone) noexcept {
    duration = std::max(1000.0, duration);
    const double lift = -.05 * bezier(elapsed / duration, 0, 0);
    double amount = 0, blur = 0;
    if (longTone) {
        const auto strength = [](double ratio) {
            return ratio > 1 ? std::sqrt(ratio) : ratio * ratio * ratio;
        };
        amount = std::min(1.2, strength(duration / 2000) * .6 * (last ? 1.6 : 1.));
        blur = std::min(.8, strength(duration / 3000) * .5 * (last ? 1.5 : 1.));
        if (last) duration *= 1.2;
    }
    for (int i = 0; i < count; ++i, poses += 5) {
        double emphasis = 0, floating = 0;
        if (longTone) {
            const double local = elapsed - duration / 2.5 / count * i;
            const double p = unit(local / duration);
            floating = std::sin(unit((local + 400) / (duration * 1.4)) * std::numbers::pi) * .05;
            emphasis = p < .5 ? bezier(p * 2, .2, .4) : 1 - bezier((p - .5) * 2, .3, 0);
        }
        poses[0] = -emphasis * .03 * amount * (count / 2.0 - i);
        poses[1] = lift - emphasis * .025 * amount - floating;
        poses[2] = 1 + emphasis * .1 * amount;
        poses[3] = emphasis * blur;
        poses[4] = blur * .3;
    }
}
}

// Direct LongBuffer input and DoubleBuffer output, in native byte order.
// No JVM references or buffer pointers survive the call.
extern "C" JNIEXPORT jint JNICALL
Java_io_github_gaboron_spwisland_platform_WindowsEngine_sampleMotion(
        JNIEnv* env, jobject, jobject input, jint words, jlong time, jobject output) {
    if (!input || !output || words <= 0 || words > 512 ||
        env->GetDirectBufferCapacity(input) < words * 4) return -1;
    const auto capacity = env->GetDirectBufferCapacity(output) / 5;
    const auto* data = static_cast<const jlong*>(env->GetDirectBufferAddress(input));
    auto* poses = static_cast<double*>(env->GetDirectBufferAddress(output));
    if (!data || !poses) return -1;
    int total = 0;
    for (int i = 0; i < words; ++i, data += 4) {
        const jlong clusters = data[2];
        if (clusters < 0 || clusters > 512 - total || clusters > capacity - total) return -1;
        const int count = static_cast<int>(clusters);
        sampleWord(poses + total * 5, delta(time, data[0]), delta(data[1], data[0]),
            count, i + 1 == words, data[3] != 0);
        total += count;
    }
    return total;
}
