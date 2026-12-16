// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.ui.gpu

import org.jetbrains.skia.*
import java.awt.Shape
import java.awt.geom.PathIterator
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/** Red holds unsigned distance and green holds the original path coverage. */
internal class IslandGlassContour : AutoCloseable {
    private var geometryKey: Any? = null
    private var device: DirectContext? = null
    private var effect: RuntimeEffect? = null
    private var builder: RuntimeShaderBuilder? = null
    private val segments = FloatArray(IslandGlassShaders.SEGMENTS_PER_BATCH * 4)
    private val sampling = FilterMipmap(FilterMode.LINEAR, MipmapMode.NONE)

    var shader: Shader? = null
        private set
    var originX = 0f
        private set
    var originY = 0f
        private set
    var scaleX = 1f
        private set
    var scaleY = 1f
        private set
    var generation = 0L
        private set

    fun update(path: Path, shape: Shape, geometry: Any, scaleX: Float, scaleY: Float,
               context: DirectContext? = null) {
        if (geometryKey == geometry && this.scaleX == scaleX && this.scaleY == scaleY && device === context) return
        val bounds = path.bounds
        val margin = IslandGlassShaders.DISTANCE_RANGE + 2f
        val x = floor((bounds.left - margin) * scaleX)
        val y = floor((bounds.top - margin) * scaleY)
        val width = (ceil((bounds.right + margin) * scaleX) - x).toInt().coerceAtLeast(1)
        val height = (ceil((bounds.bottom + margin) * scaleY) - y).toInt().coerceAtLeast(1)
        val program = builder ?: run {
            val compiled = RuntimeEffect.makeForShader(IslandGlassShaders.SEGMENT_DISTANCE)
            effect = compiled
            RuntimeShaderBuilder(compiled).also { builder = it }
        }
        val next = field(context, width, height) { canvas ->
            canvas.clear(Color.RED)
            canvas.translate(-x, -y)
            canvas.scale(scaleX, scaleY)
            Paint().use { paint ->
                paint.isAntiAlias = false
                paint.blendMode = BlendMode.DARKEN
                distances(canvas, paint, program, shape.getPathIterator(null, .03 / max(scaleX, scaleY)))
                // PLUS writes the sign mask without disturbing the red minimum.
                paint.shader = null
                paint.blendMode = BlendMode.PLUS
                paint.color = Color.GREEN
                paint.isAntiAlias = true
                canvas.drawPath(path, paint)
            }
        }
        shader?.close()
        shader = next
        geometryKey = geometry
        device = context
        originX = x
        originY = y
        this.scaleX = scaleX
        this.scaleY = scaleY
        generation++
    }

    private fun distances(canvas: Canvas, paint: Paint, program: RuntimeShaderBuilder, path: PathIterator) {
        val point = DoubleArray(6)
        var startX = 0f
        var startY = 0f
        var x = 0f
        var y = 0f
        var used = 0
        while (!path.isDone) {
            val type = path.currentSegment(point)
            val nextX = if (type == PathIterator.SEG_CLOSE) startX else point[0].toFloat()
            val nextY = if (type == PathIterator.SEG_CLOSE) startY else point[1].toFloat()
            if (type == PathIterator.SEG_MOVETO) {
                startX = nextX
                startY = nextY
            } else {
                val dx = nextX - x
                val dy = nextY - y
                if (dx * dx + dy * dy >= .000001f) {
                    segments[used++] = x
                    segments[used++] = y
                    segments[used++] = nextX
                    segments[used++] = nextY
                    if (used == segments.size) {
                        drawBatch(canvas, paint, program, used)
                        used = 0
                    }
                }
            }
            x = nextX
            y = nextY
            path.next()
        }
        if (used > 0) drawBatch(canvas, paint, program, used)
    }

    private fun drawBatch(canvas: Canvas, paint: Paint, program: RuntimeShaderBuilder, used: Int) {
        var left = segments[0]
        var right = left
        var top = segments[1]
        var bottom = top
        for (i in 2 until used step 2) {
            left = min(left, segments[i])
            right = max(right, segments[i])
            top = min(top, segments[i + 1])
            bottom = max(bottom, segments[i + 1])
        }
        // Repeating a real segment leaves the minimum unchanged, even after a
        // longer previous frame. Zero padding would invent an edge at the origin.
        for (i in used until segments.size) segments[i] = segments[i - 4]
        program.uniform("segments", segments)
        program.makeShader().use { paint.shader = it }
        val pad = IslandGlassShaders.DISTANCE_RANGE + 1f
        canvas.drawRect(Rect.makeLTRB(left - pad, top - pad, right + pad, bottom + pad), paint)
    }

    private inline fun field(context: DirectContext?, width: Int, height: Int, draw: (Canvas) -> Unit): Shader {
        if (context == null) {
            return PictureRecorder().use { recorder ->
                draw(recorder.beginRecording(Rect.makeWH(width.toFloat(), height.toFloat())))
                recorder.finishRecordingAsPicture().use {
                    it.makeShader(FilterTileMode.CLAMP, FilterTileMode.CLAMP, FilterMode.LINEAR)
                }
            }
        }
        // The lens, highlight and lyric contrast passes sample the same physical texels.
        val info = ImageInfo(width, height, ColorType.RGBA_8888, ColorAlphaType.PREMUL)
        return Surface.makeRenderTarget(context, true, info).use { target ->
            draw(target.canvas)
            target.makeImageSnapshot().use {
                it.makeShader(FilterTileMode.CLAMP, FilterTileMode.CLAMP, sampling)
            }
        }
    }

    override fun close() {
        shader?.close()
        shader = null
        builder?.close()
        builder = null
        effect?.close()
        effect = null
        geometryKey = null
        device = null
    }
}
