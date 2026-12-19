// SPDX-License-Identifier: GPL-3.0-only
#include "Skiko.h"
#include <algorithm>
#include <climits>
#include <cmath>

namespace {
using skiko::api;

double progress(jlong time, jlong start, jlong end) noexcept {
    if (time < start) return 0;
    if (end <= start || time >= end) return 1;
    return static_cast<double>(static_cast<unsigned long long>(time) - start) /
           static_cast<double>(static_cast<unsigned long long>(end) - start);
}

struct Scene {
    JNIEnv* env;
    jclass canvasType;
    jclass paintType;
    jlong canvas, solid, glow, outline;
    float size, alpha;
    jint tint;

    void color(jlong paint, jint rgb, float opacity) const {
        api.color(env, paintType, paint, ((rgb >> 16) & 255) / 255.f,
                  ((rgb >> 8) & 255) / 255.f, (rgb & 255) / 255.f, opacity * alpha, 0);
    }

    void halo(jlong path, int opacity, float width) const {
        if (opacity <= 0) return;
        color(glow, tint, opacity / 255.f);
        api.width(env, paintType, glow, std::max(width, 1.f));
        api.draw(env, canvasType, canvas, path, glow);
    }

    void draw(jlong path, jlong fill, float x, float y, float cx, float cy,
              float scale, double emphasis) const {
        // Preserve the transform order and float rounding of Skia's original canvas commands.
        const auto save = api.save(env, canvasType, canvas);
        api.translate(env, canvasType, canvas, x, y);
        if (scale != 1) api.scale(env, canvasType, canvas, scale, scale);
        api.translate(env, canvasType, canvas, -cx, -cy);
        if (emphasis > .001) {
            const double strength = std::min(emphasis, 1.);
            halo(path, static_cast<int>(strength * 58), size * .16f);
            halo(path, static_cast<int>(strength * 124), size * .06f);
        }
        if (outline) api.draw(env, canvasType, canvas, path, outline);
        api.draw(env, canvasType, canvas, path, fill);
        api.restore(env, canvasType, canvas, save);
    }
};
}

// A lightweight fill follows the first unfinished word. Scrolling follows
// the last nonempty word that has actually progressed, including instant cells.
extern "C" JNIEXPORT jint JNICALL
Java_io_github_gaboron_spwisland_ui_LyricTextPlacement_activeWord(
        JNIEnv* env, jobject, jobject timings, jlong time, jboolean lightweight, jdoubleArray output) {
    const auto* cells = static_cast<const jlong*>(env->GetDirectBufferAddress(timings));
    const jlong length = env->GetDirectBufferCapacity(timings);
    if (!cells || length < 3 || length % 3 || length > INT_MAX || !output || env->GetArrayLength(output) < 3) {
        skiko::fail(env, "Invalid word placement buffers");
        return -1;
    }
    const int count = static_cast<int>(length / 3);
    for (int n = 0; n < count; ++n) {
        const int i = lightweight ? n : count - 1 - n;
        const auto* word = cells + i * 3;
        const auto start = i ? word[-1] : 0;
        const auto end = word[2];
        const auto fraction = progress(time, word[0], word[1]);
        if (lightweight ? time >= word[0] && time >= word[1] : end <= start || fraction <= 0) continue;
        const jdouble result[] = {static_cast<double>(start), static_cast<double>(end), fraction};
        env->SetDoubleArrayRegion(output, 0, 3, result);
        return i;
    }
    return -1;
}

extern "C" JNIEXPORT void JNICALL
Java_io_github_gaboron_spwisland_ui_gpu_NativeDraw_glyphs(
        JNIEnv* env, jobject, jobject canvas, jobject resources, jobjectArray paths,
        jobject layout, jobject timings, jobject poses, jint count,
        jlong time, jfloat size, jfloat left, jfloat right, jboolean ltr,
        jint text, jint dim, jint tint, jfloat alpha, jobject solid, jobject glow, jobject outline, jobject clipSource, jobjectArray clippedInk) {
    using namespace skiko;
    const int capacity = env->GetArrayLength(paths);
    const auto source = api.ptr(env, clipSource);
    if (clipSource && (!source || count != capacity || !clippedInk || env->GetArrayLength(clippedInk) != count))
        return fail(env, "Invalid timed clip");
    const int clusters = capacity;
    if (count < 1 || count > 512 || clusters > 512 ||
        env->GetDirectBufferCapacity(timings) < count * 4 ||
        env->GetDirectBufferCapacity(layout) < count * 2 + (source ? 0 : clusters * 4) ||
        (!source && (!poses || env->GetDirectBufferCapacity(poses) < clusters * 4)))
        return fail(env, "Invalid lyric buffers");
    const auto* words = static_cast<const jlong*>(env->GetDirectBufferAddress(timings));
    const auto* bounds = static_cast<const double*>(env->GetDirectBufferAddress(layout));
    const auto* posesData = poses ? static_cast<const double*>(env->GetDirectBufferAddress(poses)) : nullptr;
    if (!words || !bounds || (!source && !posesData)) return fail(env, "Expected direct lyric buffers");
    auto canvasType = env->FindClass("org/jetbrains/skia/CanvasKt");
    if (!canvasType) return;
    auto paintType = env->FindClass("org/jetbrains/skia/PaintKt");
    if (!paintType) return;
    const Scene scene{env, canvasType, paintType, api.ptr(env, canvas), api.ptr(env, solid),
                      api.ptr(env, glow), api.ptr(env, outline), size, alpha, tint};
    if (!scene.canvas || !scene.solid || !scene.glow || (outline && !scene.outline))
        return fail(env, "Closed lyric resources");

    const auto* extents = bounds + count * 2;
    int index = 0;
    jint lastColor = 0;
    bool initialized = false;
    for (int i = 0; i < count; ++i, words += 4, bounds += 2) {
        if (words[2] < 0 || words[2] > clusters - index) return fail(env, "Invalid cluster count");
        const int end = index + static_cast<int>(words[2]);
        jlong fill = 0;
        for (; index < end; ++index) {
            const auto* ink = source ? nullptr : extents + index * 4;
            const auto* pose = source ? nullptr : posesData + index * 4;
            float x = 0, cx = 0, scale = 1;
            if (source) {
                if (bounds[0] + bounds[1] < left - 2 || bounds[0] > right + 2) continue;
            } else {
                x = static_cast<float>(pose[0] * size + ink[0]);
                cx = static_cast<float>(ink[0]);
                scale = static_cast<float>(pose[2]);
                // Include ink overhang and glow, not just the advance of a character.
                const float pad = std::max(1.f, size * .08f) * scale + 2.f;
                if (x + (ink[3] - cx) * scale < left - pad ||
                    x + (ink[2] - cx) * scale > right + pad) continue;
            }

            if (!fill) {
                const double p = progress(time, words[0], words[1]);
                if (p <= 0 || p >= 1) {
                    const auto color = p <= 0 ? dim : text;
                    if (!initialized || color != lastColor) {
                        scene.color(scene.solid, color, (static_cast<unsigned>(color) >> 24u) / 255.f);
                        lastColor = color;
                        initialized = true;
                    }
                    fill = scene.solid;
                } else {
                    const double extent = bounds[1] * p;
                    const float boundary = static_cast<float>(ltr ? bounds[0] + extent : bounds[0] + bounds[1] - extent);
                    const float half = std::max(.01f, static_cast<float>(std::min(size * .45, bounds[1] * .6))) / 2;
                    auto paint = env->CallObjectMethod(resources, api.gradient, boundary - half, boundary + half,
                                                       ltr ? text : dim, ltr ? dim : text, alpha);
                    if (env->ExceptionCheck()) return;
                    fill = api.ptr(env, paint);
                    env->DeleteLocalRef(paint);
                    if (!fill) return fail(env, "Missing gradient");
                }
            }
            auto ref = env->GetObjectArrayElement(paths, index);
            if (!ref) return fail(env, "Missing glyph path");
            const auto path = api.ptr(env, ref);
            if (!path) return fail(env, "Closed glyph path");
            if (source) {
                auto selected = env->GetObjectArrayElement(clippedInk, index);
                if (env->ExceptionCheck()) return;
                const auto part = selected ? api.ptr(env, selected) : source;
                if (!part) return fail(env, "Closed clip source");
                const auto save = api.save(env, canvasType, scene.canvas);
                api.clip(env, canvasType, scene.canvas, path, 1, JNI_TRUE); // ClipMode.INTERSECT
                api.draw(env, canvasType, scene.canvas, part, fill);
                api.restore(env, canvasType, scene.canvas, save);
                if (selected) env->DeleteLocalRef(selected);
            } else {
                scene.draw(path, fill, x, static_cast<float>(pose[1] * size + ink[1]),
                           cx, static_cast<float>(ink[1]), scale, pose[3]);
            }
            env->DeleteLocalRef(ref);
        }
    }
    if (index != clusters) fail(env, "Mismatched glyph paths");
}
