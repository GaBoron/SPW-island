// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.ui.gpu

import io.github.gaboron.spwisland.diagnostics.IslandLog

import io.github.gaboron.spwisland.platform.WindowsDesktopBackdrop
import org.jetbrains.skia.*
import java.awt.Shape
import kotlin.math.roundToInt

/** Composes the ported Backdrop material; content remains in the original scene. */
internal class IslandLiquidGlass : AutoCloseable {
    private var effect: RuntimeEffect? = null
    private var builder: RuntimeShaderBuilder? = null
    private val contour = IslandGlassContour()
    private val background = IslandGlassImage()
    private var highlight: IslandGlassHighlight? = null
    private var shader: Shader? = null
    private var paint: Paint? = null
    private var materialEffect: RuntimeEffect? = null
    private var materialBuilder: RuntimeShaderBuilder? = null
    private var materialValid = false
    private var lastOpacity = 0
    private var lastProgressX = 0f
    private var lastShade = 0
    var materialShader: Shader? = null
        private set
    private var contourGeneration = -1L
    private var backgroundGeneration = -1L
    private var lensSize = 0f
    private var direct: DirectContext? = null
    private var deviceScale = 1f
    var failure: String? = null
        private set

    fun draw(canvas: Canvas, path: Path, shape: Shape, geometry: Any, nominalSize: Float,
             sample: WindowsDesktopBackdrop.Sample, opacity: Int, progress: Float,
             progressOpacity: Float, width: Int, context: DirectContext? = null): Boolean {
        if (failure != null) return false
        val bounds = path.bounds
        if (!sample.covers(bounds.left, bounds.top, bounds.right, bounds.bottom,
                IslandGlassShaders.CAPTURE_PADDING)) return false
        return try {
            val program = builder ?: run {
                val compiled = RuntimeEffect.makeForShader(IslandGlassShaders.LENS)
                effect = compiled
                RuntimeShaderBuilder(compiled).also { builder = it }
            }
            contour.update(path, shape, geometry, sample.scaleX, sample.scaleY, context)
            background.update(sample, bounds, context)
            val geometryChanged = contourGeneration != contour.generation || lensSize != nominalSize
            val target = paint ?: Paint().apply { isAntiAlias = true }.also { paint = it }
            if (geometryChanged) {
                program.child("contour", checkNotNull(contour.shader))
                program.uniform("fieldScale", sample.scaleX, sample.scaleY)
                program.uniform("fieldOrigin", contour.originX, contour.originY)
                // Shared optics scale down only while the existing shape collapses.
                val collapseScale = (minOf(bounds.width, bounds.height) / nominalSize.coerceAtLeast(.001f))
                    .coerceIn(.0001f, 1f)
                program.uniform("refractionHeight", IslandGlassShaders.LENS_HEIGHT * collapseScale)
                program.uniform("blurTransitionHeight", IslandGlassShaders.BLUR_TRANSITION_HEIGHT * collapseScale)
                program.uniform("refractionAmount", -IslandGlassShaders.LENS_AMOUNT * collapseScale)
                program.uniform("chromaticSpread", IslandGlassShaders.CHROMATIC_SPREAD * collapseScale)
                contourGeneration = contour.generation
                lensSize = nominalSize
            }
            val imageChanged = backgroundGeneration != background.generation
            if (imageChanged) {
                background.bind(program)
                backgroundGeneration = background.generation
            }
            if (geometryChanged || imageChanged) {
                val next = program.makeShader()
                shader?.close()
                shader = next
                materialValid = false
            }
            direct = context
            deviceScale = sample.scaleY
            target.shader = material(opacity, progress, progressOpacity, width)
            canvas.drawPath(path, target)
            true
        } catch (error: Throwable) {
            IslandLog.failure("IslandLiquidGlass", "caught.error", error); disable(error); false }
    }

    private fun material(opacity: Int, progress: Float, progressOpacity: Float, width: Int): Shader {
        // With no visible fill, playback time does not change any material pixel.
        val shade = (25.5f * progressOpacity).roundToInt().coerceIn(0, 255)
        val progressX = if (shade == 0) 0f else width * progress
        if (materialValid && lastOpacity == opacity && lastProgressX == progressX && lastShade == shade) {
            return checkNotNull(materialShader)
        }
        val program = materialBuilder ?: run {
            val compiled = RuntimeEffect.makeForShader(IslandGlassShaders.MATERIAL)
            materialEffect = compiled
            RuntimeShaderBuilder(compiled).apply { uniform("surfaceTint", 0f, 0f, 0f) }.also { materialBuilder = it }
        }
        program.child("lens", checkNotNull(shader))
        program.uniform("surfaceAlpha", (.5f * opacity / 100f * 255f).roundToInt().coerceIn(0, 255) / 255f)
        program.uniform("progressX", progressX)
        program.uniform("progressShade", shade / 255f)
        val next = program.makeShader()
        materialShader?.close(); materialShader = next
        lastOpacity = opacity; lastProgressX = progressX; lastShade = shade; materialValid = true
        return next
    }

    fun drawHighlight(canvas: Canvas, path: Path) {
        if (failure != null) return
        try {
            val renderer = highlight ?: IslandGlassHighlight().also { highlight = it }
            renderer.draw(canvas, path, contour, deviceScale, direct)
        } catch (error: Throwable) {
            IslandLog.failure("IslandLiquidGlass", "caught.error", error); disable(error) }
    }

    private fun disable(error: Throwable) {
        failure = error.message ?: error.javaClass.simpleName
        close()
        IslandLog.failure("rendering", "glass.classic_fallback", error)
    }

    override fun close() {
        direct = null
        paint?.close(); paint = null
        materialShader?.close(); materialShader = null
        materialBuilder?.close(); materialBuilder = null
        materialEffect?.close(); materialEffect = null; materialValid = false
        shader?.close(); shader = null
        highlight?.close(); highlight = null
        contour.close(); background.close()
        builder?.close(); builder = null
        effect?.close(); effect = null
        contourGeneration = -1L
        backgroundGeneration = -1L
    }
}
