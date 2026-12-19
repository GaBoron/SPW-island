// SPDX-License-Identifier: GPL-3.0-only
#include <windows.h>
#include <jni.h>
#include <chrono>
#include <new>

namespace {
using Clock = std::chrono::steady_clock;
using namespace std::chrono;

struct Request {
    jlong ticket;
    Clock::time_point deadline;
    bool precise;
};

// One EDT producer and one blocking consumer. The manual-reset event and latest
// request change under the same lock so replacing a wait cannot lose a wakeup.
class FrameQueue {
    SRWLOCK lock = SRWLOCK_INIT;
    Request latest{};
    HANDLE timer = nullptr; // Only the consumer touches the high-resolution timer.

    void releaseTimer() noexcept {
        if (timer) CloseHandle(timer);
        timer = nullptr;
    }

public:
    const HANDLE changed = CreateEventW(nullptr, TRUE, FALSE, nullptr);

    ~FrameQueue() {
        releaseTimer();
        if (changed) CloseHandle(changed);
    }

    void replace(jlong ticket, jlong delayNs, bool precise) noexcept {
        const Request request{ticket, Clock::now() + nanoseconds(delayNs), precise};
        AcquireSRWLockExclusive(&lock);
        latest = request;
        SetEvent(changed);
        ReleaseSRWLockExclusive(&lock);
    }

    // Positive tickets are delivered once. Zero stops the worker, negative
    // values switch the scheduler to its JVM fallback on a Windows API error.
    jlong await() noexcept {
        for (;;) {
            if (WaitForSingleObject(changed, INFINITE) != WAIT_OBJECT_0) return -1;
            AcquireSRWLockExclusive(&lock);
            const Request request = latest;
            ResetEvent(changed);
            ReleaseSRWLockExclusive(&lock);
            if (!request.ticket) return 0;

            if (!request.precise) {
                releaseTimer();
                const auto ms = ceil<milliseconds>(request.deadline - Clock::now()).count();
                if (ms <= 0) return request.ticket;
                const DWORD result = WaitForSingleObject(changed, static_cast<DWORD>(ms));
                if (result == WAIT_TIMEOUT) return request.ticket;
                if (result != WAIT_OBJECT_0) return -1;
                continue;
            }
            if (!timer) {
                timer = CreateWaitableTimerExW(nullptr, nullptr, CREATE_WAITABLE_TIMER_HIGH_RESOLUTION,
                    SYNCHRONIZE | TIMER_MODIFY_STATE);
                if (!timer) return -1;
            }
            const auto remaining = duration_cast<nanoseconds>(request.deadline - Clock::now()).count();
            if (remaining <= 0) return request.ticket;
            LARGE_INTEGER due{};
            due.QuadPart = -((remaining + 99) / 100);
            if (!SetWaitableTimer(timer, &due, 0, nullptr, nullptr, FALSE)) return -1;
            // A replacement or shutdown wins even if both handles are ready.
            HANDLE waits[] = {changed, timer};
            // A failed timer must not silently stall the overlay. Leave room
            // for jitter even when a caller schedules a long interruptible wait.
            const DWORD timeout = static_cast<DWORD>(remaining / 1'000'000) + 100;
            const DWORD result = WaitForMultipleObjects(2, waits, FALSE, timeout);
            if (result == WAIT_OBJECT_0 + 1) return request.ticket;
            if (result != WAIT_OBJECT_0) return -1;
        }
    }
};
}

extern "C" JNIEXPORT jlong JNICALL
Java_io_github_gaboron_spwisland_platform_WindowsFrameQueue_create(JNIEnv*, jobject) {
    auto* queue = new (std::nothrow) FrameQueue;
    if (queue && !queue->changed) {
        delete queue;
        return 0;
    }
    return reinterpret_cast<jlong>(queue);
}

extern "C" JNIEXPORT void JNICALL
Java_io_github_gaboron_spwisland_platform_WindowsFrameQueue_replace(
        JNIEnv*, jobject, jlong handle, jlong ticket, jlong delayNs, jboolean precise) {
    reinterpret_cast<FrameQueue*>(handle)->replace(ticket, delayNs, precise == JNI_TRUE);
}

extern "C" JNIEXPORT jlong JNICALL
Java_io_github_gaboron_spwisland_platform_WindowsFrameQueue_await(JNIEnv*, jobject, jlong handle) {
    return reinterpret_cast<FrameQueue*>(handle)->await();
}

extern "C" JNIEXPORT void JNICALL
Java_io_github_gaboron_spwisland_platform_WindowsFrameQueue_destroy(JNIEnv*, jobject, jlong handle) {
    delete reinterpret_cast<FrameQueue*>(handle);
}
