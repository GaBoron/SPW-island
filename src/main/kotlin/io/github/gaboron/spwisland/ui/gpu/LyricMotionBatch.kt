// SPDX-License-Identifier: GPL-3.0-only
// Links to the AGPL-3.0-only AMLL motion sampler. See THIRD_PARTY_NOTICES.md.
package io.github.gaboron.spwisland.ui.gpu

import io.github.gaboron.spwisland.core.Word
import io.github.gaboron.spwisland.platform.WindowsEngine
import io.github.gaboron.spwisland.ui.WordGeometry
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Native sampling and drawing share these buffers on the render thread. */
internal class LyricMotionBatch {
    // Per word: start, end, cluster count, emphasis. Per cluster: x/em, y/em, scale, glow, blur/em.
    val input = buffer(4).asLongBuffer()
    val poses = buffer(5).asDoubleBuffer()
    private var lastWords: List<Word>? = null
    private var lastGeometry: List<WordGeometry.Cell>? = null
    private var lastFlags: BooleanArray? = null
    private var clusters = 0

    private fun buffer(stride: Int) = ByteBuffer.allocateDirect(WordGeometry.MAX_CELLS * stride * Long.SIZE_BYTES)
        .order(ByteOrder.nativeOrder())

    fun sample(words: List<Word>, geometry: List<WordGeometry.Cell>, flags: BooleanArray?, time: Long) {
        // Prepared lists and analysis flags are immutable for their lifetime.
        if (lastWords !== words || lastGeometry !== geometry || lastFlags !== flags) {
            input.clear()
            clusters = 0
            for ((i, word) in words.withIndex()) {
                val count = geometry[i].clusters.size
                input.put(word.startMs).put(word.endMs).put(count.toLong()).put(if (flags?.get(i) == true) 1L else 0L)
                clusters += count
            }
            lastWords = words
            lastGeometry = geometry
            lastFlags = flags
        }
        check(WindowsEngine.sampleMotion(input, words.size, time, poses) == clusters) {
            "原生歌词动效返回的字形簇数量不匹配"
        }
    }

    fun xEm(index: Int) = poses[index * 5]
    fun yEm(index: Int) = poses[index * 5 + 1]
    fun scale(index: Int) = poses[index * 5 + 2]
    fun glow(index: Int) = poses[index * 5 + 3]
    fun blurEm(index: Int) = poses[index * 5 + 4]
}
