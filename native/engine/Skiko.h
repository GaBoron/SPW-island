// SPDX-License-Identifier: GPL-3.0-only
#pragma once
#include <jni.h>

// The plugin pins Skiko 0.150.1. Only use its exported JNI functions, never
// reinterpret the internals of a SkCanvas, SkPath or SkPaint.
namespace skiko {
struct Api {
    jfieldID pointer{};
    jmethodID gradient{};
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

// Published by NativeDraw's class initializer. No JNI references are retained.
extern const Api& api;
inline void fail(JNIEnv* env, const char* message) {
    if (!env->ExceptionCheck()) {
        if (auto type = env->FindClass("java/lang/IllegalStateException")) env->ThrowNew(type, message);
    }
}
}
