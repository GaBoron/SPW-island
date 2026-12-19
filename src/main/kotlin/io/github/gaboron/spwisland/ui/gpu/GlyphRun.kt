// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.ui.gpu

import io.github.gaboron.spwisland.ui.WordGeometry
import org.jetbrains.skia.Path
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** A line owns its paths for the whole draw, independently of the general shape LRU. */
internal class GlyphRun(val geometry: List<WordGeometry.Cell>, commands: ShapeCommands) : AutoCloseable {
    private val count = geometry.sumOf { it.clusters.size }
    val paths: Array<Path>
    // Word x/width pairs, then cluster centers and horizontal ink extents.
    val layout = ByteBuffer.allocateDirect((geometry.size * 2 + count * 4) * Double.SIZE_BYTES)
        .order(ByteOrder.nativeOrder()).asDoubleBuffer()

    init {
        val built = ArrayList<Path>(count)
        try {
            for (cell in geometry) layout.put(cell.bounds.x).put(cell.bounds.width)
            for (cell in geometry) for (cluster in cell.clusters) {
                val ink = cluster.shape.bounds2D
                layout.put(cluster.bounds.centerX).put(cluster.bounds.centerY).put(ink.minX).put(ink.maxX)
                built.add(commands.path(cluster.shape))
            }
            paths = built.toTypedArray()
        } catch (failure: Throwable) {
            built.forEach(Path::close)
            throw failure
        }
    }

    override fun close() = paths.forEach(Path::close)
}
