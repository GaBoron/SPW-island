// SPDX-License-Identifier: GPL-3.0-only
#include <windows.h>
#include <jni.h>
#include <array>
#include <cwchar>

namespace {
// Shared with NativeOverlay. A zero state indicates a missing or replaced peer.
enum State : jint {
    present = 1, topmost = 2, visible = 4, minimized = 8,
    layered = 16, transparent = 32, hasBounds = 64, sameProcess = 128
};

bool owned(HWND window) {
    DWORD pid = 0;
    return window && GetWindowThreadProcessId(window, &pid) && pid == GetCurrentProcessId();
}

jint stateOf(HWND window) {
    if (!owned(window)) return 0;
    const auto style = GetWindowLongW(window, GWL_EXSTYLE);
    return present | (style & WS_EX_TOPMOST ? topmost : 0) |
        (IsWindowVisible(window) ? visible : 0) | (IsIconic(window) ? minimized : 0) |
        (style & WS_EX_LAYERED ? layered : 0) | (style & WS_EX_TRANSPARENT ? transparent : 0);
}

bool putClass(JNIEnv* env, jobjectArray names, int slot, HWND window) {
    wchar_t name[128]{};
    const int length = GetClassNameW(window, name, static_cast<int>(std::size(name)));
    const auto value = env->NewString(reinterpret_cast<const jchar*>(name), length);
    if (!value) return false;
    env->SetObjectArrayElement(names, slot, value);
    env->DeleteLocalRef(value);
    return !env->ExceptionCheck();
}
}

extern "C" JNIEXPORT void JNICALL
Java_io_github_gaboron_spwisland_platform_NativeOverlay_topmostState(
        JNIEnv* env, jobject, jlong handle, jboolean changed, jintArray output) {
    if (!output || env->GetArrayLength(output) < 4) {
        env->ThrowNew(env->FindClass("java/lang/IllegalArgumentException"), "Missing overlay result");
        return;
    }
    const auto window = reinterpret_cast<HWND>(handle);
    const jint before = stateOf(window);
    const bool restore = (before & (visible | minimized)) != visible;
    jint result[] = {before, before, 0, 0};
    // A healthy topmost peer may legitimately be behind another topmost window.
    if (before && (changed || restore || !(before & topmost))) {
        if (before & minimized) ShowWindow(window, SW_SHOWNOACTIVATE);
        const UINT flags = SWP_NOSIZE | SWP_NOMOVE | SWP_NOACTIVATE | SWP_NOOWNERZORDER |
            (restore ? SWP_SHOWWINDOW : 0);
        SetLastError(ERROR_SUCCESS);
        if (SetWindowPos(window, HWND_TOPMOST, 0, 0, 0, 0, flags)) result[2] = 1;
        else result[3] = static_cast<jint>(GetLastError());
        result[1] = stateOf(window);
    }
    env->SetIntArrayRegion(output, 0, 4, result);
}

extern "C" JNIEXPORT jint JNICALL
Java_io_github_gaboron_spwisland_platform_NativeOverlay_clickThrough(
        JNIEnv*, jobject, jlong handle, jboolean enabled) {
    const auto window = reinterpret_cast<HWND>(handle);
    if (!owned(window)) return ERROR_INVALID_WINDOW_HANDLE;
    SetLastError(ERROR_SUCCESS);
    const auto old = GetWindowLongW(window, GWL_EXSTYLE);
    if (!old && GetLastError()) return static_cast<jint>(GetLastError());
    // AWT uses WS_EX_LAYERED for per-pixel transparency even when unlocked.
    const auto next = enabled ? old | WS_EX_TRANSPARENT | WS_EX_LAYERED : old & ~WS_EX_TRANSPARENT;
    if (next == old) return 0;
    SetLastError(ERROR_SUCCESS);
    return SetWindowLongW(window, GWL_EXSTYLE, next) ? 0 : static_cast<jint>(GetLastError());
}

extern "C" JNIEXPORT jboolean JNICALL
Java_io_github_gaboron_spwisland_platform_NativeOverlay_fullscreen(JNIEnv*, jobject, jlong handle) {
    const auto window = reinterpret_cast<HWND>(handle);
    const auto foreground = GetForegroundWindow();
    if (!foreground || foreground == window || !owned(window)) return JNI_FALSE;
    wchar_t type[256]{};
    GetClassNameW(foreground, type, static_cast<int>(std::size(type)));
    if (!std::wcscmp(type, L"Progman") || !std::wcscmp(type, L"WorkerW") ||
        !std::wcscmp(type, L"Shell_TrayWnd")) return JNI_FALSE;
    const auto monitor = MonitorFromWindow(foreground, MONITOR_DEFAULTTONEAREST);
    if (!monitor || monitor != MonitorFromWindow(window, MONITOR_DEFAULTTONEAREST)) return JNI_FALSE;
    MONITORINFO info{};
    info.cbSize = sizeof info;
    RECT rect{};
    if (!GetMonitorInfoW(monitor, &info) || !GetWindowRect(foreground, &rect)) return JNI_FALSE;
    const auto& screen = info.rcMonitor;
    return rect.left <= screen.left && rect.top <= screen.top &&
           rect.right >= screen.right && rect.bottom >= screen.bottom;
}

extern "C" JNIEXPORT jintArray JNICALL
Java_io_github_gaboron_spwisland_platform_NativeOverlay_snapshot(
        JNIEnv* env, jobject, jlong handle, jobjectArray names) {
    constexpr int limit = 64, header = 3, stride = 5;
    if (!names || env->GetArrayLength(names) < limit + 2) {
        env->ThrowNew(env->FindClass("java/lang/IllegalArgumentException"), "Missing window class slots");
        return nullptr;
    }
    // Header: show command, inspected count, truncation. Rows: self, foreground,
    // then overlapping windows in Z order. No process names or window titles.
    std::array<jint, header + stride * (limit + 2)> data{};
    auto row = [&](int index, jint flags, const RECT& bounds) {
        auto* p = data.data() + header + index * stride;
        p[0] = flags;
        p[1] = bounds.left; p[2] = bounds.top; p[3] = bounds.right; p[4] = bounds.bottom;
    };
    const auto window = reinterpret_cast<HWND>(handle);
    const auto state = stateOf(window);
    WINDOWPLACEMENT placement{};
    placement.length = sizeof placement;
    data[0] = state && GetWindowPlacement(window, &placement) ? static_cast<jint>(placement.showCmd) : -1;
    RECT own{};
    const bool known = state && GetWindowRect(window, &own);
    row(0, state | (known ? hasBounds : 0), own);
    int count = 2;
    if (known) {
        HWND above = GetWindow(window, GW_HWNDPREV);
        for (; above && data[1] < limit; above = GetWindow(above, GW_HWNDPREV)) {
            ++data[1];
            RECT bounds{}, intersection{};
            if (GetWindow(above, GW_OWNER) == window || !IsWindowVisible(above) ||
                !GetWindowRect(above, &bounds) || !IntersectRect(&intersection, &own, &bounds)) continue;
            if (!putClass(env, names, count, above)) return nullptr;
            const bool pinned = (GetWindowLongW(above, GWL_EXSTYLE) & WS_EX_TOPMOST) != 0;
            row(count++, hasBounds | (pinned ? topmost : 0) | (owned(above) ? sameProcess : 0), bounds);
        }
        data[2] = above != nullptr;
    }
    if (const auto foreground = GetForegroundWindow()) {
        if (!putClass(env, names, 1, foreground)) return nullptr;
        RECT bounds{};
        if (GetWindowRect(foreground, &bounds)) row(1, hasBounds, bounds);
    }
    const int length = header + stride * count;
    const auto result = env->NewIntArray(length);
    if (result) env->SetIntArrayRegion(result, 0, length, data.data());
    return result;
}
