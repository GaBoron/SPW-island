// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.ui.gpu

import io.github.gaboron.spwisland.ui.*
import org.jetbrains.skia.*
import java.awt.Font
import kotlin.math.roundToInt

internal class IslandGpuControls(private val resources: IslandGpuResources, private val lyrics: IslandGpuLyrics) {
    private val timeFont = SystemUiFont.derive(Font.PLAIN, 10f)

    // Only visible rows or playback buttons enter one batch. Keep the borrowed paths
    // well below the shared cache capacity, including on a queue change.
    private val paths = arrayOfNulls<Path>(64)
    private val offsets = FloatArray(paths.size * 2)
    private val colors = IntArray(paths.size)

    private fun part(i: Int, shape: java.awt.Shape, x: Float, y: Float, color: Int) {
        paths[i] = resources.path(shape)
        offsets[i * 2] = x
        offsets[i * 2 + 1] = y
        colors[i] = color
    }

    private fun submit(canvas: Canvas, count: Int, alpha: Float) {
        if (count == 0) return
        NativeDraw.parts(canvas, paths, offsets, colors, count, alpha, resources.brushes)
        paths.fill(null, 0, count)
    }

    fun draw(canvas: Canvas, frame: IslandGpuFrame) {
        val island = frame.controlIsland ?: return
        val queue = island.queue
        if (queue != null && frame.queue != null) drawQueue(canvas, queue, frame.queue)
        if (island.opacity == 0f) return
        val area = Rect.makeXYWH((island.centerX - island.width / 2).toFloat(),
            (island.centerY - island.height / 2).toFloat(), island.width.toFloat(), island.height.toFloat())
        resources.layer(canvas, island.opacity, { area }) {
            canvas.clipRect(area)
            canvas.translate(island.centerX.toFloat(), island.centerY.toFloat())
            canvas.scale(island.contentScale.toFloat(), island.contentScale.toFloat())
            canvas.translate(-island.bounds.centerX.toFloat(), -island.bounds.centerY.toFloat())
            frame.info?.let { info ->
                lyrics.line(canvas, info, frame.infoText.orEmpty(), emptyList(), 0, island.infoX, island.infoBaseline,
                    island.infoWidth, 12f, false, false, frame.settings.islandTheme.info, 1f)
            }
            frame.controls.forEachIndexed { i, control ->
                val shift = if (control.pressed) 1 else 0
                val bounds = control.bounds
                part(i, control.icon.shape, (bounds.x + (bounds.width - 18) / 2 + shift).toFloat(),
                    (bounds.y + (bounds.height - 18) / 2 + shift).toFloat(), control.color)
            }
            submit(canvas, frame.controls.size, 1f)
            val progress = frame.progress
            val bounds = frame.progressBounds
            if (progress != null && bounds != null) canvas.scoped {
                canvas.translate(bounds.x.toFloat(), bounds.y.toFloat())
                val span = (bounds.width - 96).coerceAtLeast(1)
                val filled = (span * progress.fraction).toFloat()
                canvas.drawRRect(RRect.makeXYWH(48f, 12f, span.toFloat(), 4f, 2f), resources.fill(frame.settings.islandTheme.track.rgb))
                if (filled > 0) canvas.drawRRect(RRect.makeXYWH(48f, 12f, filled, 4f, 2f), resources.fill(progress.color))
                if (progress.knobOpacity > 0f) canvas.drawCircle(50f + filled, 14f, 5f,
                    resources.fill(opacity(progress.color, progress.knobOpacity)))
                labels(canvas, progress.positionLabel, progress.durationLabel, bounds.width, progress.color,
                    1f - progress.volumeMix, -5f * progress.volumeMix)
                labels(canvas, "音量", progress.volumeLabel, bounds.width, progress.color,
                    progress.volumeMix, 5f * (1f - progress.volumeMix))
            }
        }
    }

    private fun drawQueue(canvas: Canvas, island: QueueIsland, content: QueueContent) = canvas.scoped {
        canvas.translate(island.contentX.toFloat(), island.contentY.toFloat())
        canvas.scale(island.scale.toFloat(), island.scale.toFloat())
        content.parts.forEachIndexed { i, item -> part(i, item.shape, item.x, item.y, item.color.rgb) }
        submit(canvas, content.parts.size, island.opacity)
    }

    private fun labels(canvas: Canvas, left: String, right: String, width: Int, color: Int, alpha: Float, offset: Float) {
        if (alpha <= 0f) return
        val tint = opacity(color, alpha)
        text(canvas, LyricTypography.shape(left, timeFont), 0f, tint, offset)
        val duration = LyricTypography.shape(right, timeFont)
        text(canvas, duration, width - duration.layout.advance.roundToInt().toFloat(), tint, offset)
    }

    private fun opacity(color: Int, alpha: Float) =
        (color and 0x00ffffff) or (((color ushr 24) * alpha).roundToInt().coerceIn(0, 255) shl 24)

    private fun text(canvas: Canvas, shaped: ShapedText, x: Float, color: Int, offset: Float) = canvas.scoped {
        canvas.translate(x, 18f + offset)
        canvas.drawPath(resources.path(shaped.outline), resources.fill(color))
    }
}
