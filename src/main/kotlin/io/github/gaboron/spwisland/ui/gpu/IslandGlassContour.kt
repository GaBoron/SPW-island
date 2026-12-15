// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.ui.gpu

import org.jetbrains.skia.*
import java.awt.Shape
import java.awt.geom.PathIterator
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/** Cached segment distances and original Path coverage, separate from the optical programs. */
internal class IslandGlassContour : AutoCloseable {
    private var key: Any? = null
    private var effect: RuntimeEffect? = null
    private var builder: RuntimeShaderBuilder? = null
    private val edges = ArrayList<Edge>()
    private var edgeCount = 0

    var shader: Shader? = null
        private set
    var coverage: Shader? = null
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

    fun update(path: Path, shape: Shape, geometry: Any, scaleX: Float, scaleY: Float) {
        val nextKey = listOf(geometry, scaleX, scaleY)
        if (key == nextKey) return
        val bounds = path.bounds
        val margin = IslandGlassShaders.DISTANCE_RANGE + 2f
        val x = floor((bounds.left - margin) * scaleX)
        val y = floor((bounds.top - margin) * scaleY)
        val width = (ceil((bounds.right + margin) * scaleX) - x).coerceAtLeast(1f)
        val height = (ceil((bounds.bottom + margin) * scaleY) - y).coerceAtLeast(1f)
        val program = builder ?: run {
            val compiled = RuntimeEffect.makeForShader(IslandGlassShaders.SEGMENT_DISTANCE)
            effect = compiled
            RuntimeShaderBuilder(compiled).also { builder = it }
        }
        val next = record(width, height, x, y, scaleX, scaleY) { canvas ->
            // Opaque gray data: DARKEN is the minimum of all segment distances.
            // No stacked antialiased strokes or clipping alter those distances.
            Paint().use { paint ->
                paint.color = Color.WHITE
                canvas.drawPaint(paint)
                edgeCount = 0
                val iterator = shape.getPathIterator(null, .03 / max(scaleX, scaleY))
                val point = DoubleArray(6)
                var startX = 0f; var startY = 0f
                var previousX = 0f; var previousY = 0f
                while (!iterator.isDone) {
                    when (iterator.currentSegment(point)) {
                        PathIterator.SEG_MOVETO -> {
                            startX = point[0].toFloat(); startY = point[1].toFloat()
                            previousX = startX; previousY = startY
                        }
                        PathIterator.SEG_LINETO -> {
                            val endX = point[0].toFloat(); val endY = point[1].toFloat()
                            segment(canvas, program, previousX, previousY, endX, endY)
                            previousX = endX; previousY = endY
                        }
                        PathIterator.SEG_CLOSE -> {
                            segment(canvas, program, previousX, previousY, startX, startY)
                            previousX = startX; previousY = startY
                        }
                    }
                    iterator.next()
                }
                trimEdges(edgeCount)
            }
        }
        val nextCoverage = try {
            record(width, height, x, y, scaleX, scaleY) { canvas ->
                Paint().use { paint ->
                    paint.color = Color.WHITE
                    // This mask chooses the sign, not the final visible antialiasing.
                    paint.isAntiAlias = true
                    canvas.drawPath(path, paint)
                }
            }
        } catch (error: Throwable) { next.close(); throw error }
        shader?.close(); coverage?.close()
        shader = next; coverage = nextCoverage; key = nextKey; generation++
        originX = x; originY = y; this.scaleX = scaleX; this.scaleY = scaleY
    }

    // A width transition often leaves one side unchanged. Keep only the previous
    // contour's slots and compare actual endpoints even when tessellation changes.
    private class Edge : AutoCloseable {
        private val paint = Paint().apply {
            color = Color.WHITE
            isAntiAlias = false
            blendMode = BlendMode.DARKEN
        }
        private var x1 = 0f
        private var y1 = 0f
        private var x2 = 0f
        private var y2 = 0f
        private var bounds: Rect? = null

        fun draw(canvas: Canvas, program: RuntimeShaderBuilder, x1: Float, y1: Float, x2: Float, y2: Float) {
            if (bounds == null || this.x1 != x1 || this.y1 != y1 || this.x2 != x2 || this.y2 != y2) {
                program.uniform("segment", x1, y1, x2, y2)
                program.makeShader().use { paint.shader = it }
                this.x1 = x1
                this.y1 = y1
                this.x2 = x2
                this.y2 = y2
                val range = IslandGlassShaders.DISTANCE_RANGE + 1f
                bounds = Rect.makeLTRB(min(x1, x2) - range, min(y1, y2) - range,
                    max(x1, x2) + range, max(y1, y2) + range)
            }
            canvas.drawRect(checkNotNull(bounds), paint)
        }

        override fun close() = paint.close()
    }

    private fun trimEdges(size: Int) {
        while (edges.size > size) edges.removeAt(edges.lastIndex).close()
    }

    private fun segment(canvas: Canvas, program: RuntimeShaderBuilder,
                        x1: Float, y1: Float, x2: Float, y2: Float) {
        if ((x2 - x1) * (x2 - x1) + (y2 - y1) * (y2 - y1) < .000001f) return
        if (edgeCount == edges.size) edges.add(Edge())
        val edge = edges[edgeCount++]
        edge.draw(canvas, program, x1, y1, x2, y2)
    }

    private inline fun record(width: Float, height: Float, x: Float, y: Float,
                              scaleX: Float, scaleY: Float,
                              draw: (Canvas) -> Unit): Shader = PictureRecorder().use { recorder ->
        val canvas = recorder.beginRecording(Rect.makeWH(width, height))
        canvas.translate(-x, -y); canvas.scale(scaleX, scaleY)
        draw(canvas)
        recorder.finishRecordingAsPicture().use { picture ->
            picture.makeShader(FilterTileMode.CLAMP, FilterTileMode.CLAMP, FilterMode.LINEAR)
        }
    }

    override fun close() {
        trimEdges(0)
        shader?.close(); shader = null
        coverage?.close(); coverage = null
        builder?.close(); builder = null
        effect?.close(); effect = null; key = null
    }
}
