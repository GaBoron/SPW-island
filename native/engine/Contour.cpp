// SPDX-License-Identifier: GPL-3.0-only
#include "Skiko.h"
#include <algorithm>
#include <cmath>

namespace {
struct Point {
    double x, y;
    Point mid(Point b) const { return {(x + b.x) * .5, (y + b.y) * .5}; }

    double distanceSquared(Point a, Point b) const {
        const double dx = b.x - a.x, dy = b.y - a.y;
        const double length = dx * dx + dy * dy;
        const double t = length > 0 ? std::clamp(((x - a.x) * dx + (y - a.y) * dy) / length, 0., 1.) : 0.;
        const double u = x - a.x - t * dx, v = y - a.y - t * dy;
        return u * u + v * v;
    }
};

// Each shader submission receives the bounds of just its segments. Repeat
// the final edge for a partial batch so padding cannot introduce a new edge.
class Contour {
    float* target;
    const int capacity, stride;
    const double threshold;
    int count = 0, used = 0;

    bool edge(Point a, Point b) {
        const float x = static_cast<float>(a.x), y = static_cast<float>(a.y);
        const float u = static_cast<float>(b.x), v = static_cast<float>(b.y);
        const float dx = u - x, dy = v - y;
        if (dx * dx + dy * dy < .000001f) return true;
        if (count >= capacity) return false;
        auto* batch = target + count * stride;
        if (!used) {
            batch[0] = batch[2] = x;
            batch[1] = batch[3] = y;
            used = 4;
        }
        batch[0] = std::min({batch[0], x, u});
        batch[1] = std::min({batch[1], y, v});
        batch[2] = std::max({batch[2], x, u});
        batch[3] = std::max({batch[3], y, v});
        batch[used++] = x;
        batch[used++] = y;
        batch[used++] = u;
        batch[used++] = v;
        if (used == stride) {
            ++count;
            used = 0;
        }
        return true;
    }

    // De Casteljau subdivision in logical coordinates. Limit recursion even for degenerate paths.
    bool quad(Point a, Point b, Point c, int depth = 0) {
        if (depth == 10 || b.distanceSquared(a, c) < threshold) return edge(a, c);
        const Point ab = a.mid(b), bc = b.mid(c), center = ab.mid(bc);
        return quad(a, ab, center, depth + 1) && quad(center, bc, c, depth + 1);
    }

    bool cubic(Point a, Point b, Point c, Point d, int depth = 0) {
        if (depth == 10 || std::max(b.distanceSquared(a, d), c.distanceSquared(a, d)) < threshold)
            return edge(a, d);
        const Point ab = a.mid(b), bc = b.mid(c), cd = c.mid(d);
        const Point left = ab.mid(bc), right = bc.mid(cd), center = left.mid(right);
        return cubic(a, ab, left, center, depth + 1) && cubic(center, right, cd, d, depth + 1);
    }

public:
    Contour(float* data, int slots, int width, double tolerance)
        : target(data), capacity(slots), stride(width), threshold(tolerance * tolerance) {}

    int build(const double* data, int length) {
        Point start{}, current{};
        for (int offset = 0; offset < length;) {
            const double verb = data[offset++];
            if (!(verb >= 0 && verb <= 4) || verb != static_cast<int>(verb)) return -2;
            const int code = static_cast<int>(verb);
            constexpr int sizes[] = {1, 1, 2, 3, 0};
            const int n = sizes[code];
            if (length - offset < 2 * n) return -2;
            Point p[3]{};
            for (int i = 0; i < n; ++i) {
                p[i] = {data[offset], data[offset + 1]};
                offset += 2;
            }
            switch (code) {
                case 0: start = p[0]; break;
                case 1: if (!edge(current, p[0])) return -1; break;
                case 2: if (!quad(current, p[0], p[1])) return -1; break;
                case 3: if (!cubic(current, p[0], p[1], p[2])) return -1; break;
                case 4: if (!edge(current, start)) return -1; break;
            }
            current = n ? p[n - 1] : start;
        }
        if (used) {
            auto* batch = target + count * stride;
            for (int i = used; i < stride; ++i) batch[i] = batch[i - 4];
            ++count;
        }
        return count;
    }
};
}

extern "C" JNIEXPORT jint JNICALL
Java_io_github_gaboron_spwisland_ui_gpu_NativeDraw_contour(
        JNIEnv* env, jobject, jobject commands, jint length, jdouble tolerance, jint segments, jobject output) {
    const auto* data = static_cast<const double*>(env->GetDirectBufferAddress(commands));
    auto* target = static_cast<float*>(env->GetDirectBufferAddress(output));
    if (!data || !target || length < 0 || length > env->GetDirectBufferCapacity(commands) ||
        segments <= 0 || segments > 1024 || !(tolerance > 0)) return -2;
    const int stride = (segments + 1) * 4;
    const int slots = static_cast<int>(env->GetDirectBufferCapacity(output) / stride);
    return Contour(target, slots, stride, tolerance).build(data, length);
}
