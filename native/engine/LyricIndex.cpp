// SPDX-License-Identifier: GPL-3.0-only
#include <jni.h>
#include <algorithm>
#include <limits>
#include <vector>

namespace {
// Times are in source order. The next N slots hold the nonblank row order,
// followed by a segment tree whose nodes identify the last row to finish.
class Index {
    const jlong* times;
    jlong* order;
    jlong* latest;
    int capacity;

    jlong start(jlong row) const { return times[row * 2]; }
    jlong end(jlong row) const { return times[row * 2 + 1]; }

    jlong later(jlong a, jlong b) const {
        if (a < 0) return b;
        if (end(a) == end(b)) return std::min(a, b);
        return end(a) > end(b) ? a : b;
    }

    jlong build(int node, int lo, int hi) {
        const int mid = (lo + hi) / 2;
        return latest[node] = hi - lo == 1 ? order[lo] :
            later(build(node * 2, lo, mid), build(node * 2 + 1, mid, hi));
    }

    bool collect(int node, int lo, int hi, jlong now, jlong& ended, std::vector<jlong>& result) const {
        const auto first = order[lo], final = order[hi - 1], last = latest[node];
        if (first < 0 || first >= capacity || final < 0 || final >= capacity || last < 0 || last >= capacity)
            return false;
        if (start(first) > now) {
            result[0] = std::min(result[0], start(first));
        } else if (end(last) <= now && start(final) <= now) {
            ended = later(ended, last);
        } else if (hi - lo == 1) {
            result.push_back(first);
            result[0] = std::min(result[0], end(first));
        } else {
            const int mid = (lo + hi) / 2;
            return collect(node * 2, lo, mid, now, ended, result) &&
                   collect(node * 2 + 1, mid, hi, now, ended, result);
        }
        return true;
    }

public:
    Index(jlong* data, int rows)
        : times(data), order(data + 2 * rows), latest(data + 3 * rows), capacity(rows) {}

    void prepare(int count) {
        const auto earlier = [&](jlong a, jlong b) {
            if (start(a) != start(b)) return start(a) < start(b);
            if (end(a) != end(b)) return end(a) < end(b);
            return a < b;
        };
        if (!std::is_sorted(order, order + count, earlier)) std::sort(order, order + count, earlier);
        build(1, 0, count);
    }

    jlongArray select(JNIEnv* env, int count, jlong now) const {
        std::vector<jlong> result;
        result.reserve(4);
        result.push_back(std::numeric_limits<jlong>::max());
        jlong ended = -1;
        if (!collect(1, 0, count, now, ended, result)) return nullptr;
        if (result.size() == 1 && ended >= 0) result.push_back(ended);
        const auto length = static_cast<jsize>(result.size());
        auto array = env->NewLongArray(length);
        if (array) env->SetLongArrayRegion(array, 0, length, result.data());
        return array;
    }
};
}

// The first lookup builds the index before publication. Concurrent queries
// subsequently read the same immutable buffer and own their result arrays.
extern "C" JNIEXPORT jlongArray JNICALL
Java_io_github_gaboron_spwisland_core_ActiveLyrics_lookup(
        JNIEnv* env, jobject, jobject buffer, jint count, jlong now, jboolean prepare) {
    const auto length = env->GetDirectBufferCapacity(buffer);
    auto* data = static_cast<jlong*>(env->GetDirectBufferAddress(buffer));
    if (!data || length < 7 || length % 7 || length > std::numeric_limits<int>::max() ||
        count < 1 || count > length / 7) return nullptr;
    const auto rows = static_cast<int>(length / 7);
    Index index(data, rows);
    if (prepare) {
        const auto* order = data + 2 * rows;
        for (int i = 0; i < count; ++i)
            if (order[i] < 0 || order[i] >= rows) return nullptr;
        index.prepare(count);
    }
    try {
        return index.select(env, count, now);
    } catch (const std::bad_alloc&) {
        env->ThrowNew(env->FindClass("java/lang/OutOfMemoryError"), "Lyric interval selection");
        return nullptr;
    }
}
