// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.ui.gpu

import io.github.gaboron.spwisland.platform.WindowsDesktopBackdrop
import org.jetbrains.skia.*
import kotlin.math.ceil

/** Fixed-window geometry, with the desktop image and all optical work kept in the GPU scene. */
internal class SwingGlassOptics : AutoCloseable {
    private val background = IslandGlassImage()
    private var lensEffect: RuntimeEffect? = null
    private var lens: RuntimeShaderBuilder? = null
    private var materialEffect: RuntimeEffect? = null
    private var material: RuntimeShaderBuilder? = null
    private var highlightEffect: RuntimeEffect? = null
    private var highlight: RuntimeShaderBuilder? = null
    private var fill: Paint? = null
    private var edge: Paint? = null
    private var blur: MaskFilter? = null
    private var lensShader: Shader? = null
    private var materialShader: Shader? = null
    private var highlightShader: Shader? = null
    private var cachedValid = false
    private var cachedGen = -1L
    private var cachedLeft = 0f
    private var cachedTop = 0f
    private var cachedRight = 0f
    private var cachedBottom = 0f
    private var cachedArc = Double.NaN
    private var cachedScale = Float.NaN
    private var cachedTint = 0
    private var highlightValid = false
    private var hlLeft = 0f
    private var hlTop = 0f
    private var hlRight = 0f
    private var hlBottom = 0f
    private var hlArc = Double.NaN
    private var hlScale = Float.NaN

    init {
        try {
            val lEffect = RuntimeEffect.makeForShader(IslandGlassShaders.ROUND_RECT_LENS).also { lensEffect = it }
            lens = RuntimeShaderBuilder(lEffect)
            val mEffect = RuntimeEffect.makeForShader(IslandGlassShaders.MATERIAL).also { materialEffect = it }
            material = RuntimeShaderBuilder(mEffect)
            val hEffect = RuntimeEffect.makeForShader(IslandGlassShaders.ROUND_RECT_HIGHLIGHT).also { highlightEffect = it }
            highlight = RuntimeShaderBuilder(hEffect)
            fill = Paint().apply { isAntiAlias = true }
            val createdBlur = MaskFilter.makeBlur(FilterBlurMode.NORMAL, .25f, true).also { blur = it }
            edge = Paint().apply {
                isAntiAlias = true; mode = PaintMode.STROKE; blendMode = BlendMode.PLUS
                maskFilter = createdBlur
            }
        } catch (error: Throwable) {
            close()
            throw error
        }
    }

    fun draw(canvas: Canvas, path: Path, sample: WindowsDesktopBackdrop.Sample?, arc: Double, tint: Int,
             context: DirectContext? = null): Boolean {
        val bounds = path.bounds
        if (sample == null || !sample.covers(bounds.left, bounds.top, bounds.right, bounds.bottom,
                IslandGlassShaders.CAPTURE_PADDING)) return false
        background.update(sample, bounds, context)
        val scale = sample.scaleY
        val fillPaint = checkNotNull(fill)
        val edgePaint = checkNotNull(edge)
        val sameKey = cachedValid && cachedGen == background.generation && cachedTint == tint &&
            cachedLeft == bounds.left && cachedTop == bounds.top && cachedRight == bounds.right &&
            cachedBottom == bounds.bottom && cachedArc == arc && cachedScale == scale
        if (!sameKey) {
            val lensBuilder = checkNotNull(lens)
            val materialBuilder = checkNotNull(material)
            val cx = (bounds.left + bounds.right) / 2f
            val cy = (bounds.top + bounds.bottom) / 2f
            val halfW = bounds.width / 2f
            val halfH = bounds.height / 2f
            val radius = minOf(arc.toFloat() / 2f, halfW, halfH)
            background.bind(lensBuilder)
            lensBuilder.uniform("center", cx, cy); lensBuilder.uniform("halfSize", halfW, halfH)
            lensBuilder.uniform("cornerRadius", radius)
            lensBuilder.uniform("refractionHeight", IslandGlassShaders.LENS_HEIGHT)
            lensBuilder.uniform("blurTransitionHeight", IslandGlassShaders.BLUR_TRANSITION_HEIGHT)
            lensBuilder.uniform("refractionAmount", -IslandGlassShaders.LENS_AMOUNT)
            lensBuilder.uniform("chromaticSpread", IslandGlassShaders.CHROMATIC_SPREAD)
            val nextLens = lensBuilder.makeShader()
            lensShader?.close(); lensShader = nextLens
            materialBuilder.child("lens", nextLens)
            // Keep small text readable even over the brightest/darkest possible desktop crop.
            materialBuilder.uniform("surfaceAlpha", .82f)
            materialBuilder.uniform("surfaceTint", (tint ushr 16 and 255) / 255f,
                (tint ushr 8 and 255) / 255f, (tint and 255) / 255f)
            materialBuilder.uniform("progressX", 0f); materialBuilder.uniform("progressShade", 0f)
            val nextMaterial = materialBuilder.makeShader()
            fillPaint.shader = nextMaterial
            materialShader?.close(); materialShader = nextMaterial
            val sameHighlight = highlightValid && hlLeft == bounds.left && hlTop == bounds.top &&
                hlRight == bounds.right && hlBottom == bounds.bottom && hlArc == arc && hlScale == scale
            if (!sameHighlight) {
                val highlightBuilder = checkNotNull(highlight)
                highlightBuilder.uniform("center", cx, cy)
                highlightBuilder.uniform("halfSize", halfW, halfH)
                highlightBuilder.uniform("cornerRadius", radius)
                highlightBuilder.uniform("color", 1f, 1f, 1f, .5f)
                highlightBuilder.uniform("angle", -2.3561945f)
                highlightBuilder.uniform("falloff", 1f)
                val nextHighlight = highlightBuilder.makeShader()
                edgePaint.shader = nextHighlight
                highlightShader?.close()
                highlightShader = nextHighlight
                edgePaint.strokeWidth = ceil(.5f * scale) * 2f / scale
                hlLeft = bounds.left; hlTop = bounds.top; hlRight = bounds.right; hlBottom = bounds.bottom
                hlArc = arc; hlScale = scale; highlightValid = true
            }
            cachedGen = background.generation; cachedTint = tint
            cachedLeft = bounds.left; cachedTop = bounds.top; cachedRight = bounds.right; cachedBottom = bounds.bottom
            cachedArc = arc; cachedScale = scale; cachedValid = true
        }
        // Only the real display boundary may use CLAMP; incomplete moving crops use the classic fill.
        canvas.drawPath(path, fillPaint)
        canvas.scoped {
            canvas.clipPath(path, ClipMode.INTERSECT, true)
            canvas.drawPath(path, edgePaint)
        }
        return true
    }

    override fun close() {
        fill?.close(); fill = null; edge?.close(); edge = null; blur?.close(); blur = null
        materialShader?.close(); materialShader = null
        lensShader?.close(); lensShader = null
        highlightShader?.close(); highlightShader = null
        material?.close(); material = null
        lens?.close(); lens = null
        highlight?.close(); highlight = null
        materialEffect?.close(); materialEffect = null
        lensEffect?.close(); lensEffect = null
        highlightEffect?.close(); highlightEffect = null
        background.close()
        cachedValid = false; highlightValid = false
    }
}
