// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.ui

import com.sun.jna.Native
import io.github.gaboron.spwisland.core.*
import io.github.gaboron.spwisland.longtone.LongToneAnalysis
import io.github.gaboron.spwisland.platform.ObsChannel
import io.github.gaboron.spwisland.ui.gpu.IslandGpuFrame
import io.github.gaboron.spwisland.ui.gpu.IslandGpuScene
import io.github.gaboron.spwisland.ui.gpu.ShapeCommands
import org.jetbrains.skia.*
import java.awt.Rectangle
import java.nio.ByteBuffer
import kotlin.math.exp
import kotlin.math.roundToInt

/** Worker-confined playback view. No AWT peer, desktop sampling or input state. */
internal class ObsCanvas : AutoCloseable {
    /** Pixels are borrowed until the next render. */
    data class Frame(val width: Int, val height: Int, val material: Int, val pixels: ByteBuffer)

    private val scene = IslandGpuScene()
    private val layouts = IslandLyricsLayout.Cache()
    private val active = ActiveLyrics()
    private val tones = LongToneAnalysis()
    private val progress = IslandProgressTransition()
    private val bands = FloatArray(4)
    private var previous: PlaybackSnapshot? = null
    private var outgoing: PlaybackSnapshot? = null
    private var lines = emptyList<LyricLine>()
    private var transition = 1.0
    private var width = 0.0
    private var height = 0.0
    private val commands = ShapeCommands()
    private var maskKey: IslandHoverGeometry.MaskKey? = null
    private var pixels = ByteBuffer.allocateDirect(0)
    private var surface: Surface? = null

    fun render(snapshot: PlaybackSnapshot, options: IslandSettings, levels: FloatArray, dt: Double): Frame {
        val visible = active.select(snapshot, options.experimentalMultiLine)
        val instant = previous == null || !options.performance.animateLayout
        if (visible != lines || previous?.track != snapshot.track) {
            outgoing = previous?.takeIf { it.track == snapshot.track }
            transition = 0.0
            lines = visible
        }
        previous = snapshot
        transition = if (instant) 1.0 else (transition + dt / .65).coerceAtMost(1.0)
        if (transition == 1.0) outgoing = null
        val layout = layouts.forSnapshot(snapshot, options, visible)
        val size = layout.size(options.maxWidth)
        val factor = if (instant) 1.0 else 1 - exp(-dt * 15)
        width += (size.width - width) * factor
        height += (size.height - height) * factor
        val w = width.roundToInt()
        val h = height.roundToInt()
        val content = IslandContentGeometry.from(Rectangle(w, h), width, height,
            IslandAnchor.TOP_CENTER, options.notch, options.cornerRoundness)
        val hover = IslandHoverGeometry.frame(w, h, options.notch, options.cornerRoundness, IslandHoverMotion.Pose.SHOWN)
        progress.update(options.performance.renderBackgroundProgress && snapshot.track != null &&
            snapshot.metadata.durationMs > 0 && snapshot.status != PlaybackStatus.IDLE, options.backgroundProgress, dt, instant)
        for (i in bands.indices) {
            val target = levels[i]
            bands[i] += (target - bands[i]) * (1 - exp(-dt * if (target > bands[i]) 28 else 9)).toFloat()
        }
        val material = when (options.desktopBackdrop) {
            IslandBackgroundStyle.GAUSSIAN_BLUR -> 1
            IslandBackgroundStyle.LIQUID_GLASS -> 2
            else -> 0
        }
        val frame = IslandGpuFrame(w, h, content, null, options, snapshot, outgoing, layout,
            outgoing?.let { layouts.forSnapshot(it, options) }, tones, bands, transition, progress.mode,
            progress.opacity, null, null, emptyList(), null, null, null, material != 0)
        val scale = minOf(options.obsScale / 100.0, ObsChannel.MAX_WIDTH.toDouble() / w, ObsChannel.MAX_HEIGHT.toDouble() / h)
        val pw = (w * scale).roundToInt().coerceAtLeast(1)
        val ph = (h * scale).roundToInt().coerceAtLeast(1)
        val targetHeight = if (material == 0) ph else 2 * ph
        val bytes = pw * targetHeight * 4
        if (surface?.width != pw || surface?.height != targetHeight) {
            maskKey = null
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
        if (material != 0 && maskKey != hover.maskKey) {
            drawMask(canvas, pw, ph, hover)
            maskKey = hover.maskKey
        } else if (material == 0) maskKey = null
        return Frame(pw, ph, material, pixels.slice(0, bytes).asReadOnlyBuffer())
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
        surface?.close()
        scene.close()
    }
}
