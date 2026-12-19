// SPDX-License-Identifier: GPL-3.0-only
#include <windows.h>
#include <jni.h>
#include <algorithm>
#include <cstddef>
#include <memory>
#include <string>

namespace {
constexpr ULONGLONG idle = ~0ULL;
constexpr ULONGLONG recoveryMs = 5000;

// Only the waiting thread owns the directory and its outstanding read. The SPW
// listener and shutdown path only signal events, including during a reload.
class ConfigWatch {
    std::wstring parent, name;
    HANDLE directory = INVALID_HANDLE_VALUE;
    OVERLAPPED read{};
    alignas(DWORD) BYTE buffer[8192]{};
    ULONGLONG retryUntil = GetTickCount64() + 2000;
    ULONGLONG reconnect = idle;

    void disconnect() {
        CloseHandle(directory);
        directory = INVALID_HANDLE_VALUE;
        reconnect = GetTickCount64() + recoveryMs;
    }

    void arm() {
        const auto ready = read.hEvent;
        read = {};
        read.hEvent = ready;
        ResetEvent(ready);
        if (directory == INVALID_HANDLE_VALUE) {
            directory = CreateFileW(parent.c_str(), FILE_LIST_DIRECTORY,
                FILE_SHARE_READ | FILE_SHARE_WRITE | FILE_SHARE_DELETE, nullptr, OPEN_EXISTING,
                FILE_FLAG_BACKUP_SEMANTICS | FILE_FLAG_OVERLAPPED, nullptr);
            if (directory == INVALID_HANDLE_VALUE) {
                reconnect = GetTickCount64() + recoveryMs;
                return;
            }
        }
        reconnect = idle;
        constexpr DWORD filter = FILE_NOTIFY_CHANGE_FILE_NAME | FILE_NOTIFY_CHANGE_LAST_WRITE | FILE_NOTIFY_CHANGE_SIZE;
        if (!ReadDirectoryChangesW(directory, buffer, sizeof buffer, FALSE, filter, nullptr, &read, nullptr))
            disconnect();
    }

    bool relevant(DWORD bytes) const {
        constexpr size_t header = offsetof(FILE_NOTIFY_INFORMATION, FileName);
        // Overflow means the file may have changed. Reconcile once after rearming.
        if (!bytes) return true;
        for (size_t offset = 0; offset + header <= bytes;) {
            const auto* change = reinterpret_cast<const FILE_NOTIFY_INFORMATION*>(buffer + offset);
            if (change->FileNameLength > bytes - offset - header) return true;
            if (CompareStringOrdinal(change->FileName, change->FileNameLength / sizeof(wchar_t),
                    name.c_str(), -1, TRUE) == CSTR_EQUAL) return true;
            if (!change->NextEntryOffset) return false;
            offset += change->NextEntryOffset;
        }
        return true;
    }

    bool consume() {
        DWORD bytes{};
        if (!GetOverlappedResult(directory, &read, &bytes, FALSE)) {
            disconnect();
            ResetEvent(read.hEvent);
            return true;
        }
        const bool changed = relevant(bytes);
        arm();
        return changed;
    }

public:
    const HANDLE stop = CreateEventW(nullptr, TRUE, FALSE, nullptr);
    const HANDLE hint = CreateEventW(nullptr, FALSE, FALSE, nullptr);

    bool start(std::wstring path, std::wstring file) {
        parent = std::move(path);
        name = std::move(file);
        read.hEvent = CreateEventW(nullptr, TRUE, FALSE, nullptr);
        if (!stop || !hint || !read.hEvent) return false;
        arm();
        return true;
    }

    // 1 requests a refresh, 0 stops, -1 reports an unexpected wait failure.
    int await(bool complete) {
        const HANDLE events[] = {stop, hint, read.hEvent};
        const auto start = GetTickCount64();
        auto due = complete ? idle : start + (start < retryUntil ? 250 : recoveryMs);
        for (;;) {
            const auto now = GetTickCount64();
            const auto next = std::min(due, reconnect);
            const DWORD timeout = next == idle ? INFINITE : next <= now ? 0 : static_cast<DWORD>(next - now);
            const auto result = WaitForMultipleObjects(3, events, FALSE, timeout);
            if (result == WAIT_OBJECT_0) return 0;
            if (result == WAIT_FAILED) return -1;
            if (result == WAIT_OBJECT_0 + 1 || (result == WAIT_OBJECT_0 + 2 && consume())) {
                const auto changed = GetTickCount64();
                retryUntil = changed + 2000;
                due = changed + 50;
            }
            const auto current = GetTickCount64();
            if (current >= reconnect) {
                arm();
                return 1;
            }
            if (current >= due) return 1;
        }
    }

    ~ConfigWatch() {
        if (directory != INVALID_HANDLE_VALUE) {
            CancelIoEx(directory, &read);
            DWORD bytes{};
            GetOverlappedResult(directory, &read, &bytes, TRUE);
            CloseHandle(directory);
        }
        if (read.hEvent) CloseHandle(read.hEvent);
        if (hint) CloseHandle(hint);
        if (stop) CloseHandle(stop);
    }
};
}

extern "C" JNIEXPORT jlong JNICALL
Java_io_github_gaboron_spwisland_host_IslandConfigWatch_create(JNIEnv* env, jobject, jstring parent, jstring name) {
    try {
        const auto stringOf = [&](jstring value) {
            const auto size = env->GetStringLength(value);
            std::wstring text(size, L'\0');
            env->GetStringRegion(value, 0, size, reinterpret_cast<jchar*>(text.data()));
            return text;
        };
        auto directory = stringOf(parent);
        if (env->ExceptionCheck()) return 0;
        auto file = stringOf(name);
        auto watch = std::make_unique<ConfigWatch>();
        if (env->ExceptionCheck() || !watch->start(std::move(directory), std::move(file))) return 0;
        return reinterpret_cast<jlong>(watch.release());
    } catch (...) {
        return 0;
    }
}

extern "C" JNIEXPORT jint JNICALL
Java_io_github_gaboron_spwisland_host_IslandConfigWatch_await(JNIEnv*, jobject, jlong handle, jboolean complete) {
    return reinterpret_cast<ConfigWatch*>(handle)->await(complete);
}

extern "C" JNIEXPORT void JNICALL
Java_io_github_gaboron_spwisland_host_IslandConfigWatch_signal(JNIEnv*, jobject, jlong handle, jboolean stop) {
    const auto* watch = reinterpret_cast<ConfigWatch*>(handle);
    SetEvent(stop ? watch->stop : watch->hint);
}

extern "C" JNIEXPORT void JNICALL
Java_io_github_gaboron_spwisland_host_IslandConfigWatch_destroy(JNIEnv*, jobject, jlong handle) {
    delete reinterpret_cast<ConfigWatch*>(handle);
}
