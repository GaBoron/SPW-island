// SPDX-License-Identifier: GPL-3.0-only
#include "FontPicker.h"
#include <jni.h>

extern "C" IMAGE_DOS_HEADER __ImageBase;

namespace {
constexpr wchar_t className[] = L"SpwIslandFontPicker";
struct WindowClass {
    HINSTANCE module = reinterpret_cast<HINSTANCE>(&__ImageBase);
    WindowClass() {
        WNDCLASSW type{};
        type.hInstance = module;
        type.lpszClassName = className;
        type.lpfnWndProc = picker::Picker::windowProcedure();
        type.hCursor = LoadCursorW(nullptr, MAKEINTRESOURCEW(32512));
        picker::require(RegisterClassW(&type) != 0);
    }
    ~WindowClass() { UnregisterClassW(className, module); }
};

struct DpiScope {
    DPI_AWARENESS_CONTEXT previous = SetThreadDpiAwarenessContext(DPI_AWARENESS_CONTEXT_PER_MONITOR_AWARE_V2);
    ~DpiScope() { if (previous) SetThreadDpiAwarenessContext(previous); }
};

jstring stringOf(JNIEnv* env, const std::wstring& text) {
    return env->NewString(reinterpret_cast<const jchar*>(text.data()), static_cast<jsize>(text.size()));
}
}

extern "C" JNIEXPORT void JNICALL
Java_io_github_gaboron_spwisland_ui_WindowsFontPicker_notifyWindow(
        JNIEnv*, jobject, jlong handle, jboolean close) {
    const auto window = reinterpret_cast<HWND>(handle);
    DWORD pid{};
    if (GetWindowThreadProcessId(window, &pid) && pid == GetCurrentProcessId() &&
        GetPropW(window, picker::windowProperty))
        PostMessageW(window, close ? WM_CLOSE : picker::activate, 0, 0);
}

extern "C" JNIEXPORT void JNICALL
Java_io_github_gaboron_spwisland_ui_WindowsFontPicker_runPicker(
        JNIEnv* env, jobject owner, jstring name, jint weight, jint size, jobject preview) {
    try {
        const auto type = env->GetObjectClass(owner);
        if (!type) return;
        const auto opened = env->GetMethodID(type, "opened", "(J)Z");
        if (!opened) return;
        const auto selected = env->GetMethodID(type, "selected", "(Ljava/lang/String;I)V");
        if (!selected) return;
        const auto previewType = env->GetObjectClass(preview);
        if (!previewType) return;
        const auto render = env->GetMethodID(previewType, "render",
            "(Ljava/lang/String;ILjava/lang/String;Ljava/lang/String;III)[B");
        if (!render) return;
        const auto count = env->GetStringLength(name);
        std::wstring initial(count, L'\0');
        env->GetStringRegion(name, 0, count, reinterpret_cast<jchar*>(initial.data()));
        if (env->ExceptionCheck()) return;

        DpiScope dpiScope;
        WindowClass registration;
        picker::Picker picker(size);
        const auto window = picker.create(registration.module, className, initial, weight);
        const auto show = env->CallBooleanMethod(owner, opened, reinterpret_cast<jlong>(window));
        if (env->ExceptionCheck() || !show) return;
        const bool accepted = picker.run([&](const fonts::Face& face, const std::wstring& primary,
                const std::wstring& secondary, int width, int height, int dpi, std::vector<BYTE>& pixels) {
            pixels.resize(static_cast<size_t>(width) * height * 4);
            if (env->PushLocalFrame(6) < 0) return false;
            auto family = stringOf(env, face.name);
            auto main = family ? stringOf(env, primary) : nullptr;
            auto sub = main ? stringOf(env, secondary) : nullptr;
            auto bytes = sub ? static_cast<jbyteArray>(env->CallObjectMethod(preview, render, family,
                face.weight, main, sub, width, height, dpi)) : nullptr;
            const bool valid = !env->ExceptionCheck() && bytes &&
                env->GetArrayLength(bytes) == static_cast<jsize>(pixels.size());
            if (valid) env->GetByteArrayRegion(bytes, 0, static_cast<jsize>(pixels.size()),
                reinterpret_cast<jbyte*>(pixels.data()));
            env->PopLocalFrame(nullptr);
            if (env->ExceptionCheck()) return false;
            picker::require(valid);
            return true;
        });
        if (accepted && !env->ExceptionCheck()) {
            const auto& choice = picker.choice();
            const auto result = stringOf(env, choice.name);
            if (result) env->CallVoidMethod(owner, selected, result, choice.weight);
        }
    } catch (const std::exception& failure) {
        if (!env->ExceptionCheck()) env->ThrowNew(env->FindClass("java/lang/IllegalStateException"), failure.what());
    }
}
