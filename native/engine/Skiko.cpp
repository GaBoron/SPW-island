// SPDX-License-Identifier: GPL-3.0-only
#include <windows.h>
#include "Skiko.h"
#include <bit>
#include <cstdio>
#include <cstring>

namespace skiko {
static Api bindings{};
const Api& api = bindings;

template<typename Function>
bool resolve(JNIEnv* env, HMODULE module, Function& target, const char* owner,
             const char* prefix, const char* name, const char* signature) {
    char buffer[128];
    const bool impl = std::strncmp(owner, "impl/", 5) == 0;
    std::snprintf(buffer, sizeof(buffer), "org/jetbrains/skia/%s%s", owner, impl ? "" : "Kt");
    auto type = env->FindClass(buffer);
    if (!type) return false;
    std::snprintf(buffer, sizeof(buffer), "%s_n%s", prefix, name);
    if (!env->GetStaticMethodID(type, buffer, signature)) return false;
    env->DeleteLocalRef(type);
    if (impl) std::snprintf(buffer, sizeof(buffer), "Java_org_jetbrains_skia_impl_%s__1n%s", owner + 5, name);
    else std::snprintf(buffer, sizeof(buffer), "Java_org_jetbrains_skia_%sKt_%s_1n%s", owner, prefix, name);
    target = std::bit_cast<Function>(GetProcAddress(module, buffer));
    if (!target) fail(env, buffer);
    return target != nullptr;
}
}

extern "C" JNIEXPORT void JNICALL
Java_io_github_gaboron_spwisland_ui_gpu_NativeDraw_bind(JNIEnv* env, jobject, jlong drawPath) {
    using namespace skiko;
    // Resolve siblings by handle, not DLL name: multiple SPW plugins may use Skiko.
    HMODULE dll{};
    if (!GetModuleHandleExW(GET_MODULE_HANDLE_EX_FLAG_FROM_ADDRESS | GET_MODULE_HANDLE_EX_FLAG_UNCHANGED_REFCOUNT,
            reinterpret_cast<LPCWSTR>(drawPath), &dll)) return fail(env, "Missing Skiko module");
    Api next{};
    auto base = env->FindClass("org/jetbrains/skia/impl/Native");
    if (!base || !(next.pointer = env->GetFieldID(base, "_ptr", "J"))) return;
    jlong (JNICALL *paintFinalizer)(JNIEnv*, jclass);
    jlong (JNICALL *shaderFinalizer)(JNIEnv*, jclass);
    if (!resolve(env, dll, next.makePaint, "Paint", "Paint", "Make", "()J") ||
        !resolve(env, dll, paintFinalizer, "Paint", "Paint", "GetFinalizer", "()J") ||
        !resolve(env, dll, shaderFinalizer, "impl/RefCnt", "", "GetFinalizer", "()J") ||
        !resolve(env, dll, next.release, "impl/Managed", "", "InvokeFinalizer", "(JJ)V") ||
        !resolve(env, dll, next.antiAlias, "Paint", "", "SetAntiAlias", "(JZ)V") ||
        !resolve(env, dll, next.mode, "Paint", "", "SetMode", "(JI)V") ||
        !resolve(env, dll, next.cap, "Paint", "", "SetStrokeCap", "(JI)V") ||
        !resolve(env, dll, next.join, "Paint", "", "SetStrokeJoin", "(JI)V") ||
        !resolve(env, dll, next.shader, "Paint", "", "SetShader", "(JJ)V") ||
        !resolve(env, dll, next.linear, "Shader", "", "MakeLinearGradient",
            "(FFFFLjava/lang/Object;JLjava/lang/Object;IIIIILjava/lang/Object;)J") ||
        !resolve(env, dll, next.save, "Canvas", "", "Save", "(J)I") ||
        !resolve(env, dll, next.restore, "Canvas", "", "RestoreToCount", "(JI)V") ||
        !resolve(env, dll, next.translate, "Canvas", "", "Translate", "(JFF)V") ||
        !resolve(env, dll, next.scale, "Canvas", "", "Scale", "(JFF)V") ||
        !resolve(env, dll, next.clip, "Canvas", "", "ClipPath", "(JJIZ)V") ||
        !resolve(env, dll, next.draw, "Canvas", "", "DrawPath", "(JJJ)V") ||
        !resolve(env, dll, next.color, "Paint", "", "SetColor4f", "(JFFFFJ)V") ||
        !resolve(env, dll, next.width, "Paint", "", "SetStrokeWidth", "(JF)V") ||
        !resolve(env, dll, next.moveTo, "PathBuilder", "PathBuilder", "MoveTo", "(JFF)V") ||
        !resolve(env, dll, next.lineTo, "PathBuilder", "PathBuilder", "LineTo", "(JFF)V") ||
        !resolve(env, dll, next.quadTo, "PathBuilder", "PathBuilder", "QuadTo", "(JFFFF)V") ||
        !resolve(env, dll, next.cubicTo, "PathBuilder", "PathBuilder", "CubicTo", "(JFFFFFF)V") ||
        !resolve(env, dll, next.close, "PathBuilder", "PathBuilder", "ClosePath", "(J)V")) return;
    auto paintClass = env->FindClass("org/jetbrains/skia/PaintKt");
    if (!paintClass) return;
    auto refClass = env->FindClass("org/jetbrains/skia/impl/RefCnt");
    if (!refClass) return;
    next.paintFinalizer = paintFinalizer(env, paintClass);
    next.shaderFinalizer = shaderFinalizer(env, refClass);
    if (!next.paintFinalizer || !next.shaderFinalizer) return fail(env, "Missing Skiko finalizer");
    bindings = next;
}
