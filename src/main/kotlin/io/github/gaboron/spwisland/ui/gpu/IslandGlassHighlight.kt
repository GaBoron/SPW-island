// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.ui.gpu

import org.jetbrains.skia.*
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.min

/** Backdrop Highlight.Default: clipped blurred stroke in an independent PLUS layer. */
internal class IslandGlassHighlight : AutoCloseable {
    private var effect: RuntimeEffect? = null
    private var builder: RuntimeShaderBuilder? = null
    private var shader: Shader? = null
    private var contourGeneration = -1L
    private var cachedScale = Float.NaN
    private var cached: Image? = null
    private var cachedContext: DirectContext? = null
    private var cachedX = 0f
    private var cachedY = 0f
    private val stroke = Paint().apply {
        isAntiAlias = true; mode = PaintMode.STROKE; strokeJoin = PaintStrokeJoin.ROUND
        color = Color.WHITE; setAlphaf(.5f)
    }
    private val composite = Paint().apply { blendMode = BlendMode.PLUS }
    private val blur = MaskFilter.makeBlur(FilterBlurMode.NORMAL, .25f, true)

    init { stroke.maskFilter = blur }

    fun draw(canvas: Canvas, path: Path, contour: IslandGlassContour, scale: Float, context: DirectContext?) {
        val bounds = path.bounds
        val sameKey = contourGeneration == contour.generation && cachedScale == scale
        if (sameKey && context != null && drawCached(canvas, path, bounds, contour, context)) return
        if (!sameKey) {
            releaseImage()
            val program = builder ?: run {
                val compiled = RuntimeEffect.makeForShader(IslandGlassShaders.HIGHLIGHT)
                effect = compiled
                RuntimeShaderBuilder(compiled).also { builder = it }
            }
            program.child("contour", checkNotNull(contour.shader))
            program.uniform("fieldScale", contour.scaleX, contour.scaleY)
            program.uniform("fieldOrigin", contour.originX, contour.originY)
            program.uniform("color", 1f, 1f, 1f, 1f)
            program.uniform("angle", -2.3561945f) // Upper left, per the island's lighting requirement.
            program.uniform("falloff", 1f)
            val next = program.makeShader()
            try { stroke.shader = next } catch (error: Throwable) { next.close(); throw error }
            shader?.close(); shader = next
            // The reference rounds a half-dp width up to whole physical pixels.
            stroke.strokeWidth = ceil(min(.5f * scale, min(bounds.width, bounds.height) * scale / 2f)) * 2f / scale
            contourGeneration = contour.generation
            cachedScale = scale
        }
        val save = canvas.saveLayer(Rect.makeLTRB(bounds.left - 1f, bounds.top - 1f,
            bounds.right + 1f, bounds.bottom + 1f), composite)
        try {
            canvas.clipPath(path, ClipMode.INTERSECT, true)
            canvas.drawPath(path, stroke)
        } finally { canvas.restoreToCount(save) }
    }

    // The highlight depends only on geometry. A moving contour uses the original
    // layer; only a repeated contour pays for a retained GPU image.
    private fun drawCached(canvas: Canvas, path: Path, bounds: Rect, contour: IslandGlassContour,
                           context: DirectContext): Boolean {
        val m = canvas.localToDeviceAsMatrix33.mat
        if (m[0] != contour.scaleX || m[4] != contour.scaleY || m[1] != 0f || m[3] != 0f ||
            m[6] != 0f || m[7] != 0f || m[8] != 1f) return false
        val left = floor((bounds.left - 1f) * m[0] + m[2])
        val top = floor((bounds.top - 1f) * m[4] + m[5])
        // Preserve fractional placement at non-integer DPI without resampling the image.
        val x = m[2] - left
        val y = m[5] - top
        if (cachedContext !== context || x != cachedX || y != cachedY) {
            val width = ceil((bounds.right + 1f) * m[0] + x).toInt()
            val height = ceil((bounds.bottom + 1f) * m[4] + y).toInt()
            val info = ImageInfo(width, height, ColorType.RGBA_8888, ColorAlphaType.PREMUL)
            val next = Surface.makeRenderTarget(context, true, info).use { surface ->
                val target = surface.canvas
                target.clear(Color.TRANSPARENT)
                target.translate(x, y)
                target.scale(m[0], m[4])
                target.clipPath(path, ClipMode.INTERSECT, true)
                target.drawPath(path, stroke)
                surface.makeImageSnapshot()
            }
            cached?.close()
            cached = next
            cachedContext = context
            cachedX = x
            cachedY = y
        }
        canvas.scoped {
            canvas.resetMatrix()
            canvas.drawImage(checkNotNull(cached), left, top, composite)
        }
        return true
    }

    private fun releaseImage() {
        cached?.close()
        cached = null
        cachedContext = null
    }

    override fun close() {
        releaseImage()
        stroke.close(); composite.close(); blur.close()
        shader?.close(); shader = null
        builder?.close(); builder = null
        effect?.close(); effect = null
        contourGeneration = -1L
        cachedScale = Float.NaN
    }
}
