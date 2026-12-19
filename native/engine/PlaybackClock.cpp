// SPDX-License-Identifier: GPL-3.0-only
#include <jni.h>
#include <algorithm>
#include <array>
#include <bit>
#include <cmath>
#include <limits>

namespace {
enum Status : jlong { idle, buffering, ready, ended };
enum Event { track, position, seek, playing, status, rate, sample };

// Stored by value in a JVM-owned LongArray. The first four slots are also
// read by PlaybackClock on the JVM. PlaybackTimeline serializes every call.
struct Clock {
    jlong base = 0;
    double speed = 1;
    jlong running = 0;
    jlong state = idle;
    jlong anchor = 0;
    jlong ratePosition = -1;
    jlong rateTime = 0;
    jlong heartbeat = -1;
    jlong seekTarget = -1;
    jlong seekTime = 0;
    jlong signalObserved = 0;
    jlong canInfer = 1;

    // System.nanoTime is meaningful only as a signed difference, including wraparound.
    static jlong elapsed(jlong now, jlong from) {
        return static_cast<jlong>(static_cast<unsigned long long>(now) - from);
    }

    jlong current(jlong now) const {
        if (!running || state != ready) return base;
        const double ms = std::clamp(elapsed(now, anchor) / 1e6, 0., 2500.);
        const auto delta = static_cast<jlong>(ms * speed);
        return base + std::min(delta, std::numeric_limits<jlong>::max() - base);
    }

    void estimate(jlong next, jlong now) {
        if (!running || state != ready) {
            ratePosition = -1;
            return;
        }
        if (ratePosition >= 0) {
            const double ms = elapsed(now, rateTime) / 1e6;
            if (ms < 300.) return;
            if (ms <= 5000.) {
                const double observed = (next - ratePosition) / ms;
                if (observed >= .25 && observed <= 4.)
                    speed = std::abs(observed - speed) > .3 ? observed : speed * .7 + observed * .3;
            }
        }
        ratePosition = next;
        rateTime = now;
    }

    void tick(jlong next, jlong now) {
        // Ignore stale pre-seek callbacks while the host acknowledges the seek.
        if (seekTarget >= 0 && elapsed(now, seekTime) < 2500000000LL &&
            std::abs(next - seekTarget) > 2000) return;
        seekTarget = -1;
        if (canInfer && !signalObserved && heartbeat >= 0 && next > heartbeat && next - heartbeat <= 5000) {
            running = 1;
            if (state == idle) state = ready;
        }
        heartbeat = next;
        estimate(next, now);
        base = next;
        anchor = now;
    }

    void apply(jint event, jlong value, jlong now) {
        switch (event) {
            case track: {
                Clock fresh;
                fresh.running = running;
                fresh.state = state;
                fresh.anchor = now;
                *this = fresh;
                break;
            }
            case position:
                tick(std::max(0LL, value), now);
                break;
            case seek:
                base = seekTarget = std::max(0LL, value);
                anchor = seekTime = now;
                heartbeat = ratePosition = -1;
                break;
            case playing:
                base = current(now);
                anchor = now;
                signalObserved = 1;
                ratePosition = -1;
                running = value != 0;
                if (running && state == idle) state = ready;
                break;
            case status:
                base = current(now);
                anchor = now;
                state = value;
                canInfer = state != idle && state != ended;
                if (state != ready) ratePosition = -1;
                if (!canInfer) {
                    running = 0;
                    heartbeat = seekTarget = -1;
                    if (state == idle) base = 0;
                }
                break;
            case rate: {
                const double requested = std::bit_cast<double>(value);
                if (requested >= .1 && requested <= 8.) speed = requested;
                break;
            }
        }
    }
};
using Storage = std::array<jlong, 12>;
static_assert(sizeof(Clock) == sizeof(Storage));
}

extern "C" JNIEXPORT jlong JNICALL
Java_io_github_gaboron_spwisland_core_PlaybackClock_advance(
        JNIEnv* env, jobject, jlongArray storage, jint event, jlong value, jlong now) {
    Storage data;
    if (!storage || env->GetArrayLength(storage) != static_cast<jsize>(data.size()) ||
        event < track || event > sample || (event == status && (value < idle || value > ended))) {
        env->ThrowNew(env->FindClass("java/lang/IllegalArgumentException"), "Invalid clock event or state");
        return 0;
    }
    env->GetLongArrayRegion(storage, 0, static_cast<jsize>(data.size()), data.data());
    if (env->ExceptionCheck()) return 0;
    auto clock = std::bit_cast<Clock>(data);
    if (event == sample) return clock.current(now);
    clock.apply(event, value, now);
    data = std::bit_cast<Storage>(clock);
    env->SetLongArrayRegion(storage, 0, static_cast<jsize>(data.size()), data.data());
    return clock.base;
}
