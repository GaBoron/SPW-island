// SPDX-License-Identifier: GPL-3.0-only
#pragma once
#include <jni.h>

// The plugin pins Skiko 0.150.1. Only use its exported JNI functions, never
// reinterpret the internals of a SkCanvas, SkPath or SkPaint.
namespace skiko {
struct Api {
    jfieldID pointer{};
    jlong paintFinalizer{}, shaderFinalizer{};
    jlong (JNICALL *makePaint)(JNIEnv*, jclass);
    void (JNICALL *release)(JNIEnv*, jclass, jlong, jlong);
    void (JNICALL *antiAlias)(JNIEnv*, jclass, jlong, jboolean);
    void (JNICALL *mode)(JNIEnv*, jclass, jlong, jint);
    void (JNICALL *cap)(JNIEnv*, jclass, jlong, jint);
    void (JNICALL *join)(JNIEnv*, jclass, jlong, jint);
    void (JNICALL *shader)(JNIEnv*, jclass, jlong, jlong);
    jlong (JNICALL *linear)(JNIEnv*, jclass, jfloat, jfloat, jfloat, jfloat, jobject, jlong,
                            jobject, jint, jint, jint, jint, jint, jobject);
    jint (JNICALL *save)(JNIEnv*, jclass, jlong);
    void (JNICALL *restore)(JNIEnv*, jclass, jlong, jint);
    void (JNICALL *translate)(JNIEnv*, jclass, jlong, jfloat, jfloat);
    void (JNICALL *scale)(JNIEnv*, jclass, jlong, jfloat, jfloat);
    void (JNICALL *clip)(JNIEnv*, jclass, jlong, jlong, jint, jboolean);
    void (JNICALL *draw)(JNIEnv*, jclass, jlong, jlong, jlong);
    void (JNICALL *color)(JNIEnv*, jclass, jlong, jfloat, jfloat, jfloat, jfloat, jlong);
    void (JNICALL *width)(JNIEnv*, jclass, jlong, jfloat);
    void (JNICALL *moveTo)(JNIEnv*, jclass, jlong, jfloat, jfloat);
    void (JNICALL *lineTo)(JNIEnv*, jclass, jlong, jfloat, jfloat);
    void (JNICALL *quadTo)(JNIEnv*, jclass, jlong, jfloat, jfloat, jfloat, jfloat);
    void (JNICALL *cubicTo)(JNIEnv*, jclass, jlong, jfloat, jfloat, jfloat, jfloat, jfloat, jfloat);
    void (JNICALL *close)(JNIEnv*, jclass, jlong);

    jlong ptr(JNIEnv* env, jobject owner) const {
        return owner ? env->GetLongField(owner, pointer) : 0;
    }
};

// Owned by a single drawing scene. No access to Skia object layouts.
struct Brushes {
    jlong solid{}, glow{}, highlight{};
    jfloatArray colors{};
    jlong gradient(JNIEnv* env, jclass paint, float left, float right, jint first, jint last, float opacity) const;
};

// Published once by NativeDraw's class initializer.
extern const Api& api;
inline void fail(JNIEnv* env, const char* message) {
    if (!env->ExceptionCheck()) {
        if (auto type = env->FindClass("java/lang/IllegalStateException")) env->ThrowNew(type, message);
    }
}
}
