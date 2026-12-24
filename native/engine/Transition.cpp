// SPDX-License-Identifier: GPL-3.0-only
#include <jni.h>
#include <algorithm>
#include <cmath>
#include <cstring>

namespace {
// Native-order DoubleBuffer layout shared with IslandTransitionMotion.
// Only position and target need initialization when a control starts open.
struct Transition {
    double position, target, velocity;
    double start, startVelocity, end;
    double elapsed, duration, settling;

    void begin(double destination, double seconds) noexcept {
        start = position;
        startVelocity = velocity;
        end = destination;
        elapsed = 0;
        duration = seconds;
    }

    // Cubic Hermite interpolation with zero terminal velocity. A reversal
    // starts at the current position and inherits its instantaneous velocity.
    void sample() noexcept {
        const double t = std::clamp(elapsed / duration, 0.0, 1.0);
        const double t2 = t * t;
        const double t3 = t2 * t;
        position = (2 * t3 - 3 * t2 + 1) * start +
            (t3 - 2 * t2 + t) * duration * startVelocity + (-2 * t3 + 3 * t2) * end;
        velocity = ((6 * t2 - 6 * t) * start +
            (3 * t2 - 4 * t + 1) * duration * startVelocity + (-6 * t2 + 6 * t) * end) / duration;
    }

    void advance(double next, double remaining, bool instant, double travel,
                 double overshoot, double settle) noexcept {
        if (instant) {
            *this = {};
            position = target = next;
            return;
        }
        if (target != next) {
            target = next;
            const double distance = std::clamp(next ? 1 - position : position, 0.0, 1.0);
            const double crest = next ? 1 + overshoot * distance : 0;
            begin(crest, travel * std::max(.3, distance));
            settling = crest != target;
        }
        remaining = std::max(0.0, remaining);
        while (duration > 0) {
            const double step = std::min(remaining, duration - elapsed);
            elapsed += step;
            remaining -= step;
            if (elapsed < duration) {
                sample();
                return;
            }
            position = end;
            velocity = duration = 0;
            if (!settling) return;
            settling = 0;
            begin(target, settle);
            if (remaining <= 0) return;
        }
    }
};
static_assert(sizeof(Transition) == 9 * sizeof(double));
}

extern "C" JNIEXPORT jboolean JNICALL
Java_io_github_gaboron_spwisland_platform_WindowsEngine_transition(
        JNIEnv* env, jobject, jobject buffer, jboolean show, jdouble dt, jboolean instant,
        jdouble travel, jdouble overshoot, jdouble settle) {
    void* memory = buffer ? env->GetDirectBufferAddress(buffer) : nullptr;
    if (!memory || env->GetDirectBufferCapacity(buffer) != 9) {
        if (auto error = env->FindClass("java/lang/IllegalArgumentException"))
            env->ThrowNew(error, "Invalid transition state");
        return JNI_FALSE;
    }
    Transition state;
    std::memcpy(&state, memory, sizeof(state));
    state.advance(show ? 1.0 : 0.0, dt, instant == JNI_TRUE, travel, overshoot, settle);
    std::memcpy(memory, &state, sizeof(state));
    return state.duration > 0 ? JNI_TRUE : JNI_FALSE;
}

namespace {
// Exact underdamped step. Compress AMLL's time scale for the short island viewport.
void spring(double& value, double& velocity, double target, double dt, double stiffness, double damping) {
    const double decay = damping * .5;
    const double frequency = std::sqrt(stiffness - decay * decay);
    const double attenuation = std::exp(-decay * dt);
    const double c = std::cos(frequency * dt);
    const double s = std::sin(frequency * dt) / frequency;
    const double gap = value - target;
    value = target + attenuation * (gap * c + (velocity + decay * gap) * s);
    velocity = attenuation * (velocity * c - (stiffness * gap + decay * velocity) * s);
}
}

extern "C" JNIEXPORT void JNICALL
Java_io_github_gaboron_spwisland_platform_WindowsEngine_stepLyricRow(
        JNIEnv* env, jobject, jobject buffer, jdouble y, jdouble scale, jdouble seconds) {
    auto* state = buffer ? static_cast<double*>(env->GetDirectBufferAddress(buffer)) : nullptr;
    if (!state || env->GetDirectBufferCapacity(buffer) != 4) {
        if (auto error = env->FindClass("java/lang/IllegalArgumentException"))
            env->ThrowNew(error, "Invalid lyric spring state");
        return;
    }
    spring(state[0], state[1], y, seconds * 1.45, 76., std::sqrt(76.) * 1.44);
    spring(state[2], state[3], scale, seconds * 1.45, 90., 18.);
}
