// SPDX-License-Identifier: GPL-3.0-only
#include <jni.h>
#include <algorithm>
#include <array>
#include <cmath>
#include <numbers>

namespace {
constexpr int steps = 24;
constexpr double circle = .5522847498307936;
struct Point { double x, y; };

double smooth(double x) {
    x = std::clamp(x, 0., 1.);
    return x * x * (3 - 2 * x);
}

double exponent(double rounding) {
    const double amount = std::clamp(rounding, 0., 100.) / 100.;
    return amount <= .6 ? 4. : 4. - 2. * ((amount - .6) / (1. - .6));
}

// One closed contour, encoded with the same verbs as PathIterator. Keep all
// coordinates in doubles until the caller transforms them into physical pixels.
struct Outline {
    std::array<double, 4 * steps * 7 + 16> commands;
    int count = 0;
    double x = 0, y = 0, scaleY = 1;

    void point(Point p) {
        commands[count++] = x + p.x;
        commands[count++] = y + scaleY * p.y;
    }
    void move(double u, double v) { commands[count++] = 0; point({u, v}); }
    void line(double u, double v) { commands[count++] = 1; point({u, v}); }
    void curve(Point a, Point b, Point c) {
        commands[count++] = 3;
        point(a); point(b); point(c);
    }
    jint finish(JNIEnv* env, jdoubleArray output) {
        if (count) commands[count++] = 4;
        if (!output || env->GetArrayLength(output) < count) return -1;
        if (count) env->SetDoubleArrayRegion(output, 0, count, commands.data());
        return count;
    }
};

Point tangent(Point from, Point to) {
    const double dx = to.x - from.x, dy = to.y - from.y;
    return std::abs(dx) > std::abs(dy) ? Point{dx, 0} : Point{0, dy};
}

// All four corners share one power table. Direction vectors select the
// quadrant while tangents are computed in the final, unscaled coordinates.
struct Corners {
    std::array<Point, steps + 1> unit;

    static const Corners& forPower(double power) {
        static const auto trig = [] {
            std::array<Point, steps + 1> table;
            for (int i = 0; i <= steps; ++i) {
                const double a = std::numbers::pi / 2. * i / steps;
                table[i] = {std::cos(a), std::sin(a)};
            }
            return table;
        }();
        thread_local double cachedPower = -1.;
        thread_local Corners cached{};
        if (cachedPower != power) {
            for (int i = 0; i <= steps; ++i) {
                cached.unit[i] = {std::pow(trig[i].x, power), std::pow(trig[i].y, power)};
            }
            cachedPower = power;
        }
        return cached;
    }

    void append(Outline& path, Point center, Point cosine, Point sine) const {
        std::array<Point, steps + 1> points;
        for (int i = 0; i <= steps; ++i) {
            const auto [c, s] = unit[i];
            points[i] = {center.x + cosine.x * c + sine.x * s, center.y + cosine.y * c + sine.y * s};
        }
        for (int i = 1; i <= steps; ++i) {
            const auto a = points[i - 1], b = points[i];
            const auto start = i == 1 ? tangent(a, b) :
                Point{(b.x - points[i - 2].x) / 2, (b.y - points[i - 2].y) / 2};
            const auto end = i == steps ? tangent(a, b) :
                Point{(points[i + 1].x - a.x) / 2, (points[i + 1].y - a.y) / 2};
            path.curve({a.x + start.x / 3, a.y + start.y / 3},
                       {b.x - end.x / 3, b.y - end.y / 3}, b);
        }
    }
};

void capsule(Outline& path, double w, double h, double rounding, double radius) {
    if (w <= 0 || h <= 0) return;
    const double r = std::min({radius, w / 2, h / 2});
    if (r <= 0) {
        path.move(0, 0); path.line(w, 0); path.line(w, h); path.line(0, h); path.line(0, 0);
    } else if (rounding >= 100) {
        // Match the winding and starting point of AWT's circular corners.
        const double k = (1 - circle) * r;
        path.move(0, r); path.line(0, h - r);
        path.curve({0, h - k}, {k, h}, {r, h});
        path.line(w - r, h);
        path.curve({w - k, h}, {w, h - k}, {w, h - r});
        path.line(w, r);
        path.curve({w, k}, {w - k, 0}, {w - r, 0});
        path.line(r, 0);
        path.curve({k, 0}, {0, k}, {0, r});
    } else {
        const auto& corners = Corners::forPower(2 / exponent(rounding));
        path.move(r, 0); path.line(w - r, 0);
        corners.append(path, {w - r, r}, {0, -r}, {r, 0});
        path.line(w, h - r);
        corners.append(path, {w - r, h - r}, {r, 0}, {0, r});
        path.line(r, h);
        corners.append(path, {r, h - r}, {0, r}, {-r, 0});
        path.line(0, r);
        corners.append(path, {r, r}, {-r, 0}, {0, -r});
    }
}
}

extern "C" JNIEXPORT jint JNICALL
Java_io_github_gaboron_spwisland_ui_IslandOutline_pill(
        JNIEnv* env, jobject, jdouble width, jdouble height, jdouble rounding, jdouble reveal, jdoubleArray output) {
    Outline path;
    const double diameter = std::min(width, height);
    constexpr double circlePhase = .38;
    const double opening = smooth(reveal / circlePhase);
    const double elongation = std::max(0., (reveal - circlePhase) / (1 - circlePhase));
    const double stretch = elongation <= 1 ? elongation * elongation * (2 - elongation) : elongation;
    const double h = diameter * opening + (height - diameter) * std::min(stretch, 1.);
    const double w = diameter * opening + (width - diameter) * stretch;
    const double corner = 100 + (rounding - 100) * smooth(elongation);
    path.x = .5 + (width - w) / 2;
    path.y = .5 + (height - h) / 2;
    capsule(path, w, h, corner, std::min(w, h) / 2 * std::clamp(corner, 0., 100.) / 100);
    return path.finish(env, output);
}

extern "C" JNIEXPORT jint JNICALL
Java_io_github_gaboron_spwisland_ui_IslandOutline_notch(
        JNIEnv* env, jobject, jdouble width, jdouble height, jdouble rounding, jdouble reveal,
        jdouble radius, jdouble bodyStretch, jdouble attachmentSpread, jdoubleArray output) {
    if (width <= 0 || height <= 0 || reveal <= 0) return 0;
    Outline path;
    path.x = .5;
    path.scaleY = reveal;
    const double collapse = std::clamp(1 - reveal, 0., 1.);
    const double blend = smooth(collapse);
    const double stretch = collapse * (2 - collapse);
    const double rebound = 1 + .65 * std::max(0., reveal - 1);
    const double center = width / 2;
    const double halfBody = std::max(0., center - 10) * rebound + bodyStretch * stretch;
    const double halfTop = center * rebound + attachmentSpread * stretch;
    const double right = center + halfBody, left = center - halfBody;
    const double drop = std::min(14., height) * (1 - .18 * blend);
    const double rx = std::clamp(radius + (halfBody * .85 - radius) * blend, 0., halfBody);
    const double ry = std::clamp(radius + (height - drop - radius) * blend, 0., height - drop);
    const double e = exponent(rounding);
    const double power = e + (2 - e) * blend;
    path.move(center - halfTop, 0); path.line(center + halfTop, 0);
    path.curve({right, 0}, {right, drop * (8. / 14.)}, {right, drop});
    path.line(right, height - ry);
    if (power <= 2) {
        path.curve({right, height - ry + ry * circle}, {right - rx + rx * circle, height}, {right - rx, height});
        path.line(left + rx, height);
        path.curve({left + rx - rx * circle, height}, {left, height - ry + ry * circle}, {left, height - ry});
    } else {
        const auto& corners = Corners::forPower(2 / power);
        corners.append(path, {right - rx, height - ry}, {rx, 0}, {0, ry});
        path.line(left + rx, height);
        corners.append(path, {left + rx, height - ry}, {0, ry}, {-rx, 0});
    }
    path.line(left, drop);
    path.curve({left, drop * (8. / 14.)}, {left, 0}, {center - halfTop, 0});
    return path.finish(env, output);
}

extern "C" JNIEXPORT jint JNICALL
Java_io_github_gaboron_spwisland_ui_IslandOutline_controls(
        JNIEnv* env, jobject, jdouble width, jdouble height, jdouble rounding, jdoubleArray output) {
    Outline path;
    capsule(path, width, height, rounding, 28 * rounding / 100);
    return path.finish(env, output);
}

extern "C" JNIEXPORT jint JNICALL
Java_io_github_gaboron_spwisland_ui_IslandOutline_drop(
        JNIEnv* env, jobject, jdouble t, jdouble halfWidth, jdouble bottom,
        jdouble gap, jdouble diameter, jdoubleArray output) {
    const double root = halfWidth * (1 - t * t);
    const auto blend = [pull = smooth(t / .74)](double a, double b) { return a + (b - a) * pull; };
    const double neck = blend(root * .54, std::min(22., halfWidth * .6) * (1 - t));
    const double throat = blend(bottom * .40, gap * t);
    const double dx = blend(root * .14, 0);
    const double dy = blend(bottom * .26, throat * .58);
    const double bulb = halfWidth < diameter / 2 ? std::min(diameter / 2, (bottom - throat) * .6 + 2) : diameter / 2;
    const double rx = blend(root * .28, bulb);
    const double center = blend(bottom * .84, (throat + bottom) / 2);
    const double sx = blend(root * .08, 0);
    const double sy = blend(bottom * .09, (bottom - center) * circle);
    const double tip = rx * circle;
    const double release = smooth((t - .84) / .16);
    const double shoulder = neck - dx + tip * release;
    const double shoulderY = throat + dy * (1 - release);
    Outline path;
    path.move(-root, -1); path.line(-root, 0);
    path.curve({-root * .68, 0}, {-neck - dx, throat - dy}, {-neck, throat});
    path.curve({-shoulder, shoulderY}, {-rx - sx, center - sy}, {-rx, center});
    path.curve({-rx + sx, center + sy}, {-tip, bottom}, {0, bottom});
    path.curve({tip, bottom}, {rx - sx, center + sy}, {rx, center});
    path.curve({rx + sx, center - sy}, {shoulder, shoulderY}, {neck, throat});
    path.curve({neck + dx, throat - dy}, {root * .68, 0}, {root, 0});
    path.line(root, -1);
    return path.finish(env, output);
}
