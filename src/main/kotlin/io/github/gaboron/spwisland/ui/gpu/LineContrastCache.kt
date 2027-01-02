// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.ui.gpu

import org.jetbrains.skia.*

/** Keep one decision per draw position, never a history of scrolling positions. */
internal class LineContrastCache : AutoCloseable {
    private val lines = ArrayList<Line>()
    private var material: Shader? = null
    private var index = 0

    fun beginFrame(material: Shader) {
        while (lines.size > index) lines.removeAt(lines.lastIndex).close()
        // A new shader represents a new desktop crop, lens geometry or tint.
        if (this.material !== material) lines.forEach { it.invalidate() }
        this.material = material
        index = 0
    }

    fun next(): Line {
        // Recycle the last slot for overflow after the previous paths have been recorded.
        val slot = minOf(index++, MAX_LINES - 1)
        return lines.getOrNull(slot) ?: Line().also { lines.add(it) }
    }

    override fun close() {
        lines.forEach { it.close() }
        lines.clear()
        material = null
        index = 0
    }

    class Line : AutoCloseable {
        private var output: Surface? = null
        private var shader: Shader? = null
        private val transform = FloatArray(9)
        private var hasTransform = false
        private var left = 0f
        private var right = 0f
        private var ascent = 0f
        private var descent = 0f
        private var rgb = 0

        // Each retained snapshot has its own 1x1 target. Drop it before replacing
        // its pixels so an unrelated row never forces a copy of this target.
        fun output(context: DirectContext): Surface = output ?: checkNotNull(Surface.makeRenderTarget(
            context, true, ImageInfo(1, 1, ColorType.RGBA_8888, ColorAlphaType.PREMUL))).also { output = it }

        fun invalidate() {
            shader?.close()
            shader = null
        }

        // Compare the exact sampling uniforms so even subpixel scrolling takes the original rendering path.
        inline fun resolve(matrix: FloatArray, left: Float, right: Float, ascent: Float, descent: Float,
                           color: Int, render: () -> Shader): Shader {
            val cached = shader
            val rgb = color and 0xffffff
            if (cached != null && hasTransform && this.left == left && this.right == right &&
                this.ascent == ascent && this.descent == descent && this.rgb == rgb &&
                transform.contentEquals(matrix)) return cached
            invalidate()
            matrix.copyInto(transform)
            hasTransform = true
            this.left = left
            this.right = right
            this.ascent = ascent
            this.descent = descent
            this.rgb = rgb
            return render().also { shader = it }
        }

        override fun close() {
            invalidate()
            hasTransform = false
            output?.close()
            output = null
        }
    }

    private companion object { const val MAX_LINES = 16 }
}
