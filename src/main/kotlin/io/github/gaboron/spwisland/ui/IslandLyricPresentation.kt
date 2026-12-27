// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.ui

import io.github.gaboron.spwisland.core.PlaybackSnapshot
import io.github.gaboron.spwisland.core.Track
import io.github.gaboron.spwisland.platform.WindowsEngine
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Render-thread state, independent for desktop and OBS. All baselines are relative to
 * the viewport center so that shell resizing never retargets a moving spring. */
internal class IslandLyricPresentation {
    companion object {
        const val DURATION = .85
        private const val INACTIVE_SCALE = .97
    }

    class Row(var layout: IslandLyricsLayout.Row, val track: Track?, offset: Double) {
        private val state = ByteBuffer.allocateDirect(4 * Double.SIZE_BYTES)
            .order(ByteOrder.nativeOrder()).asDoubleBuffer()
        val y get() = state[0]
        val scale get() = state[2]
        var opacity = 0f
        var time = 0L
        var coverRgb: Int? = null
        var exiting = false
        var delay = 0.0
        private var target = layout.mainBaseline + offset

        init {
            state.put(0, target).put(2, INACTIVE_SCALE)
        }

        fun resume(next: IslandLyricsLayout.Row) {
            layout = next
            exiting = false
        }

        fun exit() {
            if (exiting) return
            exiting = true
            delay = 0.0
            target = y - layout.block.height
        }

        fun advance(dt: Double, instant: Boolean, onStep: () -> Unit = {}) {
            val destination = layout.mainBaseline.toDouble()
            if (instant) {
                state.put(0, destination).put(1, 0.0).put(2, 1.0).put(3, 0.0)
                opacity = 1f
                target = destination
                delay = 0.0
                return
            }
            val waiting = minOf(delay, dt)
            if (waiting > 0) {
                // Delay the destination, never freeze a spring already in flight.
                WindowsEngine.stepLyricRow(state, target, INACTIVE_SCALE, waiting)
                onStep()
                delay -= waiting
            }
            val step = dt - waiting
            if (step <= 0) return
            if (!exiting) target = destination
            WindowsEngine.stepLyricRow(state, target, if (exiting) INACTIVE_SCALE else 1.0, step)
            onStep()
            opacity = (opacity + step * (if (exiting) -5 else 5)).coerceIn(0.0, 1.0).toFloat()
        }

        fun keepBelow(above: Row) {
            val upper = above.layout.block
            val minimum = above.y + upper.shapedMain.top + upper.height - layout.block.shapedMain.top + 2
            if (y < minimum) {
                state.put(0, minimum)
                state.put(1, maxOf(state[1], above.state[1]))
            }
        }
    }

    private var layout: IslandLyricsLayout? = null
    private var track: Track? = null
    private var elapsed = 0.0
    private var active = mutableListOf<Row>()
    private val leaving = mutableListOf<Row>()
    var springSteps = 0L
        private set

    fun rows(current: IslandLyricsLayout, snapshot: PlaybackSnapshot, transition: Double): List<Row> {
        val instant = transition >= 1 || layout == null
        val seconds = transition * DURATION
        val changed = layout !== current || track != snapshot.track
        val dt = if (changed || seconds < elapsed) seconds else seconds - elapsed
        val settled = !changed && instant && elapsed >= DURATION
        elapsed = seconds
        if (changed) {
            val old = active
            active = mutableListOf()
            val targets = current.rows(0f)
            val retained = if (track == snapshot.track) old.mapTo(hashSetOf()) { it.layout.block.line } else emptySet()
            val lastRetained = targets.indexOfLast { it.block.line in retained }
            for ((index, next) in targets.withIndex()) {
                fun matches(row: Row) = row.track == snapshot.track && row.layout.block.line == next.block.line
                // A quick reverse seek can bring back a line still fading out.
                val previous = old.firstOrNull(::matches)?.also { old.remove(it) }
                    ?: leaving.firstOrNull(::matches)?.also { leaving.remove(it) }
                val row = previous?.apply { resume(next) } ?: run {
                    // Insert above a retained voice from the top, without pushing it down.
                    val direction = if (index < lastRetained) -1 else 1
                    val travel = minOf(next.block.height, next.block.mainFont.size2D * 1.1f)
                    Row(next, snapshot.track, direction * travel.toDouble()).apply {
                        delay = minOf(index, 3) * .045
                    }
                }
                active.add(row)
            }
            for (row in old) {
                row.exit()
                leaving.add(row)
            }
            layout = current
            track = snapshot.track
        }
        if (instant) leaving.clear()
        leaving.removeAll {
            it.advance(dt, false) { springSteps++ }
            it.opacity <= 0f
        }
        var above: Row? = null
        for (row in active) {
            row.time = snapshot.positionMs
            row.coverRgb = snapshot.metadata.coverRgb
            if (!settled) row.advance(dt, instant) { springSteps++ }
            if (!instant) above?.let(row::keepBelow)
            above = row
        }
        return if (leaving.isEmpty()) active else leaving + active
    }
}
