// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.core

import io.github.gaboron.spwisland.platform.WindowsEngine

/** All state belongs to one timeline and is accessed under its monitor. */
internal class PlaybackClock(private val nanoTime: () -> Long) {
    private enum class Event { TRACK, POSITION, SEEK, PLAYING, STATUS, RATE, SAMPLE }
    private val state = LongArray(12)

    init {
        WindowsEngine.ensureLoaded()
        trackChanged()
    }

    val position: Long get() = state[0]
    val rate: Double get() = Double.fromBits(state[1])
    val playing: Boolean get() = state[2] != 0L
    val status: PlaybackStatus get() = PlaybackStatus.entries[state[3].toInt()]

    private external fun advance(storage: LongArray, event: Int, value: Long, nowNs: Long): Long

    fun trackChanged() { advance(state, Event.TRACK.ordinal, 0, nanoTime()) }
    fun positionChanged(value: Long) { advance(state, Event.POSITION.ordinal, value, nanoTime()) }
    fun seek(value: Long) { advance(state, Event.SEEK.ordinal, value, nanoTime()) }
    fun playingChanged(value: Boolean) { advance(state, Event.PLAYING.ordinal, if (value) 1 else 0, nanoTime()) }
    fun stateChanged(value: PlaybackStatus) { advance(state, Event.STATUS.ordinal, value.ordinal.toLong(), nanoTime()) }
    fun useRate(value: Double) { advance(state, Event.RATE.ordinal, value.toRawBits(), 0) }
    fun currentPosition(): Long {
        val base = state[0]
        if (state[2] == 0L || state[3] != PlaybackStatus.READY.ordinal.toLong()) return base
        val ms = ((nanoTime() - state[4]) / 1e6).coerceIn(0.0, 2500.0)
        val delta = (ms * Double.fromBits(state[1])).toLong()
        return base + minOf(delta, Long.MAX_VALUE - base)
    }
}
