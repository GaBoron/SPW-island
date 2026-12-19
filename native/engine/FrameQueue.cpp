// SPDX-License-Identifier: GPL-3.0-only
#include <windows.h>
#include <jni.h>
#include <algorithm>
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
    // Producer only. Wrap like System.nanoTime() when comparing timestamps.
    unsigned long long deadlineNs = 0;
    jlong pacedInterval = 0;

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

    jlong replace(jlong ticket, jlong started, jlong now, jlong interval, bool precise) noexcept {
        // Preserve phase across small dispatch delays. A stall or change of
        // cadence rebases on this frame, avoiding bursts of catch-up ticks.
        jlong delayNs = 0;
        if (interval > 0) {
            const jlong late = static_cast<jlong>(started - deadlineNs);
            const bool keep = precise && pacedInterval == interval && late >= 0 && late <= interval / 4;
            deadlineNs = (keep ? deadlineNs : static_cast<unsigned long long>(started)) + interval;
            pacedInterval = precise ? interval : 0;
            delayNs = std::max<jlong>(1'000'000, static_cast<jlong>(deadlineNs - now));
        }
        const Request request{ticket, Clock::now() + nanoseconds(delayNs), precise};
        AcquireSRWLockExclusive(&lock);
        latest = request;
        SetEvent(changed);
        ReleaseSRWLockExclusive(&lock);
        return delayNs;
    }

    // Positive tickets are delivered once. Zero stops the worker, negative
    // values signal a Windows API error to the owner.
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

extern "C" JNIEXPORT jlong JNICALL
Java_io_github_gaboron_spwisland_platform_WindowsFrameQueue_replace(
        JNIEnv*, jobject, jlong handle, jlong ticket, jlong started, jlong now, jlong interval, jboolean precise) {
    return reinterpret_cast<FrameQueue*>(handle)->replace(ticket, started, now, interval, precise == JNI_TRUE);
}

extern "C" JNIEXPORT jlong JNICALL
Java_io_github_gaboron_spwisland_platform_WindowsFrameQueue_await(JNIEnv*, jobject, jlong handle) {
    return reinterpret_cast<FrameQueue*>(handle)->await();
}

extern "C" JNIEXPORT void JNICALL
Java_io_github_gaboron_spwisland_platform_WindowsFrameQueue_destroy(JNIEnv*, jobject, jlong handle) {
    delete reinterpret_cast<FrameQueue*>(handle);
}
