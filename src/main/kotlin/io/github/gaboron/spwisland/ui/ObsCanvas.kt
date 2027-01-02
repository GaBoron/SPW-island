// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.ui

import com.sun.jna.Native
import io.github.gaboron.spwisland.core.*
import io.github.gaboron.spwisland.platform.ObsChannel
import io.github.gaboron.spwisland.ui.gpu.IslandGpuFrame
import io.github.gaboron.spwisland.ui.gpu.IslandGpuScene
import io.github.gaboron.spwisland.ui.gpu.ShapeCommands
import org.jetbrains.skia.*
import java.awt.Rectangle
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.roundToInt

/** Worker-confined playback view. No AWT peer, desktop sampling or input state. */
internal class ObsCanvas(nanoTime: () -> Long = System::nanoTime) : AutoCloseable {
    /** Pixels are borrowed until the next render; maskToken identifies the lower-plane mask in-process. */
    data class Frame(val width: Int, val height: Int, val material: Int, val pixels: ByteBuffer, val maskToken: Any? = null)
    private data class MaskKey(val shape: IslandHoverGeometry.MaskKey, val width: Int, val height: Int)

    private val scene = IslandGpuScene(nanoTime)
    var maskRedraws = 0L
        private set
    private val layouts = IslandLyricsLayout.Cache()
    private val presentation = PlaybackPresentation()
    private var width = 0.0
    private var height = 0.0
    private val commands = ShapeCommands()
    private var previousHover: IslandHoverGeometry.Frame? = null
    private var maskKey: MaskKey? = null
    private var maskToken: Any? = null
    private var pixels = ByteBuffer.allocateDirect(0)
    private var surface: Surface? = null

    fun render(snapshot: PlaybackSnapshot, options: IslandSettings, levels: FloatArray, dt: Double): Frame {
        val instant = !presentation.initialized || !options.performance.animateLayout
        val visible = presentation.select(snapshot, options, dt, snapTransition = instant)
        val layout = layouts.forSnapshot(snapshot, options, visible)
        val size = layout.size(options.maxWidth)
        val factor = presentation.sizeFactor(dt, instant)
        width += (size.width - width) * factor
        height += (size.height - height) * factor
        if (abs(width - size.width) < .01) width = size.width.toDouble()
        if (abs(height - size.height) < .01) height = size.height.toDouble()
        val w = width.roundToInt()
        val h = height.roundToInt()
        val content = IslandContentGeometry.from(Rectangle(w, h), width, height,
            IslandAnchor.TOP_CENTER, options.notch, options.cornerRoundness)
        val hover = IslandHoverGeometry.frame(w, h, options.notch, options.cornerRoundness,
            IslandHoverMotion.Pose.SHOWN, previousHover)
        previousHover = hover
        presentation.updateProgress(snapshot, options, eligible = true, dtSeconds = dt, instant = instant)
        presentation.smoothBands(levels, dt)
        val material = when (options.desktopBackdrop) {
            IslandBackgroundStyle.GAUSSIAN_BLUR -> 1
            IslandBackgroundStyle.LIQUID_GLASS -> 2
            else -> 0
        }
        val frame = IslandGpuFrame(w, h, content, null, options, snapshot, layout,
            presentation.bands, presentation.transition, presentation.progressMode,
            presentation.progressOpacity, null, null, emptyList(), null, null, null, material != 0)
        val scale = minOf(options.obsScale / 100.0, ObsChannel.MAX_WIDTH.toDouble() / w, ObsChannel.MAX_HEIGHT.toDouble() / h)
        val pw = (w * scale).roundToInt().coerceAtLeast(1)
        val ph = (h * scale).roundToInt().coerceAtLeast(1)
        val targetHeight = if (material == 0) ph else 2 * ph
        val bytes = pw * targetHeight * 4
        if (surface?.width != pw || surface?.height != targetHeight) {
            maskKey = null
            maskToken = null
            surface?.close()
            surface = null
            // Keep a strong reference for the lifetime of the raster surface, including during resize.
            if (pixels.capacity() < bytes) pixels = ByteBuffer.allocateDirect(maxOf(bytes, pixels.capacity() * 3 / 2))
            val address = com.sun.jna.Pointer.nativeValue(Native.getDirectBufferPointer(pixels))
            surface = Surface.makeRasterDirect(ImageInfo.makeN32Premul(pw, targetHeight), address, pw * 4)
        }
        val canvas = checkNotNull(surface).canvas
        canvas.save()
        try {
            canvas.clipRect(Rect.makeWH(pw.toFloat(), ph.toFloat()))
            canvas.clear(0)
            canvas.scale(pw.toFloat() / w, ph.toFloat() / h)
            scene.paint(canvas, frame, hover)
        } finally { canvas.restore() }
        if (material != 0) {
            val nextKey = MaskKey(hover.maskKey, pw, ph)
            if (maskKey != nextKey || maskToken == null) {
                maskKey = null
                maskToken = null
                drawMask(canvas, pw, ph, hover)
                maskKey = nextKey
                maskToken = Any()
                maskRedraws++
            }
        } else {
            maskKey = null
            maskToken = null
        }
        return Frame(pw, ph, material, pixels.slice(0, bytes).asReadOnlyBuffer(), maskToken)
    }

    // Red preserves the exact contour. Green is a smooth height field for the lens normals.
    private fun drawMask(canvas: Canvas, width: Int, height: Int, hover: IslandHoverGeometry.Frame) {
        canvas.save()
        try {
            canvas.translate(0f, height.toFloat())
            canvas.clipRect(Rect.makeWH(width.toFloat(), height.toFloat()))
            canvas.clear(Color.BLACK)
            canvas.scale(width.toFloat() / hover.maskKey.width, height.toFloat() / hover.maskKey.height)
            commands.path(hover.shape).use { path ->
                Paint().use { paint ->
                    paint.isAntiAlias = true
                    paint.color = Color.RED
                    canvas.drawPath(path, paint)
                    paint.blendMode = BlendMode.PLUS
                    paint.color = Color.GREEN
                    MaskFilter.makeBlur(FilterBlurMode.NORMAL, 5f, true).use { blur ->
                        paint.maskFilter = blur
                        canvas.drawPath(path, paint)
                    }
                }
            }
        } finally { canvas.restore() }
    }

    override fun close() {
        maskKey = null
        maskToken = null
        surface?.close()
        surface = null
        scene.close()
    }
}
