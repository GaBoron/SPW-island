// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.ui.gpu

import org.jetbrains.skia.Path
import org.jetbrains.skia.PathBuilder
import org.jetbrains.skia.PathFillMode
import java.awt.Shape
import java.awt.geom.PathIterator
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.DoubleBuffer

/** Scratch storage owned by the render thread. Preserve double precision until flattening. */
internal class ShapeCommands {
    private val point = DoubleArray(6)
    private var data = allocate(1024)
    private fun allocate(count: Int) = ByteBuffer.allocateDirect(count * Double.SIZE_BYTES)
        .order(ByteOrder.nativeOrder()).asDoubleBuffer()

    fun encode(path: PathIterator): DoubleBuffer {
        data.clear()
        while (!path.isDone) {
            val verb = path.currentSegment(point)
            val count = when (verb) {
                PathIterator.SEG_CLOSE -> 0
                PathIterator.SEG_QUADTO -> 4
                PathIterator.SEG_CUBICTO -> 6
                else -> 2
            }
            if (data.remaining() < count + 1) data = allocate(data.capacity() * 2).put(data.flip())
            data.put(verb.toDouble()).put(point, 0, count)
            path.next()
        }
        return data.flip()
    }

    fun path(shape: Shape): Path = PathBuilder().use { builder ->
        val iterator = shape.getPathIterator(null)
        builder.setFillType(if (iterator.windingRule == PathIterator.WIND_EVEN_ODD)
            PathFillMode.EVEN_ODD else PathFillMode.WINDING)
        val commands = encode(iterator)
        NativeDraw.append(builder, commands, commands.remaining())
        builder.detach()
    }
}
