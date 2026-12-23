// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.ui.gpu

import io.github.gaboron.spwisland.diagnostics.IslandLog
import io.github.gaboron.spwisland.telemetry.TelemetryError
import io.github.gaboron.spwisland.telemetry.TelemetryGpuSource
import io.github.gaboron.spwisland.telemetry.TelemetryService

import io.github.gaboron.spwisland.platform.AwtGraphicsDiagnostics
import io.github.gaboron.spwisland.platform.SkikoRuntime
import io.github.gaboron.spwisland.platform.WindowsGpuInput
import io.github.gaboron.spwisland.platform.WindowsGaussianBlur
import io.github.gaboron.spwisland.platform.WindowsDesktopBackdrop
import io.github.gaboron.spwisland.platform.WindowsGpuTextureImport
import io.github.gaboron.spwisland.core.IslandBackgroundStyle
import io.github.gaboron.spwisland.core.GlassStatus
import io.github.gaboron.spwisland.core.desktopBackdrop
import io.github.gaboron.spwisland.ui.IslandSurface
import org.jetbrains.skia.Canvas
import org.jetbrains.skiko.*
import javax.swing.SwingUtilities
import java.awt.Window
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import java.awt.geom.AffineTransform

/** A hidden frame still clears the previous image without sampling the desktop or preparing lyrics. */
internal inline fun IslandSurface.drawOverlay(canvas: Canvas, scale: AffineTransform, content: () -> Unit) {
    canvas.clear(0)
    if (!hoverPose.fullyHidden) canvas.scoped {
        canvas.scale(scale.scaleX.toFloat(), scale.scaleY.toFloat())
        canvas.translate(island.x.toFloat(), island.y.toFloat())
        content()
    }
}

/** Owns the native GPU layer, bounded vector cache and input bridge for one overlay. */
internal class IslandGpuRenderer(private val owner: Window, private val surface: IslandSurface,
                                  private val report: (Throwable) -> Unit,
                                  private val stop: (Throwable) -> Unit) : AutoCloseable {
    private var scene: IslandGpuScene? = null
    private var presentation: GlassPresentationTiming? = null
    private var layer: SkiaLayer? = null
    private var input: IslandGpuInput? = null
    private var nativeInput: WindowsGpuInput? = null
    private var backdrop: WindowsDesktopBackdrop? = null
    private val blur = WindowsGaussianBlur(owner)
    private var inputSuppressed = false
    private var textureImport: WindowsGpuTextureImport? = null
    private var cachedRenderGpu: String? = null
    private var renderGpuProbed = false
    private val requiredRenderApi = GraphicsApi.DIRECT3D
    @Volatile var frames = 0L
        private set
    var cropRequests = 0L
        private set
    val active get() = layer != null
    fun diagnosticState(): Map<String, Any?> = mapOf(
        "requestedBackend" to requiredRenderApi,
        "vsync" to layer?.properties?.isVsyncEnabled,
        "actualBackend" to layer?.renderApi?.name,
        "gpuActive" to active,
        "layerDisplayable" to layer?.isDisplayable, "layerShowing" to layer?.isShowing,
        "renderer" to layer?.renderInfo,
        "awtCanvasGraphics" to AwtGraphicsDiagnostics.read(layer?.canvas?.graphicsConfiguration)
    )
    val flowFailure get() = scene?.flowFailure
    val glassStatus get() = when {
        surface.island.settings.desktopBackdrop == IslandBackgroundStyle.GAUSSIAN_BLUR -> blur.status
        scene?.glassFailure != null -> GlassStatus("使用经典背景", scene?.glassFailure.orEmpty(), warning = true)
        scene?.glassWaitingForCrop == true -> GlassStatus("等待桌面图像", "等待完整的单屏后景，暂用经典背景。")
        else -> backdrop?.status ?: GlassStatus("等待桌面捕获")
    }
    private val visibility = object : ComponentAdapter() {
        override fun componentHidden(event: ComponentEvent) {
            IslandLog.guard("IslandGpuRenderer", "componentHidden.callback_failed") {
                if (!owner.isVisible) {
                    blur.close()
                    backdrop?.close()
                    backdrop = null
                }
            }
        }
    }
    init { owner.addComponentListener(visibility) }

    fun install() {
        if (layer != null || !owner.isDisplayable) return
        try {
            SkikoRuntime.load()
            val painter = IslandGpuScene().also { scene = it }
            // The overlay already has a display clock and conflated capture wakes.
            // Present(0) lets the compositor supersede queued frames on this flip chain.
            val timing = GlassPresentationTiming().also { presentation = it }
            val created = SkiaLayer(isVsyncEnabled = false, isVsyncFramelimitFallbackEnabled = true,
                frameBuffering = FrameBuffering.DOUBLE,
                renderApi = requiredRenderApi, analytics = timing)
            layer = created
            val gpu = WindowsGpuTextureImport(created).also { textureImport = it }
            created.transparency = true
            created.isFocusable = false
            created.renderDelegate = SkikoRenderDelegate { canvas, _, _, _ ->
                IslandLog.guard("IslandGpuRenderer", "SkikoRenderDelegate.callback_failed") {
                    timing.sourceNs = null
                    val started = System.nanoTime()
                    try {
                        val paint = {
                            IslandLog.guard("IslandGpuRenderer", "SkikoRenderDelegate.callback_failed") {
                                checkRenderApi(created)
                                val scale = owner.graphicsConfiguration.defaultTransform
                                surface.drawOverlay(canvas, scale) {
                                    val frame = surface.island.gpuFrame(blur.active)
                                    val sample = backdrop?.sample(surface.island.x, surface.island.y,
                                        scale.scaleX.toFloat(), scale.scaleY.toFloat())
                                    painter.paint(canvas, frame, surface.hoverFrame(), sample, gpu.context)
                                    if (!painter.glassWaitingForCrop && painter.glassFailure == null)
                                        timing.sourceNs = sample?.freshSourceNs
                                }
                                frames++
                            }
                        }
                        surface.duringFrame { gpu.locked(paint) }
                        surface.frameProduced(started, created.renderApi.name)
                    } catch (error: Throwable) {
                        IslandLog.failure("IslandGpuRenderer", "caught.error", error);
                        SwingUtilities.invokeLater {
                            IslandLog.guard("IslandGpuRenderer", "invokeLater.callback_failed") {
                                if (layer === created) stop(error)
                            }
                        }
                    }
                }
            }
            surface.gpuRedraw = ::draw
            surface.add(created); surface.setComponentZOrder(created, 0)
            IslandLog.attempt("rendering", "layer_sample.failed", ::diagnosticState)
                .onSuccess {
                    IslandLog.event("rendering", "gpu_layer.created", it)
                    reportTelemetryEnvironment()
                }
            // Adding the native peer may silently select a different backend.
            checkRenderApi(created)
            resize()
            nativeInput = WindowsGpuInput(owner)
            input = IslandGpuInput(nativeInput?.component ?: created.canvas, surface, ::draw)
        } catch (error: Throwable) {
            IslandLog.failure("IslandGpuRenderer", "caught.error", error)
            TelemetryService.shared.recordError(TelemetryError.RENDER_INIT_FAILED)
            stop(error) }
    }

    private fun checkRenderApi(current: SkiaLayer) {
        // Skiko's Windows OpenGL transparency requires a different native window setup.
        // This AWT per-pixel alpha window and its input peer require Direct3D composition.
        check(current.renderApi == requiredRenderApi) {
            "词岛透明窗口需要 $requiredRenderApi，实际 GPU 后端为 ${current.renderApi}"
        }
    }

    private fun resize() {
        layer?.let {
            if (it.x != 0 || it.y != 0 || it.width != surface.width || it.height != surface.height)
                it.setBounds(0, 0, surface.width, surface.height)
        }
    }

    fun draw() {
        val current = layer ?: return
        try {
            // Catch runtime backend changes even when no render delegate is invoked.
            checkRenderApi(current)
            val telemetry = TelemetryService.shared
            if (telemetry.needsRenderBackend || (telemetry.needsRenderGpu && resolveRenderGpu(current) != null)) {
                reportTelemetryEnvironment()
            }
            resize()
            if (owner.isDisplayable && current.isDisplayable) {
                val settings = surface.island.settings
                val scale = owner.graphicsConfiguration.defaultTransform
                input?.setInteractive(!inputSuppressed && surface.hoverPose.fullyShown)
                nativeInput?.update(listOf(surface.island.bounds, surface.hoverFrame().maskKey, scale.scaleX, scale.scaleY),
                    inputSuppressed || settings.clickThrough || settings.autoHideOnHover ||
                        !surface.hoverPose.fullyShown, surface::inputRegion)
                val style = settings.desktopBackdrop.takeIf { !surface.hoverPose.fullyHidden && owner.isVisible }
                if (style != IslandBackgroundStyle.GAUSSIAN_BLUR) blur.close()
                // Only the refractive lens needs to read desktop pixels.
                if (style == IslandBackgroundStyle.LIQUID_GLASS && !inputSuppressed && scene?.glassFailure == null) {
                    val source = backdrop ?: WindowsDesktopBackdrop(report, textureImport,
                        wakeRenderer = textureImport?.backdropWake()) {
                        try {
                            if (layer === current && owner.isVisible && !surface.hoverPose.fullyHidden &&
                                scene?.glassFailure == null &&
                                surface.island.settings.desktopBackdrop == IslandBackgroundStyle.LIQUID_GLASS)
                                current.needRender()
                        } catch (error: Throwable) {
                            IslandLog.failure("IslandGpuRenderer", "caught.error", error); stop(error) }
                    }.also {
                        presentation?.resetInterval()
                        backdrop = it
                    }
                    // Request the landing area at the first bulge, so capture can keep up with the drop.
                    // Keep the crop stable until it rejoins the main island.
                    val bounds = surface.hoverFrame().shape.bounds2D
                    surface.island.controlIsland?.let {
                        bounds.add(0.0, 0.0)
                        bounds.add(it.panelWidth.toDouble(), it.panelHeight.toDouble())
                    }
                    val padding = IslandGlassShaders.CAPTURE_PADDING
                    val left = (kotlin.math.floor((surface.island.x + bounds.minX - padding) * scale.scaleX / 32) * 32).toInt()
                    val top = (kotlin.math.floor((surface.island.y + bounds.minY - padding) * scale.scaleY / 32) * 32).toInt()
                    val right = (kotlin.math.ceil((surface.island.x + bounds.maxX + padding) * scale.scaleX / 32) * 32).toInt()
                    val bottom = (kotlin.math.ceil((surface.island.y + bounds.maxY + padding) * scale.scaleY / 32) * 32).toInt()
                    if (source.request(owner, nativeInput?.captureWindow, left, top, right - left, bottom - top)) {
                        cropRequests++
                    }
                } else {
                    backdrop?.close(); backdrop = null
                    if (style == IslandBackgroundStyle.GAUSSIAN_BLUR) {
                        TelemetryService.shared.recordEnvironment(capturePathRaw = "native_blur")
                        val frame = surface.hoverFrame()
                        blur.update(frame.shape, surface.island.x, surface.island.y,
                            scale.scaleX.toFloat(), scale.scaleY.toFloat(), frame.opacity.toFloat())
                    } else if (style == null) {
                        TelemetryService.shared.recordEnvironment(capturePathRaw = "none")
                    }
                }
                current.needRender()
            }
        } catch (error: Throwable) {
            IslandLog.failure("IslandGpuRenderer", "caught.error", error); stop(error) }
    }

    fun release() {
        blur.close()
        val closeResources = {
            backdrop?.close(); backdrop = null
            scene?.close(); scene = null
        }
        textureImport?.locked(closeResources) ?: closeResources()
        input?.close(); input = null
        nativeInput?.close(); nativeInput = null
        val previous = layer
        layer = null; surface.gpuRedraw = null
        previous?.let { if (it.isDisplayable && it.parent != null) surface.remove(it)
            else { if (it.parent != null) surface.remove(it); it.detach() } }
        presentation?.close()
        presentation = null
        textureImport = null
        cachedRenderGpu = null
        renderGpuProbed = false
    }

    fun reportTelemetryEnvironment() {
        val current = layer ?: return
        TelemetryService.shared.recordEnvironment(
            gpuRaw = resolveRenderGpu(current),
            renderBackendRaw = current.renderApi.name,
            gpuSource = TelemetryGpuSource.RENDERER
        )
    }

    private fun resolveRenderGpu(current: SkiaLayer): String? {
        presentation?.deviceName?.let { return it }
        if (!renderGpuProbed) {
            val adapter = extractAdapterName(current.renderInfo)
            if (adapter != null) {
                cachedRenderGpu = adapter
                renderGpuProbed = true
            } else if (frames > 0L) {
                renderGpuProbed = true
            }
        }
        return cachedRenderGpu
    }

    private fun extractAdapterName(renderInfo: String?): String? =
        renderInfo?.lineSequence()
            ?.firstOrNull { line ->
                line.contains("adapter", ignoreCase = true) || line.contains("device", ignoreCase = true)
            }
            ?.substringAfter(':', "")
            ?.trim()
            ?.takeIf { it.isNotEmpty() }

    fun raiseInputPeer() {
        nativeInput?.raiseTopmost()
    }

    /** Suspend input and desktop capture at the start of a policy collapse, before its last frame. */
    fun suppressInput(value: Boolean) {
        if (inputSuppressed == value) return
        inputSuppressed = value
        if (value) {
            input?.setInteractive(false)
            nativeInput?.hide()
            backdrop?.close()
            backdrop = null
        }
    }

    override fun close() { owner.removeComponentListener(visibility); release() }
}
