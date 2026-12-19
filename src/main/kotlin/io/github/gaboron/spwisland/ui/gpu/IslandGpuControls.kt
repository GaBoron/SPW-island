// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.ui.gpu

import io.github.gaboron.spwisland.ui.*
import org.jetbrains.skia.*
import java.awt.Font
import kotlin.math.roundToInt

internal class IslandGpuControls(private val resources: IslandGpuResources, private val lyrics: IslandGpuLyrics) {
    private val timeFont = SystemUiFont.derive(Font.PLAIN, 10f)

    fun draw(canvas: Canvas, frame: IslandGpuFrame) {
        val island = frame.controlIsland ?: return
        val queue = island.queue
        if (queue != null && frame.queue != null) drawQueue(canvas, queue, frame.queue)
        if (island.opacity == 0f) return
        val area = Rect.makeXYWH((island.centerX - island.width / 2).toFloat(),
            (island.centerY - island.height / 2).toFloat(), island.width.toFloat(), island.height.toFloat())
        resources.layer(canvas, area, island.opacity) {
            canvas.clipRect(area)
            canvas.translate(island.centerX.toFloat(), island.centerY.toFloat())
            canvas.scale(island.contentScale.toFloat(), island.contentScale.toFloat())
            canvas.translate(-island.bounds.centerX.toFloat(), -island.bounds.centerY.toFloat())
            frame.info?.let { info ->
                lyrics.line(canvas, info, frame.infoText.orEmpty(), emptyList(), 0, island.infoX, island.infoBaseline,
                    island.infoWidth, 12f, false, false, frame.settings.islandTheme.info, 1f)
            }
            for (control in frame.controls) canvas.scoped {
                val shiftIcon = if (control.pressed) 1 else 0
                canvas.translate((control.bounds.x + (control.bounds.width - 18) / 2 + shiftIcon).toFloat(),
                    (control.bounds.y + (control.bounds.height - 18) / 2 + shiftIcon).toFloat())
                val paint = resources.fill(control.color)
                if (control.icon == PlaybackIcon.PAUSE) {
                    canvas.drawRRect(RRect.makeXYWH(4f, 3f, 4f, 12f, .5f), paint)
                    canvas.drawRRect(RRect.makeXYWH(11f, 3f, 4f, 12f, .5f), paint)
                } else canvas.drawPath(resources.path(control.icon.shape), paint)
            }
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
        for (part in content.parts) canvas.scoped {
            canvas.translate(part.x, part.y)
            canvas.drawPath(resources.path(part.shape), resources.fill(part.color.rgb, island.opacity))
        }
    }

    private fun labels(canvas: Canvas, left: String, right: String, width: Int, color: Int, alpha: Float, offset: Float) {
        if (alpha <= 0f) return
        val tint = opacity(color, alpha)
        text(canvas, left, 0f, tint, offset)
        val duration = LyricTypography.shape(right, timeFont)
        text(canvas, right, width - duration.layout.advance.roundToInt().toFloat(), tint, offset)
    }

    private fun opacity(color: Int, alpha: Float) =
        (color and 0x00ffffff) or (((color ushr 24) * alpha).roundToInt().coerceIn(0, 255) shl 24)

    private fun text(canvas: Canvas, text: String, x: Float, color: Int, offset: Float) = canvas.scoped {
        canvas.translate(x, 18f + offset)
        canvas.drawPath(resources.path(LyricTypography.shape(text, timeFont).outline), resources.fill(color))
    }
}
