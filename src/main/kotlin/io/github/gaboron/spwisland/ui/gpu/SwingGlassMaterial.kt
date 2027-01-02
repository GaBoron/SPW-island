// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.ui.gpu

import io.github.gaboron.spwisland.core.IslandBackgroundStyle
import io.github.gaboron.spwisland.core.PerformanceProfile
import io.github.gaboron.spwisland.platform.SkikoRuntime
import io.github.gaboron.spwisland.platform.WindowsDesktopBackdrop
import io.github.gaboron.spwisland.platform.WindowsGaussianBlur
import io.github.gaboron.spwisland.platform.WindowsGpuInput
import io.github.gaboron.spwisland.platform.WindowsGpuTextureImport
import io.github.gaboron.spwisland.ui.LiquidGlassSurface
import org.jetbrains.skia.Canvas
import org.jetbrains.skia.Rect
import org.jetbrains.skia.SamplingMode
import org.jetbrains.skiko.FrameBuffering
import org.jetbrains.skiko.GraphicsApi
import org.jetbrains.skiko.SkiaLayer
import org.jetbrains.skiko.SkikoRenderDelegate
import java.awt.Point
import java.awt.Window
import java.awt.geom.RoundRectangle2D
import java.util.concurrent.TimeUnit
import javax.swing.JLayeredPane
import javax.swing.RootPaneContainer
import javax.swing.SwingUtilities
import javax.swing.Timer
import kotlin.math.ceil
import kotlin.math.floor

/** Desktop publications and Swing changes drive auxiliary Direct3D frames. */
internal class SwingGlassMaterial(private val owner: Window, private val surface: LiquidGlassSurface,
                                  private val changed: () -> Unit,
                                  private val report: (Throwable) -> Unit) : AutoCloseable {
    data class Request(val width: Int, val height: Int, val arc: Double, val tint: Int, val style: IslandBackgroundStyle,
                       val scaleX: Float, val scaleY: Float, val screenX: Int, val screenY: Int)
    private val maintenance = Timer(
        TimeUnit.NANOSECONDS.toMillis(PerformanceProfile.STANDARD.screenCheckIntervalNs).toInt()
    ) { checkWindow() }
    private var nextInputCheck = 0L
    private var layer: SkiaLayer? = null
    private var bridge: WindowsGpuTextureImport? = null
    private var backdrop: WindowsDesktopBackdrop? = null
    private var inputPeer: WindowsGpuInput? = null
    private var input: SwingGlassInput? = null
    private var content: SwingGlassContent? = null
    private val blur = WindowsGaussianBlur(owner)
    private var optics: SwingGlassOptics? = null
    private var resources: IslandGpuResources? = null
    private var request: Request? = null
    private var shapeWidth = -1
    private var shapeHeight = -1
    private var shapeArc = Double.NaN
    private var shape: RoundRectangle2D? = null
    private var inputWidth = -1
    private var inputHeight = -1
    private var inputArc = Double.NaN
    private var inputConfig: java.awt.GraphicsConfiguration? = null
    private var inputShapeKey = Any()
    private val pointScratch = Point()
    private var drawing = false
    private var firstGlass = false
    private var failed = false
    private var failureQueued = false
    private var closed = false
    val ready: Boolean get() = firstGlass || failed
    val active: Boolean get() = layer != null && !failed && !failureQueued && !closed

    fun prepare(next: Request) {
        if (closed || failed) return
        val previous = request
        request = next
        try {
            if (layer == null) install()
            if (previous?.width != next.width || previous.height != next.height ||
                previous.scaleX != next.scaleX || previous.scaleY != next.scaleY) content?.invalidate()
            if (previous != next) draw()
        } catch (error: Throwable) { failLater(error) }
    }

    private fun install() {
        SkikoRuntime.load()
        resources = IslandGpuResources()
        content = SwingGlassContent(surface::paintGpuContent)
        val created = SkiaLayer(isVsyncEnabled = true, isVsyncFramelimitFallbackEnabled = true,
            frameBuffering = FrameBuffering.DOUBLE, renderApi = GraphicsApi.DIRECT3D)
        layer = created
        created.transparency = true
        created.isFocusable = false
        val gpu = WindowsGpuTextureImport(created).also { bridge = it }
        created.renderDelegate = SkikoRenderDelegate { canvas, _, _, _ ->
            drawing = true
            try {
                check(created.renderApi == GraphicsApi.DIRECT3D) { "辅助窗口 Direct3D 绘制不可用" }
                gpu.locked { paint(canvas) }
            } catch (error: Throwable) { failLater(error) }
            finally { drawing = false }
        }
        val parent = (owner as RootPaneContainer).layeredPane
        parent.add(created, JLayeredPane.DRAG_LAYER)
        resize()
        // Stock Skiko creates the D3D context during playback. Warm it while the owner is hidden.
        created.renderImmediately()
        inputPeer = WindowsGpuInput(owner)
        input = SwingGlassInput(listOf(checkNotNull(inputPeer).component, created.canvas),
            surface, owner, ::invalidateContent)
    }

    private fun resize() {
        val current = layer ?: return
        val next = request ?: return
        val parent = current.parent ?: return
        pointScratch.setLocation(0, 0)
        val p = SwingUtilities.convertPoint(surface, pointScratch, parent)
        if (current.x != p.x || current.y != p.y || current.width != next.width || current.height != next.height)
            current.setBounds(p.x, p.y, next.width, next.height)
    }

    fun invalidateContent() {
        if (!active) return
        content?.invalidate()
        if (!drawing) draw()
    }

    fun draw() {
        if (!active || drawing) return
        val current = layer ?: return
        val next = request ?: return
        try {
            resize()
            val config = owner.graphicsConfiguration
            if (inputWidth != next.width || inputHeight != next.height || inputArc != next.arc || inputConfig != config) {
                inputWidth = next.width; inputHeight = next.height; inputArc = next.arc; inputConfig = config
                inputShapeKey = Any()
            }
            inputPeer?.update(inputShapeKey, false) {
                RoundRectangle2D.Double(0.0, 0.0, next.width.toDouble(), next.height.toDouble(), next.arc, next.arc)
            }
            pointScratch.setLocation(0, 0)
            val p = SwingUtilities.convertPoint(surface, pointScratch, owner)
            if (shapeWidth != next.width || shapeHeight != next.height || shapeArc != next.arc) {
                shapeWidth = next.width; shapeHeight = next.height; shapeArc = next.arc
                shape = RoundRectangle2D.Double(.5, .5, next.width - 1.0, next.height - 1.0, next.arc, next.arc)
            }
            if (next.style == IslandBackgroundStyle.GAUSSIAN_BLUR) {
                backdrop?.close()
                backdrop = null
                optics?.close()
                optics = null
                blur.update(checkNotNull(shape), p.x, p.y, next.scaleX, next.scaleY)
            } else {
                blur.close()
                val source = backdrop ?: WindowsDesktopBackdrop(::failLater, bridge, filterUnchanged = true) {
                    backdropChanged()
                }.also { backdrop = it }
                val padding = IslandGlassShaders.CAPTURE_PADDING
                val left = floor((p.x - padding) * next.scaleX).toInt()
                val top = floor((p.y - padding) * next.scaleY).toInt()
                val right = ceil((p.x + next.width + padding) * next.scaleX).toInt()
                val bottom = ceil((p.y + next.height + padding) * next.scaleY).toInt()
                source.request(owner, inputPeer?.captureWindow,
                    left, top, right - left, bottom - top, allowHidden = true)
            }
            if (owner.isVisible) current.needRender() else current.renderImmediately()
        } catch (error: Throwable) { failLater(error) }
    }

    private fun paint(canvas: Canvas) {
        val next = request ?: return
        val cache = checkNotNull(resources)
        val foreground = checkNotNull(content)
        foreground.update(next.width, next.height, next.scaleX, next.scaleY)
        val path = cache.path(shape ?: return)
        pointScratch.setLocation(0, 0)
        val p = SwingUtilities.convertPoint(surface, pointScratch, owner)
        val sample = backdrop?.sample(p.x, p.y, next.scaleX, next.scaleY)
        canvas.clear(0)
        var glass = false
        canvas.scoped {
            canvas.scale(next.scaleX, next.scaleY)
            if (next.style == IslandBackgroundStyle.GAUSSIAN_BLUR) {
                // Native blur and the opaque fallback are both immediately presentable.
                canvas.drawPath(path, cache.fill(next.tint, if (blur.active) .82f else 1f))
                glass = true
            } else {
                val lens = optics ?: SwingGlassOptics().also { optics = it }
                glass = lens.draw(canvas, path, sample, next.arc, next.tint, bridge?.context)
                if (!glass) canvas.drawPath(path, cache.fill(next.tint))
            }
            if (!blur.active) canvas.drawPath(path, cache.stroke(surface.surfaceBorder.rgb, 1f))
            canvas.scoped {
                canvas.clipPath(path, org.jetbrains.skia.ClipMode.INTERSECT, true)
                if (blur.active) cache.blurBorder(canvas, path)
                foreground.image?.let { image -> canvas.drawImageRect(image,
                    Rect.makeWH(image.width.toFloat(), image.height.toFloat()),
                    Rect.makeWH(next.width.toFloat(), next.height.toFloat()), SamplingMode.LINEAR, null, true) }
            }
        }
        if (glass && !firstGlass) {
            firstGlass = true
            SwingUtilities.invokeLater { if (!closed && !failed) changed() }
        }
    }

    private fun backdropChanged() {
        if (!active || drawing) return
        try {
            // The capture worker already owns the crop. Do not signal it again on publication.
            if (owner.isVisible) layer?.needRender() else layer?.renderImmediately()
        } catch (error: Throwable) { failLater(error) }
    }

    fun windowShown() {
        if (!active || !owner.isVisible || maintenance.isRunning) return
        maintenance.start()
        draw()
    }

    private fun checkWindow() {
        if (!active || !owner.isVisible) {
            maintenance.stop()
            return
        }
        try {
            surface.refreshGpuFrame()
            val now = System.nanoTime()
            if (now >= nextInputCheck) {
                nextInputCheck = now + PerformanceProfile.STANDARD.topmostCheckIntervalNs
                inputPeer?.verifyNativeState()
            }
        } catch (error: Throwable) { failLater(error) }
    }

    fun initializationTimedOut() {
        if (!ready && !closed) fail(IllegalStateException("辅助窗口背景材质初始化超时，本次使用经典背景"))
    }

    private fun failLater(error: Throwable) {
        if (closed || failed || failureQueued) return
        failureQueued = true
        SwingUtilities.invokeLater { if (!closed) fail(error) }
    }

    private fun fail(error: Throwable) {
        if (closed || failed) return
        failed = true
        release()
        report(IllegalStateException("辅助窗口 GPU 绘制不可用，使用经典背景", error))
        changed()
        surface.repaint()
    }

    private fun release() {
        maintenance.stop()
        blur.close()
        val releaseScene = {
            backdrop?.close(); backdrop = null
            optics?.close(); optics = null
            content?.close(); content = null
            resources?.close(); resources = null
        }
        bridge?.locked(releaseScene) ?: releaseScene()
        input?.close(); input = null
        inputPeer?.close(); inputPeer = null
        val previous = layer
        layer = null
        previous?.let {
            if (it.isDisplayable && it.parent != null) it.parent.remove(it)
            else { it.parent?.remove(it); it.detach() }
        }
        bridge = null
    }

    override fun close() {
        if (closed) return
        closed = true
        release()
    }
}
