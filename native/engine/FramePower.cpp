// SPDX-License-Identifier: GPL-3.0-only
#include <windows.h>
#include <jni.h>
#include <cstdio>

namespace {
void reportError(JNIEnv* env, const char* operation, DWORD error) {
    char message[96];
    std::snprintf(message, sizeof(message), "%s: %lu", operation, error);
    if (auto type = env->FindClass("java/lang/IllegalStateException")) env->ThrowNew(type, message);
}
}

extern "C" JNIEXPORT jboolean JNICALL
Java_io_github_gaboron_spwisland_platform_WindowsEngine_processThrottled(JNIEnv* env, jobject) {
    PROCESS_POWER_THROTTLING_STATE state{PROCESS_POWER_THROTTLING_CURRENT_VERSION, 0, 0};
    if (!GetProcessInformation(GetCurrentProcess(), ProcessPowerThrottling, &state, sizeof(state))) {
        reportError(env, "GetProcessInformation", GetLastError());
        return JNI_FALSE;
    }
    return state.StateMask & PROCESS_POWER_THROTTLING_EXECUTION_SPEED ? JNI_TRUE : JNI_FALSE;
}

// Only change the calling thread, and only for the duration of this frame.
// Preserve both masks to distinguish inherited policy from explicit throttling.
extern "C" JNIEXPORT jlong JNICALL
Java_io_github_gaboron_spwisland_platform_WindowsEngine_enterFramePower(JNIEnv* env, jobject) {
    constexpr ULONG speed = THREAD_POWER_THROTTLING_EXECUTION_SPEED;
    THREAD_POWER_THROTTLING_STATE state{THREAD_POWER_THROTTLING_CURRENT_VERSION, 0, 0};
    if (!GetThreadInformation(GetCurrentThread(), ThreadPowerThrottling, &state, sizeof(state))) {
        reportError(env, "GetThreadInformation", GetLastError());
        return -1;
    }
    if ((state.ControlMask & speed) && !(state.StateMask & speed)) return -1;
    const auto previous = (static_cast<ULONGLONG>(state.ControlMask) << 32) | state.StateMask;
    state.ControlMask |= speed;
    state.StateMask &= ~speed;
    if (!SetThreadInformation(GetCurrentThread(), ThreadPowerThrottling, &state, sizeof(state))) {
        reportError(env, "SetThreadInformation", GetLastError());
        return -1;
    }
    return static_cast<jlong>(previous);
}

extern "C" JNIEXPORT void JNICALL
Java_io_github_gaboron_spwisland_platform_WindowsEngine_restoreFramePower(JNIEnv* env, jobject, jlong previous) {
    if (previous == -1) return;
    THREAD_POWER_THROTTLING_STATE state{THREAD_POWER_THROTTLING_CURRENT_VERSION,
        static_cast<ULONG>(static_cast<ULONGLONG>(previous) >> 32), static_cast<ULONG>(previous)};
    if (!SetThreadInformation(GetCurrentThread(), ThreadPowerThrottling, &state, sizeof(state)))
        reportError(env, "SetThreadInformation(restore)", GetLastError());
}
