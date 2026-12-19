// SPDX-License-Identifier: GPL-3.0-only
// Links to the AGPL-3.0-only AMLL motion samplers. See THIRD_PARTY_NOTICES.md.
package io.github.gaboron.spwisland.ui.gpu

import io.github.gaboron.spwisland.core.Word
import io.github.gaboron.spwisland.diagnostics.IslandLog
import io.github.gaboron.spwisland.platform.WindowsEngine
import io.github.gaboron.spwisland.ui.AmllMotion
import io.github.gaboron.spwisland.ui.WordGeometry
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** One render-thread scratch area per scene. No text, glyphs or Java objects cross the JNI boundary. */
internal class LyricMotionBatch(useNative: Boolean = WindowsEngine.available) {
    var nativeActive = useNative
        private set
    // Per word: start, end, cluster count, emphasis. Per cluster: x/em, y/em, scale, glow.
    private val input = buffer().asLongBuffer()
    private val poses = buffer().asDoubleBuffer()
    private var lastWords: List<Word>? = null
    private var lastGeometry: List<WordGeometry.Cell>? = null
    private var lastFlags: BooleanArray? = null
    private var clusters = 0

    private fun buffer() = ByteBuffer.allocateDirect(WordGeometry.MAX_CELLS * 4 * Long.SIZE_BYTES)
        .order(ByteOrder.nativeOrder())

    fun sample(words: List<Word>, geometry: List<WordGeometry.Cell>, flags: BooleanArray?, time: Long) {
        if (nativeActive) {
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
            try {
                check(WindowsEngine.sampleMotion(input, words.size, time, poses) == clusters)
                return
            } catch (error: LinkageError) {
                disableNative(error)
            } catch (error: IllegalStateException) {
                disableNative(error)
            }
        }
        poses.clear()
        for ((i, word) in words.withIndex()) {
            val count = geometry[i].clusters.size
            repeat(count) { index ->
                val pose = AmllMotion.word(word, time, index, count, i == words.lastIndex, flags?.get(i) ?: false)
                poses.put(pose.xEm).put(pose.yEm).put(pose.scale).put(pose.glow)
            }
        }
    }

    private fun disableNative(error: Throwable) {
        nativeActive = false
        IslandLog.failure("engine", "lyric_motion.failed", error)
    }

    fun xEm(index: Int) = poses[index * 4]
    fun yEm(index: Int) = poses[index * 4 + 1]
    fun scale(index: Int) = poses[index * 4 + 2]
    fun glow(index: Int) = poses[index * 4 + 3]
}
