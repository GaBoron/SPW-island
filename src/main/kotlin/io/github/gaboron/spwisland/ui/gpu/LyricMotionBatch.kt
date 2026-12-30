// SPDX-License-Identifier: GPL-3.0-only
// Links to the AGPL-3.0-only AMLL motion sampler. See THIRD_PARTY_NOTICES.md.
package io.github.gaboron.spwisland.ui.gpu

import io.github.gaboron.spwisland.core.Word
import io.github.gaboron.spwisland.platform.WindowsEngine
import io.github.gaboron.spwisland.ui.WordGeometry
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Native sampling and drawing share these buffers on the render thread. */
internal class LyricMotionBatch(wordCapacity: Int = WordGeometry.MAX_CELLS,
                               clusterCapacity: Int = WordGeometry.MAX_CELLS) {
    // Per word: start, end, cluster count, emphasis. Per cluster: x/em, y/em, scale, glow, blur/em.
    val input = buffer(wordCapacity, 4).asLongBuffer()
    val poses = buffer(clusterCapacity, 5).asDoubleBuffer()
    val glowIndices = IntArray(clusterCapacity)
    var glowCount = 0
        private set
    private var sampled = false
    private var lastTime = 0L
    private var lastWords: List<Word>? = null
    private var lastGeometry: List<WordGeometry.Cell>? = null
    private var lastFlags: BooleanArray? = null
    private var clusters = 0

    private fun buffer(capacity: Int, stride: Int) = ByteBuffer.allocateDirect(capacity * stride * Long.SIZE_BYTES)
        .order(ByteOrder.nativeOrder())

    fun sample(words: List<Word>, geometry: List<WordGeometry.Cell>, flags: BooleanArray?, time: Long) {
        // Prepared lists and analysis flags are immutable for their lifetime.
        if (lastWords !== words || lastGeometry !== geometry || lastFlags !== flags) {
            sampled = false
            input.clear()
            clusters = 0
            glowCount = 0
            for ((i, word) in words.withIndex()) {
                val count = geometry[i].clusters.size
                val emphasized = flags?.get(i) == true
                input.put(word.startMs).put(word.endMs).put(count.toLong()).put(if (emphasized) 1L else 0L)
                if (emphasized) repeat(count) { glowIndices[glowCount++] = clusters + it }
                clusters += count
            }
            lastWords = words
            lastGeometry = geometry
            lastFlags = flags
        }
        // Paused and outgoing rows can still move as a whole at a fixed lyric time.
        if (sampled && time == lastTime) return
        check(WindowsEngine.sampleMotion(input, words.size, time, poses) == clusters) {
            "原生歌词动效返回的字形簇数量不匹配"
        }
        sampled = true
        lastTime = time
    }

    fun xEm(index: Int) = poses[index * 5]
    fun yEm(index: Int) = poses[index * 5 + 1]
    fun scale(index: Int) = poses[index * 5 + 2]
    fun glow(index: Int) = poses[index * 5 + 3]
    fun blurEm(index: Int) = poses[index * 5 + 4]
}
