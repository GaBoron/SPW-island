// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.ui.gpu

import io.github.gaboron.spwisland.core.*
import io.github.gaboron.spwisland.diagnostics.IslandLog
import io.github.gaboron.spwisland.ui.*
import org.jetbrains.skia.*
import java.awt.Color
import kotlin.math.roundToInt
import io.github.gaboron.spwisland.platform.WindowsDesktopBackdrop

internal class IslandGpuBackground(private val resources: IslandGpuResources,
                                   private val nanoTime: () -> Long = System::nanoTime) : AutoCloseable {
    private val glass = IslandLiquidGlass()
    private val trackEdge = ProgressEdge()
    private val playedEdge = ProgressEdge()
    private var flow: IslandArtworkFlow? = null
    var flowFailure: String? = null
        private set
    val glassFailure get() = glass.failure
    val materialShader get() = glass.materialShader
    var waitingForCrop = false
        private set

    fun draw(canvas: Canvas, frame: IslandGpuFrame, shape: IslandHoverGeometry.Frame, palette: IslandPalette,
             backdrop: WindowsDesktopBackdrop.Sample?, context: DirectContext?): Boolean {
        val path = resources.path(shape.shape)
        val duration = frame.snapshot.metadata.durationMs
        val progress = if (duration > 0) (frame.snapshot.positionMs.toDouble() / duration).coerceIn(0.0, 1.0) else 0.0
        val attempted = frame.settings.desktopBackdrop == IslandBackgroundStyle.LIQUID_GLASS && backdrop != null
        val fill = frame.progressMode == BackgroundProgressMode.FILL && frame.snapshot.track != null &&
            frame.snapshot.status != PlaybackStatus.IDLE && frame.settings.performance.renderBackgroundProgress
        val key = shape.maskKey
        val left = frame.controlIsland?.main?.x ?: 0
        val panelProgress = (left + key.width * progress) / frame.width
        val liquid = attempted && glass.draw(canvas, path, shape.shape, key,
            (minOf(key.width, key.height) - 1f).coerceAtLeast(1f), checkNotNull(backdrop), frame.settings.opacity,
            panelProgress.toFloat(), if (fill) frame.progressOpacity.toFloat() else 0f, frame.width, context = context)
        waitingForCrop = attempted && !liquid && glass.failure == null
        val flowing = drawFlow(canvas, frame, path, if (fill) progress.toFloat() else 0f)
        drawMaterial(canvas, frame, shape, palette, path, progress, liquid || flowing, replace = attempted && !liquid)
        if (!liquid && !frame.nativeBlur) canvas.drawPath(path, resources.stroke(palette.theme.border.rgb, 1f))
        return liquid
    }

    fun drawHighlight(canvas: Canvas, shape: IslandHoverGeometry.Frame) =
        glass.drawHighlight(canvas, resources.path(shape.shape))

    private fun drawFlow(canvas: Canvas, frame: IslandGpuFrame, path: Path, fill: Float): Boolean {
        if (!frame.settings.animateArtworkFlow) {
            flow?.close()
            flow = null
            flowFailure = null
            return false
        }
        if (flowFailure != null) return false
        return try {
            val renderer = flow ?: IslandArtworkFlow(resources).also { flow = it }
            renderer.draw(canvas, path, frame, fill, nanoTime())
            true
        } catch (error: Throwable) {
            flowFailure = error.message ?: error.javaClass.simpleName
            flow?.close()
            flow = null
            IslandLog.failure("rendering", "flow.static_fallback", error)
            false
        }
    }

    private fun drawMaterial(canvas: Canvas, frame: IslandGpuFrame, shape: IslandHoverGeometry.Frame,
                             palette: IslandPalette, path: Path, progress: Double, materialDrawn: Boolean,
                             replace: Boolean = false) {
        // The desktop is already blurred below our transparent canvas. Only tint the foreground.
        val alpha = if (frame.nativeBlur) (frame.settings.opacity * .5f * 255 / 100).roundToInt()
            else frame.settings.opacity * 255 / 100
        val background = if (frame.nativeBlur) Color.BLACK else palette.background
        val base = background.rgb and 0xffffff
        if (!materialDrawn) canvas.drawPath(path, resources.fill(base or (alpha shl 24),
            blend = if (replace) BlendMode.SRC else BlendMode.SRC_OVER))
        val showProgress = progress > 0 && frame.snapshot.track != null && frame.snapshot.status != PlaybackStatus.IDLE &&
            frame.settings.performance.renderBackgroundProgress && frame.progressOpacity > 0
        val main = shape.maskKey
        val left = frame.controlIsland?.main?.x ?: 0
        if (showProgress && !materialDrawn && frame.progressMode == BackgroundProgressMode.FILL) canvas.scoped {
            canvas.clipRect(Rect.makeXYWH(left.toFloat(), (frame.controlIsland?.main?.y ?: 0).toFloat(),
                (main.width * progress).toFloat(), main.height.toFloat()), ClipMode.INTERSECT, true)
            val color = palette.progressFill(alpha, frame.progressOpacity, background)
            canvas.drawPath(path, resources.fill(color.rgb, blend = BlendMode.SRC))
        }
        // SRC fill replaces the base tint. Draw the rim above it, but below the progress line.
        if (frame.nativeBlur) resources.blurBorder(canvas, path)
        if (showProgress && frame.progressMode == BackgroundProgressMode.TOP_LINE) {
            val inset = IslandGeometry.progressEdgeInset(main.width, main.height, frame.settings.notch, frame.settings.cornerRoundness)
            val start = left + inset.coerceAtLeast(2.0).toFloat()
            val end = (left + main.width - inset).coerceAtLeast(start.toDouble()).toFloat()
            val y = if (frame.settings.notch) shape.lyrics.bounds2D.maxY - .75 else shape.lyrics.bounds2D.minY + .75
            trackEdge.draw(canvas, start, end, end, y.toFloat(), palette.lyric.rgb,
                (42 * frame.progressOpacity).roundToInt())
            playedEdge.draw(canvas, start, end, start + (end - start) * progress.toFloat(), y.toFloat(), palette.lyric.rgb,
                (palette.lyric.alpha * frame.progressOpacity).roundToInt())
        }
    }

    override fun close() {
        trackEdge.close()
        playedEdge.close()
        flow?.close()
        flow = null
        glass.close()
    }

    // Playback moves the cap, but both gradients span the entire track.
    private class ProgressEdge : AutoCloseable {
        private var paint: Paint? = null
        private var lastStart = Float.NaN
        private var lastEnd = Float.NaN
        private var lastColor = 0

        fun draw(canvas: Canvas, start: Float, end: Float, filled: Float, y: Float, color: Int, alpha: Int) {
            val brush = paint ?: Paint().apply { isAntiAlias = true }.also { paint = it }
            val argb = (color and 0xffffff) or (alpha shl 24)
            if (start != lastStart || end != lastEnd || argb != lastColor) {
                val red = (color ushr 16 and 255) / 255f
                val green = (color ushr 8 and 255) / 255f
                val blue = (color and 255) / 255f
                val clear = Color4f(red, green, blue, 0f)
                val solid = Color4f(red, green, blue, alpha / 255f)
                val stops = Gradient.Colors(arrayOf(clear, solid, solid, clear),
                    floatArrayOf(0f, .06f, .94f, 1f), FilterTileMode.CLAMP)
                Shader.makeLinearGradient(start, 0f, end, 0f, Gradient(stops)).use { brush.shader = it }
                lastStart = start
                lastEnd = end
                lastColor = argb
            }
            canvas.drawRRect(RRect.makeXYWH(start - .75f, y - .75f, filled - start + 1.5f, 1.5f, .75f), brush)
        }

        override fun close() {
            paint?.close()
            paint = null
        }
    }
}
