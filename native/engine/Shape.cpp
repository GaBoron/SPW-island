// SPDX-License-Identifier: GPL-3.0-only
#include "Skiko.h"
#include <algorithm>
#include <cstdint>

// The command stream uses PathIterator's MOVETO, LINETO, QUADTO, CUBICTO, CLOSE.
extern "C" JNIEXPORT void JNICALL
Java_io_github_gaboron_spwisland_ui_gpu_NativeDraw_append(
        JNIEnv* env, jobject, jobject builder, jobject commands, jint count) {
    using namespace skiko;
    const auto path = api.ptr(env, builder);
    const auto* data = commands ? static_cast<const double*>(env->GetDirectBufferAddress(commands)) : nullptr;
    if (!path || !data || count < 0 || count > env->GetDirectBufferCapacity(commands))
        return fail(env, "Invalid path data");
    const auto type = api.pathBuilderClass;
    if (!type) return fail(env, "Unbound Skiko classes");
    for (int offset = 0; offset < count;) {
        const double verb = data[offset++];
        if (!(verb >= 0 && verb <= 4) || verb != static_cast<int>(verb))
            return fail(env, "Invalid path verb");
        const int code = static_cast<int>(verb);
        constexpr int sizes[] = {2, 2, 4, 6, 0};
        if (count - offset < sizes[code]) return fail(env, "Truncated path");
        float p[6]{};
        for (int i = 0; i < sizes[code]; ++i) p[i] = static_cast<float>(data[offset++]);
        switch (code) {
            case 0: api.moveTo(env, type, path, p[0], p[1]); break;
            case 1: api.lineTo(env, type, path, p[0], p[1]); break;
            case 2: api.quadTo(env, type, path, p[0], p[1], p[2], p[3]); break;
            case 3: api.cubicTo(env, type, path, p[0], p[1], p[2], p[3], p[4], p[5]); break;
            case 4: api.close(env, type, path); break;
        }
    }
}

extern "C" JNIEXPORT void JNICALL
Java_io_github_gaboron_spwisland_ui_gpu_NativeDraw_premultiply(
        JNIEnv* env, jobject, jintArray argb, jbyteArray bgra) {
    const auto count = env->GetArrayLength(argb);
    if (env->GetArrayLength(bgra) != 4LL * count) return skiko::fail(env, "Invalid image dimensions");
    // Copy bounded chunks without pinning either heap array during Skia work.
    constexpr int chunk = 4096;
    jint pixels[chunk];
    for (int offset = 0; offset < count;) {
        const int size = std::min(chunk, count - offset);
        env->GetIntArrayRegion(argb, offset, size, pixels);
        if (env->ExceptionCheck()) return;
        for (int i = 0; i < size; ++i) {
            const auto pixel = static_cast<uint32_t>(pixels[i]);
            const auto alpha = pixel >> 24;
            const auto rb = (pixel & 0x00ff00ffu) * alpha;
            const auto g = ((pixel >> 8) & 0xffu) * alpha;
            const auto premulRb = ((rb + 0x00010001u + ((rb >> 8) & 0x00ff00ffu)) >> 8) & 0x00ff00ffu;
            const auto premulG = (g + 1u + (g >> 8)) & 0xff00u;
            pixels[i] = static_cast<jint>((pixel & 0xff000000u) | premulRb | premulG);
        }
        env->SetByteArrayRegion(bgra, offset * 4, size * 4, reinterpret_cast<jbyte*>(pixels));
        if (env->ExceptionCheck()) return;
        offset += size;
    }
}

// The playback strip and queue share a short list of positioned paths. Kotlin
// retains the objects through the call and owns hit-testing and layout.
extern "C" JNIEXPORT void JNICALL
Java_io_github_gaboron_spwisland_ui_gpu_NativeDraw_parts(
        JNIEnv* env, jobject, jobject canvas, jobjectArray paths, jfloatArray offsets,
        jintArray colors, jint count, jfloat alpha, jlong handle) {
    using namespace skiko;
    constexpr int limit = 64;
    if (!handle) return fail(env, "Closed control brushes");
    const auto target = api.ptr(env, canvas), brush = reinterpret_cast<Brushes*>(handle)->solid;
    if (!target || !brush || count < 0 || count > limit || env->GetArrayLength(paths) < count ||
        env->GetArrayLength(offsets) < count * 2 || env->GetArrayLength(colors) < count)
        return fail(env, "Invalid control batch");
    jfloat positions[limit * 2];
    jint argb[limit];
    env->GetFloatArrayRegion(offsets, 0, count * 2, positions);
    if (env->ExceptionCheck()) return;
    env->GetIntArrayRegion(colors, 0, count, argb);
    if (env->ExceptionCheck()) return;
    const auto canvasType = api.canvasClass;
    const auto paintType = api.paintClass;
    if (!canvasType || !paintType) return fail(env, "Unbound Skiko classes");
    for (int i = 0; i < count; ++i) {
        auto ref = env->GetObjectArrayElement(paths, i);
        if (!ref) return fail(env, "Missing control path");
        const auto path = api.ptr(env, ref);
        if (!path) return fail(env, "Closed control path");
        if (!i || argb[i] != argb[i - 1]) {
            const auto rgb = static_cast<unsigned>(argb[i]);
            api.color(env, paintType, brush, ((rgb >> 16) & 255) / 255.f, ((rgb >> 8) & 255) / 255.f,
                      (rgb & 255) / 255.f, (rgb >> 24) / 255.f * alpha, 0);
        }
        const auto save = api.save(env, canvasType, target);
        api.translate(env, canvasType, target, positions[i * 2], positions[i * 2 + 1]);
        api.draw(env, canvasType, target, path, brush);
        api.restore(env, canvasType, target, save);
        env->DeleteLocalRef(ref);
    }
}
