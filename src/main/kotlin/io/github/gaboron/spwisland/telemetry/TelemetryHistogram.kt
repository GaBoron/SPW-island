// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.telemetry

/** Fixed-size, zero-allocation frame-time histogram using versioned millisecond upper bounds. */
internal class TelemetryHistogram {
    companion object {
        const val VERSION = 1
        // 17 bins covering 2ms..100ms+ aligned to common display refresh rates (30..240+ Hz).
        val EDGES_MS = doubleArrayOf(
            2.0, 4.0, 6.0, 8.0, 9.0, 10.0, 12.0, 14.0,
            16.7, 20.0, 25.0, 33.4, 42.0, 50.0, 66.7, 100.0
        )
        const val BUCKET_COUNT = 17
        private val EDGES_NS = LongArray(EDGES_MS.size) { (EDGES_MS[it] * 1_000_000.0).toLong() }

        fun bucketIndex(durationNs: Long): Int {
            val safe = if (durationNs < 0L) 0L else durationNs
            for (i in EDGES_NS.indices) {
                if (safe <= EDGES_NS[i]) return i
            }
            return EDGES_MS.size
        }
    }

    private val buckets = LongArray(BUCKET_COUNT)
    private var frames = 0L
    private var droppedFrames = 0L
    private var activeMs = 0L
    private var activeRemainderNs = 0L

    @Synchronized fun record(frameTimeNs: Long, frameBudgetNs: Long, activeIntervalNs: Long) {
        val safeTime = if (frameTimeNs < 0L) 0L else frameTimeNs
        buckets[bucketIndex(safeTime)]++
        frames++
        // Count a frame as dropped when render + present work exceeds 1.5× the target frame interval.
        if (frameBudgetNs > 0L && safeTime > frameBudgetNs + frameBudgetNs / 2L) {
            droppedFrames++
        }
        val clamped = activeIntervalNs.coerceIn(0L, 1_000_000_000L)
        val total = activeRemainderNs + clamped
        activeMs += total / 1_000_000L
        activeRemainderNs = total % 1_000_000L
    }

    @Synchronized fun snapshot(): Snapshot = Snapshot(
        frames = frames,
        droppedFrames = droppedFrames,
        activeMs = activeMs,
        buckets = buckets.copyOf()
    )

    @Synchronized fun mergeFrom(other: Snapshot) {
        frames += other.frames.coerceAtLeast(0L)
        droppedFrames += other.droppedFrames.coerceAtLeast(0L)
        activeMs += other.activeMs.coerceAtLeast(0L)
        val count = minOf(BUCKET_COUNT, other.buckets.size)
        for (i in 0 until count) {
            buckets[i] += other.buckets[i].coerceAtLeast(0L)
        }
    }

    @Synchronized fun clear() {
        buckets.fill(0L)
        frames = 0L
        droppedFrames = 0L
        activeMs = 0L
        activeRemainderNs = 0L
    }

    data class Snapshot(
        val frames: Long,
        val droppedFrames: Long,
        val activeMs: Long,
        val buckets: LongArray
    ) {
        val isEmpty: Boolean get() = frames == 0L

        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is Snapshot) return false
            return frames == other.frames && droppedFrames == other.droppedFrames &&
                activeMs == other.activeMs && buckets.contentEquals(other.buckets)
        }

        override fun hashCode(): Int {
            var result = frames.hashCode()
            result = 31 * result + droppedFrames.hashCode()
            result = 31 * result + activeMs.hashCode()
            result = 31 * result + buckets.contentHashCode()
            return result
        }
    }
}
