// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.ui.gpu

import io.github.gaboron.spwisland.ui.WordGeometry
import org.jetbrains.skia.*
import kotlin.math.ceil
import kotlin.math.floor
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** A line owns its paths for the whole draw, independently of the general shape LRU. */
internal class GlyphRun(val geometry: List<WordGeometry.Cell>, commands: ShapeCommands) : AutoCloseable {
    private val count = geometry.sumOf { it.clusters.size }
    val motion = LyricMotionBatch(geometry.size, count)
    val paths: Array<Path>
    // Word x/width pairs, then bottom-center pivots and horizontal ink extents.
    val layout = ByteBuffer.allocateDirect((geometry.size * 2 + count * 4) * Double.SIZE_BYTES)
        .order(ByteOrder.nativeOrder()).asDoubleBuffer()

    init {
        val built = ArrayList<Path>(count)
        try {
            for (cell in geometry) layout.put(cell.bounds.x).put(cell.bounds.width)
            for (cell in geometry) for (cluster in cell.clusters) {
                val ink = cluster.shape.bounds2D
                layout.put(cluster.bounds.centerX).put(cluster.bounds.maxY).put(ink.minX).put(ink.maxX)
                built.add(commands.path(cluster.shape))
            }
            paths = built.toTypedArray()
        } catch (failure: Throwable) {
            built.forEach(Path::close)
            throw failure
        }
    }

    private class Mask(val image: Image, val x: Float, val y: Float, val source: Rect)
    private val masks = arrayOfNulls<Mask>(count)
    private var maskBytes = 0

    // Geometry, duration and sentence position are immutable for this run. Store only
    // alpha so a palette change can tint the same mask without another Gaussian pass.
    private fun mask(index: Int, sigma: Float): Mask? {
        masks[index]?.let { return it }
        val bounds = paths[index].bounds
        val pad = ceil(sigma * 3) + 1
        val x = floor(bounds.left) - pad
        val y = floor(bounds.top) - pad
        val width = (ceil(bounds.right) - x + pad).toInt()
        val height = (ceil(bounds.bottom) - y + pad).toInt()
        // Eight runs in the scene cache, at most one MiB of masks each.
        if (width !in 1..512 || height !in 1..512 || maskBytes + width * height > 1_048_576) return null
        val info = ImageInfo(width, height, ColorType.ALPHA_8, ColorAlphaType.PREMUL)
        val image = Surface.makeRaster(info).use { surface ->
            val canvas = surface.canvas
            canvas.clear(0)
            canvas.translate(-x, -y)
            Paint().use { paint ->
                paint.isAntiAlias = true
                MaskFilter.makeBlur(FilterBlurMode.NORMAL, sigma, true).use { paint.maskFilter = it }
                canvas.drawPath(paths[index], paint)
            }
            surface.makeImageSnapshot()
        }
        maskBytes += width * height
        return Mask(image, x, y, Rect.makeWH(width.toFloat(), height.toFloat())).also { masks[index] = it }
    }

    fun drawGlow(canvas: Canvas, size: Float, left: Float, right: Float,
                 paint: Paint, alpha: Float) {
        val batch = motion
        for (slot in 0 until batch.glowCount) {
            val index = batch.glowIndices[slot]
            val opacity = batch.glow(index).toFloat() * alpha
            if (opacity < .002f) continue
            val at = geometry.size * 2 + index * 4
            val cx = layout[at].toFloat()
            val cy = layout[at + 1].toFloat()
            val dx = batch.xEm(index).toFloat() * size
            val scale = batch.scale(index).toFloat()
            val sigma = maxOf(1f, batch.blurEm(index).toFloat() * size)
            val pad = sigma * 3 + 1
            val x = cx + dx
            if (x + (layout[at + 3] - cx + pad) * scale < left ||
                x + (layout[at + 2] - cx - pad) * scale > right) continue
            val mask = mask(index, sigma) ?: continue
            val y = cy + batch.yEm(index).toFloat() * size
            val target = Rect.makeXYWH(x + (mask.x - cx) * scale, y + (mask.y - cy) * scale,
                mask.source.width * scale, mask.source.height * scale)
            paint.setAlphaf(opacity)
            canvas.drawImageRect(mask.image, mask.source, target, SamplingMode.LINEAR, paint, true)
        }
    }

    override fun close() {
        masks.forEach { it?.image?.close() }
        paths.forEach(Path::close)
    }
}
