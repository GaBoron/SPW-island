// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.ui.gpu

import org.jetbrains.skia.*
import java.awt.Shape
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max

/** Red holds unsigned distance and green holds the original path coverage. */
internal class IslandGlassContour : AutoCloseable {
    private var geometryKey: Any? = null
    private var device: DirectContext? = null
    private var effect: RuntimeEffect? = null
    private var builder: RuntimeShaderBuilder? = null
    private val segments = FloatArray(IslandGlassShaders.SEGMENTS_PER_BATCH * 4)
    private val groupBounds = FloatArray(IslandGlassShaders.GROUPS * 4)
    private val paint = Paint()
    private val commands = ShapeCommands()
    private val stride = segments.size + 4
    private fun allocate(slots: Int) = ByteBuffer.allocateDirect(slots * stride * Float.SIZE_BYTES)
        .order(ByteOrder.nativeOrder()).asFloatBuffer()
    private var batches = allocate(32)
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
            try {
                paint.shader = null
                paint.isAntiAlias = false
                paint.blendMode = BlendMode.DARKEN
                distances(canvas, paint, program, shape, .03 / max(scaleX, scaleY))
                // PLUS writes the sign mask without disturbing the red minimum.
                paint.shader = null
                paint.blendMode = BlendMode.PLUS
                paint.color = Color.GREEN
                paint.isAntiAlias = true
                canvas.drawPath(path, paint)
            } finally {
                paint.shader = null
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

    private fun distances(canvas: Canvas, paint: Paint, program: RuntimeShaderBuilder, shape: Shape, tolerance: Double) {
        val path = commands.encode(shape.getPathIterator(null))
        val pad = IslandGlassShaders.DISTANCE_RANGE + 1f
        var count: Int
        while (true) {
            count = NativeDraw.contour(path, path.remaining(), tolerance, IslandGlassShaders.SEGMENTS_PER_BATCH, batches)
            if (count >= 0) break
            val slots = batches.capacity() / stride
            check(count == -1 && slots < 4096) { "玻璃轮廓无效或过于复杂" }
            batches = allocate(slots * 2)
        }
        repeat(count) { i ->
            val offset = i * stride
            batches.get(offset + 4, segments)
            // Keep the original draw and blend order. Each group's 2D bounds cull
            // pixels beyond DISTANCE_RANGE without changing the nearest segment.
            for (group in 0 until IslandGlassShaders.GROUPS) {
                val start = group * IslandGlassShaders.GROUP_SIZE * 4
                var left = segments[start]
                var top = segments[start + 1]
                var right = left
                var bottom = top
                for (j in start until start + IslandGlassShaders.GROUP_SIZE * 4 step 2) {
                    val px = segments[j]
                    val py = segments[j + 1]
                    if (px < left) left = px
                    if (px > right) right = px
                    if (py < top) top = py
                    if (py > bottom) bottom = py
                }
                val dst = group * 4
                groupBounds[dst] = left - pad
                groupBounds[dst + 1] = top - pad
                groupBounds[dst + 2] = right + pad
                groupBounds[dst + 3] = bottom + pad
            }
            program.uniform("groupBounds", groupBounds)
            program.uniform("segments", segments)
            program.makeShader().use { paint.shader = it }
            canvas.drawRect(Rect.makeLTRB(batches[offset] - pad, batches[offset + 1] - pad,
                batches[offset + 2] + pad, batches[offset + 3] + pad), paint)
        }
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
        paint.close()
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
