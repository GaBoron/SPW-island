// SPDX-License-Identifier: GPL-3.0-only
#include <windows.h>
#include <dwmapi.h>
#include <jni.h>
#include <array>
#include <atomic>
#include <cwchar>
#include <new>
#include <string_view>

namespace {
using Name = std::wstring_view;
enum Reason { inactive, switcher, shell, capture };
enum Command { stop = -1, disable, calibrate };

bool isVisible(HWND window) {
    if (!window || !IsWindowVisible(window) || IsIconic(window)) return false;
    DWORD cloaked = 0;
    if (SUCCEEDED(DwmGetWindowAttribute(window, DWMWA_CLOAKED, &cloaked, sizeof cloaked)) && cloaked) return false;
    RECT bounds{};
    return GetWindowRect(window, &bounds) && !IsRectEmpty(&bounds);
}

bool isSwitcher(Name type) {
    return type == L"MultitaskingViewFrame" || type == L"TaskSwitcherWnd" || type == L"XamlExplorerHostIslandWindow";
}

bool candidate(HWND window, Name type) {
    return isSwitcher(type) || type == L"Microsoft-Windows-SnipperToolbar" || type == L"ScreenClippingHost" ||
           type == L"Windows.UI.Core.CoreWindow" || type == L"WinUIDesktopWin32WindowClass" ||
           (GetWindowLongW(window, GWL_EXSTYLE) & WS_EX_TOPMOST);
}

Reason classify(HWND window, bool foreground) {
    wchar_t name[256]{};
    if (!GetClassNameW(window, name, static_cast<int>(std::size(name)))) return inactive;
    const Name type(name);
    if (type == L"Progman" || type == L"WorkerW" || type == L"Shell_TrayWnd" ||
        type == L"Shell_SecondaryTrayWnd" || type == L"CabinetWClass") return inactive;
    if (!foreground && !candidate(window, type)) return inactive;
    DWORD pid{};
    if (!GetWindowThreadProcessId(window, &pid) || !pid) return inactive;
    const auto process = OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION, FALSE, pid);
    if (!process) return inactive;
    wchar_t path[1024]{};
    DWORD length = static_cast<DWORD>(std::size(path));
    const auto known = QueryFullProcessImageNameW(process, 0, path, &length);
    CloseHandle(process);
    if (!known) return inactive;
    const auto separator = std::wcsrchr(path, L'\\');
    const auto matches = [file = separator ? separator + 1 : path](const wchar_t* exe) {
        return _wcsicmp(file, exe) == 0;
    };
    if (matches(L"ScreenClippingHost.exe") || (matches(L"SnippingTool.exe") &&
        (foreground || type == L"Microsoft-Windows-SnipperToolbar" ||
         (GetWindowLongW(window, GWL_EXSTYLE) & WS_EX_TOPMOST)))) return capture;
    if (foreground && (matches(L"StartMenuExperienceHost.exe") || matches(L"SearchHost.exe") ||
        matches(L"SearchApp.exe") || matches(L"SearchUI.exe") || matches(L"ShellExperienceHost.exe") ||
        matches(L"ShellHost.exe"))) return shell;
    return matches(L"explorer.exe") && isSwitcher(type) ? switcher : inactive;
}

// Out-of-context WinEvents run on their installing thread. No JVM callbacks,
// injected hooks or polling timers are needed to observe these transitions.
class Observer;
thread_local Observer* current = nullptr;

class Observer {
    std::array<HWINEVENTHOOK, 3> hooks{};
    bool enabled = false, switching = false, dirty = false, startPending = false;
    HWND protectedWindow = nullptr;
    Reason found = inactive;
    int unavailable = 0;

    static void CALLBACK onEvent(HWINEVENTHOOK, DWORD event, HWND window, LONG object, LONG child, DWORD, DWORD) {
        auto* self = current;
        if (!self || !self->enabled) return;
        if (event == EVENT_SYSTEM_SWITCHSTART) self->startPending = self->switching = true;
        if (event == EVENT_SYSTEM_SWITCHEND) self->startPending = self->switching = false;
        if (event >= EVENT_OBJECT_DESTROY) {
            if (object != OBJID_WINDOW || child || !window) return;
            if (window != self->protectedWindow) {
                if (GetAncestor(window, GA_ROOT) != window) return;
                wchar_t name[256]{};
                GetClassNameW(window, name, static_cast<int>(std::size(name)));
                if (!candidate(window, name)) return;
            }
        }
        self->dirty = true;
    }

    void enable() {
        if (enabled) return;
        enabled = true;
        current = this;
        constexpr DWORD flags = WINEVENT_OUTOFCONTEXT | WINEVENT_SKIPOWNPROCESS;
        hooks[0] = SetWinEventHook(EVENT_SYSTEM_FOREGROUND, EVENT_SYSTEM_FOREGROUND, nullptr, onEvent, 0, 0, flags);
        hooks[1] = SetWinEventHook(EVENT_SYSTEM_SWITCHSTART, EVENT_SYSTEM_SWITCHEND, nullptr, onEvent, 0, 0, flags);
        hooks[2] = SetWinEventHook(EVENT_OBJECT_DESTROY, EVENT_OBJECT_HIDE, nullptr, onEvent, 0, 0, flags);
        for (int i = 0; i < 3; ++i) if (!hooks[i]) unavailable |= 1 << i;
    }

    void detach() {
        enabled = switching = startPending = dirty = false;
        current = nullptr;
        for (auto& hook : hooks) {
            if (hook) UnhookWinEvent(hook);
            hook = nullptr;
        }
        protectedWindow = nullptr;
        unavailable = 0;
    }

    bool inspect(HWND window, bool foreground) {
        if (!isVisible(window)) return false;
        found = classify(window, foreground);
        if (found != inactive) protectedWindow = window;
        return found != inactive;
    }

    static BOOL CALLBACK visit(HWND window, LPARAM context) {
        return !reinterpret_cast<Observer*>(context)->inspect(window, false);
    }

public:
    HANDLE wake = CreateEventW(nullptr, FALSE, FALSE, nullptr);
    std::atomic<int> command{disable};

    ~Observer() {
        detach();
        if (wake) CloseHandle(wake);
    }

    int next() {
        for (;;) {
            const auto wait = MsgWaitForMultipleObjectsEx(1, &wake, dirty ? 0 : INFINITE, QS_ALLINPUT, MWMO_INPUTAVAILABLE);
            if (wait == WAIT_FAILED) return -2;
            const bool calibration = wait == WAIT_OBJECT_0;
            if (calibration) {
                const auto request = command.load();
                if (request == stop) return -1;
                if (request == disable) {
                    detach();
                    continue;
                }
                enable();
            } else {
                MSG message;
                for (int i = 0; i < 64 && PeekMessageW(&message, nullptr, 0, 0, PM_REMOVE); ++i) {
                    if (message.message == WM_QUIT) return -1;
                    TranslateMessage(&message);
                    DispatchMessageW(&message);
                }
                if (!dirty || !enabled) continue;
                if (startPending) {
                    startPending = false;
                    return switcher;
                }
            }
            dirty = false;
            found = inactive;
            protectedWindow = nullptr;
            if (!inspect(GetForegroundWindow(), true)) EnumWindows(visit, reinterpret_cast<LPARAM>(this));
            if (calibration && found == inactive) switching = false;
            const int outcome = found == inactive && switching ? switcher : found;
            const int result = outcome | (unavailable << 8);
            unavailable = 0;
            return result;
        }
    }
};
}

extern "C" JNIEXPORT jlong JNICALL
Java_io_github_gaboron_spwisland_platform_WindowsSystemUi_open(JNIEnv*, jobject) {
    auto* observer = new (std::nothrow) Observer;
    if (observer && !observer->wake) {
        delete observer;
        return 0;
    }
    return reinterpret_cast<jlong>(observer);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_io_github_gaboron_spwisland_platform_WindowsSystemUi_signal(JNIEnv*, jobject, jlong handle, jint command) {
    auto& observer = *reinterpret_cast<Observer*>(handle);
    observer.command.store(command);
    return SetEvent(observer.wake) != FALSE;
}

extern "C" JNIEXPORT jint JNICALL
Java_io_github_gaboron_spwisland_platform_WindowsSystemUi_next(JNIEnv*, jobject, jlong handle) {
    return reinterpret_cast<Observer*>(handle)->next();
}

extern "C" JNIEXPORT void JNICALL
Java_io_github_gaboron_spwisland_platform_WindowsSystemUi_release(JNIEnv*, jobject, jlong handle) {
    delete reinterpret_cast<Observer*>(handle);
}
