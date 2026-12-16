// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.ui.gpu

import java.io.File
import java.util.Locale
import javax.imageio.ImageIO
import javax.imageio.stream.MemoryCacheImageInputStream
import kotlin.math.abs

/** Per-scene errors on the union of visible pixels. Values are in 8-bit channel levels. */
internal class GlassFrameDifference {
    private var previous: IntArray? = null
    private var visible = 0L
    private var transitions = 0L
    private var absolute = 0L
    private var temporal = 0L
    private var peak = 0
    private var aboveEight = 0L
    private var alphaChanges = 0L

    fun add(reference: File, rendered: ByteArray) {
        val expected = ImageIO.read(reference)
        val reader = ImageIO.getImageReadersByFormatName("png").next()
        val actual = try {
            MemoryCacheImageInputStream(rendered.inputStream()).use { stream ->
                reader.input = stream
                reader.read(0)
            }
        } finally {
            reader.dispose()
        }
        val w = expected.width
        val h = expected.height
        check(actual.width == w && actual.height == h) { "Frame size changed for $reference" }
        val a = expected.getRGB(0, 0, w, h, null, 0, w)
        val b = actual.getRGB(0, 0, w, h, null, 0, w)
        val last = previous
        val delta = last ?: IntArray(3 * a.size)
        check(delta.size == 3 * a.size)
        for (i in a.indices) {
            val active = (a[i] or b[i]) ushr 24 != 0
            if (active) visible++
            if (a[i] ushr 24 != b[i] ushr 24) alphaChanges++
            var largest = 0
            for (c in 0..2) {
                val shift = 8 * c
                val error = (a[i] ushr shift and 255) - (b[i] ushr shift and 255)
                val index = 3 * i + c
                if (last != null && active) temporal += abs(error - last[index])
                delta[index] = error
                if (active) {
                    absolute += abs(error)
                    largest = maxOf(largest, abs(error))
                }
            }
            if (active && last != null) transitions++
            if (largest > 8) aboveEight++
            peak = maxOf(peak, largest)
        }
        previous = delta
    }

    fun report(scene: String) {
        check(visible > 0 && transitions > 0)
        println(String.format(Locale.ROOT,
            "%s RGB MAE=%.5f frame-delta MAE=%.5f peak=%d over8=%d/%d alphaChanged=%d",
            scene, absolute / (3.0 * visible), temporal / (3.0 * transitions), peak, aboveEight, visible, alphaChanges))
    }
}
