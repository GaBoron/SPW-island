// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.core

import kotlin.math.abs

object PlaybackRateRegression {
    @JvmStatic fun main(args: Array<String>) {
        var time = 0L
        val tracker = PlaybackTimeline { time }
        tracker.playingChanged(true)
        fun tick(position: Long, now: Long, playing: Boolean) {
            time = now
            if (playing != tracker.snapshot().playing) tracker.playingChanged(playing)
            tracker.positionChanged(position)
        }
        tick(0, 0, true)
        tick(200, 100_000_000, true)
        close(tracker.snapshot().playbackRate, 1.0)
        tick(1000, 500_000_000, true)
        close(tracker.snapshot().playbackRate, 2.0)

        // Small timing jitter should not abruptly replace the observed speed.
        tick(2050, 1_000_000_000, true)
        check(tracker.snapshot().playbackRate > 2.0 && tracker.snapshot().playbackRate < 2.1)
        val speed = tracker.snapshot().playbackRate
        tick(60_000, 1_500_000_000, true)
        close(tracker.snapshot().playbackRate, speed) // A seek is not playback speed.
        tick(100, 2_000_000_000, true)
        close(tracker.snapshot().playbackRate, speed) // Backward seeks are also discontinuities.

        tick(100, 3_000_000_000, false)
        tick(20_000, 4_000_000_000, true)
        close(tracker.snapshot().playbackRate, speed)
        tick(20_500, 4_500_000_000, true)
        close(tracker.snapshot().playbackRate, 1.0)
        tick(60_000, 12_000_000_000, true)
        close(tracker.snapshot().playbackRate, 1.0) // Long callback gaps must not estimate a new rate.

        tracker.externalPlaybackRate(1.5)
        for (invalid in listOf(Double.NaN, Double.POSITIVE_INFINITY, 0.0, 8.01)) {
            tracker.externalPlaybackRate(invalid)
            close(tracker.snapshot().playbackRate, 1.5)
        }
        tracker.stateChanged(PlaybackStatus.BUFFERING)
        tracker.stateChanged(PlaybackStatus.READY)
        tick(0, 13_000_000_000, true)
        close(tracker.snapshot().playbackRate, 1.5)
        tracker.trackChanged(Track("new", "", ""))
        close(tracker.snapshot().playbackRate, 1.0)
        tick(0, 14_000_000_000, true)
        close(tracker.snapshot().playbackRate, 1.0)
        checkClockTransitions()
        println("Playback rate, seek, pause, callback-gap and reset checks passed")
    }

    private fun checkClockTransitions() {
        var now = 0L
        val timeline = PlaybackTimeline { now }
        timeline.positionChanged(200)
        check(!timeline.snapshot().playing)
        timeline.positionChanged(500)
        check(timeline.snapshot().playing)
        now = 4_000_000_000
        check(timeline.snapshot().positionMs == 3000L)
        timeline.seek(30_000)
        timeline.positionChanged(4000)
        check(timeline.snapshot().positionMs == 30_000L)
        now += 2_500_000_000L
        timeline.positionChanged(4000)
        check(timeline.snapshot().positionMs == 4000L)
        timeline.playingChanged(false)
        timeline.positionChanged(4100)
        timeline.positionChanged(4200)
        check(!timeline.snapshot().playing && timeline.snapshot().positionMs == 4000L)
        timeline.stateChanged(PlaybackStatus.IDLE)
        check(timeline.snapshot().positionMs == 0L)
        timeline.stateChanged(PlaybackStatus.ENDED)
        check(!timeline.snapshot().playing)
    }

    private fun close(actual: Double, expected: Double) {
        check(abs(actual - expected) < 0.000001) { "Expected $expected, got $actual" }
    }
}
