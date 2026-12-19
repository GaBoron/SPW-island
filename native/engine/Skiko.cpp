// SPDX-License-Identifier: GPL-3.0-only
#include <windows.h>
#include "Skiko.h"
#include <bit>
#include <cstdio>

namespace skiko {
static Api bindings{};
const Api& api = bindings;

template<typename Function>
bool resolve(JNIEnv* env, HMODULE module, Function& target, const char* owner,
             const char* prefix, const char* name, const char* signature) {
    char buffer[128];
    std::snprintf(buffer, sizeof(buffer), "org/jetbrains/skia/%sKt", owner);
    auto type = env->FindClass(buffer);
    if (!type) return false;
    std::snprintf(buffer, sizeof(buffer), "%s_n%s", prefix, name);
    if (!env->GetStaticMethodID(type, buffer, signature)) return false;
    std::snprintf(buffer, sizeof(buffer), "Java_org_jetbrains_skia_%sKt_%s_1n%s", owner, prefix, name);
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
    auto resources = env->FindClass("io/github/gaboron/spwisland/ui/gpu/IslandGpuResources");
    if (!resources || !(next.gradient = env->GetMethodID(resources, "karaokeGradient",
            "(FFIIF)Lorg/jetbrains/skia/Paint;"))) return;
    if (!resolve(env, dll, next.save, "Canvas", "", "Save", "(J)I") ||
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
    bindings = next;
}
