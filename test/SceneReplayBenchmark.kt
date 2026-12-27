// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.ui

import com.sun.jna.platform.win32.Kernel32
import com.sun.jna.platform.win32.WinNT
import io.github.gaboron.spwisland.core.*
import io.github.gaboron.spwisland.platform.ObsChannel
import io.github.gaboron.spwisland.ui.gpu.NativeDraw
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo
import java.util.Locale
import java.util.UUID

internal fun checkSceneReplay() {
    val cover = syntheticCover(96, 96, 0x3366cc)
    val readyWords = listOf(
        Word(0, 500, "Wind"), Word(500, 1000, " over "), Word(1000, 1600, "water")
    )
    val readyLine = LyricLine(0, 1600, readyWords.joinToString("") { it.text }, "风拂水面", readyWords)
    val clippedWords = listOf(
        Word(1600, 2200, "Still"), Word(2200, 3000, " ".repeat(2049))
    )
    val clippedLine = LyricLine(1600, 3000, clippedWords.joinToString("") { it.text }, null, clippedWords)
    val options = IslandSettings(
        enabled = false, obsEnabled = true, fixedWidth = true, maxWidth = 460,
        backgroundStyle = IslandBackgroundStyle.LIQUID_GLASS,
        sideContent = SideContent.COVER_SPECTRUM,
        translation = true
    )

    // Lock the ready geometry before replay so neither run races background preparation.
    val preLayout = IslandLyricsLayout.Cache().forSnapshot(
        PlaybackSnapshot(Track("Replay", "Artist", ""), readyLine, 0, true, PlaybackStatus.READY,
            TrackMetadata(durationMs = 3000, cover = cover, coverRgb = 0x3366cc)),
        options, listOf(readyLine)
    )
    val readyShaped = preLayout.blocks.first().shapedMain
    val deadline = System.nanoTime() + 10_000_000_000L
    while (WordGeometry.ready(readyShaped, readyLine.text, readyWords) == null) {
        check(System.nanoTime() < deadline) { "Replay geometry preparation timed out" }
        Thread.sleep(5)
    }

    fun capture(clockOffsetNs: Long = 0L): List<ByteArray> {
        var nowNs = 10_000_000_000L
        return ObsCanvas(nanoTime = { nowNs }).use { canvas ->
            val track = Track("Replay", "Artist", "")
            val metadata = TrackMetadata(durationMs = 3000, cover = cover, coverRgb = 0x3366cc)
            val lyrics = listOf(readyLine, clippedLine)
            (0 until 12).map { i ->
                nowNs = 10_000_000_000L + i * 50_000_000L + if (i == 6) clockOffsetNs else 0L
                val pos = i * 220L
                val current = if (pos < 1600L) readyLine else clippedLine
                val snap = PlaybackSnapshot(track, current, pos, true, PlaybackStatus.READY,
                    metadata = metadata, lyrics = lyrics, translationsResolved = true)
                val levels = floatArrayOf(.2f + i * .03f, .4f, .3f, .15f)
                val frame = canvas.render(snap, options, levels, 0.05)
                ByteArray(frame.pixels.remaining()).also(frame.pixels::get)
            }
        }
    }

    val first = capture()
    val second = capture()
    check(first.size == second.size)
    for (i in first.indices) {
        check(first[i].contentEquals(second[i])) { "Fixed-clock replay differed at frame $i" }
    }

    // Perturbation checks: altering foreground pixel, mask byte, or clock timestamp must fail equality.
    val plane = first[6].size / 2
    val fgPerturbed = first[6].copyOf().apply { this[plane / 2] = (this[plane / 2].toInt() xor 1).toByte() }
    check(!first[6].contentEquals(fgPerturbed)) { "Foreground perturbation was not detected" }
    val maskPerturbed = first[6].copyOf().apply { this[plane + plane / 2] = (this[plane + plane / 2].toInt() xor 1).toByte() }
    check(!first[6].contentEquals(maskPerturbed)) { "Mask perturbation was not detected" }

    // Clock perturbation with artwork flow (flow shader renders visibly and advances with nanoTime).
    val flowOptions = options.copy(backgroundStyle = IslandBackgroundStyle.fromStorage("artwork_flow"))
    fun captureFlow(extraNs: Long): ByteArray {
        var nowNs = 20_000_000_000L
        return ObsCanvas(nanoTime = { nowNs }).use { canvas ->
            val track = Track("Flow", "Artist", "")
            val metadata = TrackMetadata(durationMs = 3000, cover = cover, coverRgb = 0x3366cc)
            val snap = PlaybackSnapshot(track, readyLine, 400L, true, PlaybackStatus.READY, metadata = metadata)
            canvas.render(snap, flowOptions, FloatArray(4), 0.05)
            nowNs = 20_500_000_000L + extraNs
            val frame = canvas.render(snap.copy(positionMs = 900L), flowOptions, FloatArray(4), 0.5)
            ByteArray(frame.pixels.remaining()).also(frame.pixels::get)
        }
    }
    check(captureFlow(0L).contentEquals(captureFlow(0L))) { "Animated flow replay is not deterministic" }
    check(!captureFlow(0L).contentEquals(captureFlow(400_000_000L))) { "Clock perturbation was not detected" }
    println("Fixed-clock scene replay determinism and perturbation checks passed")
}

internal object SceneReplayBenchmark {
    fun run() {
        measureObsPublish()
        measureMultiLineSprings()
        measureCoverPremultiply()
    }

    private fun measureObsPublish() {
        val options = IslandSettings(
            enabled = false, obsEnabled = true, fixedWidth = true, maxWidth = 600, obsScale = 200,
            backgroundStyle = IslandBackgroundStyle.LIQUID_GLASS, sideContent = SideContent.SPECTRUM
        )
        val line = LyricLine(0, 8000, "Benchmarking OBS double-plane publish throughput", "双平面发布吞吐基准",
            listOf(Word(0, 2000, "Benchmarking "), Word(2000, 4000, "OBS "), Word(4000, 8000, "throughput")))
        val track = Track("Bench", "Artist", "")
        val name = "Local\\IslandBench${UUID.randomUUID()}"
        val kernel = Kernel32.INSTANCE
        val channel = ObsChannel(name)
        val handle = checkNotNull(kernel.OpenFileMapping(WinNT.FILE_MAP_WRITE, false, name))
        val reader = checkNotNull(kernel.MapViewOfFile(handle, WinNT.FILE_MAP_WRITE, 0, 0, 0))
        try {
            channel.use { ch ->
                ObsCanvas().use { canvas ->
                    reader.setInt(0, kernel.GetTickCount())
                    val levels = floatArrayOf(.3f, .6f, .4f, .2f)
                    // Warm up
                    repeat(30) { i ->
                        val snap = PlaybackSnapshot(track, line, i * 16L, true, PlaybackStatus.READY)
                        val frame = canvas.render(snap, options, levels, 1.0 / 60.0)
                        ch.publish(frame.width, frame.height, frame.material, frame.pixels, options, frame.maskToken)
                    }
                    val bytesBefore = ch.publishedBytes
                    val fullBefore = ch.fullPublishes
                    val fgOnlyBefore = ch.foregroundOnlyPublishes
                    val frames = 240
                    val renderNs = LongArray(frames)
                    val publishNs = LongArray(frames)
                    var lastW = 0
                    var lastH = 0
                    repeat(frames) { i ->
                        val snap = PlaybackSnapshot(track, line, (30 + i) * 16L, true, PlaybackStatus.READY)
                        val t0 = System.nanoTime()
                        val frame = canvas.render(snap, options, levels, 1.0 / 60.0)
                        val t1 = System.nanoTime()
                        ch.publish(frame.width, frame.height, frame.material, frame.pixels, options, frame.maskToken)
                        val t2 = System.nanoTime()
                        renderNs[i] = t1 - t0
                        publishNs[i] = t2 - t1
                        lastW = frame.width
                        lastH = frame.height
                    }
                    val written = ch.publishedBytes - bytesBefore
                    val full = ch.fullPublishes - fullBefore
                    val fgOnly = ch.foregroundOnlyPublishes - fgOnlyBefore
                    println(String.format(Locale.ROOT,
                        "OBS_PUBLISH %dx%d n=%d render(p50=%.4f p95=%.4f) publish(p50=%.4f p95=%.4f p99=%.4f) ms bytes=%d full=%d fgOnly=%d maskRedraws=%d",
                        lastW, lastH, frames,
                        percentileMs(renderNs, 50), percentileMs(renderNs, 95),
                        percentileMs(publishNs, 50), percentileMs(publishNs, 95), percentileMs(publishNs, 99),
                        written, full, fgOnly, canvas.maskRedraws))
                }
            }
        } finally {
            kernel.UnmapViewOfFile(reader)
            kernel.CloseHandle(handle)
        }
    }

    private fun measureMultiLineSprings() {
        val options = IslandSettings(
            enabled = false, obsEnabled = true, fixedWidth = true, maxWidth = 520,
            experimentalMultiLine = true, translation = true
        )
        val lines = (0 until 8).map { i ->
            LyricLine(i * 400L, i * 400L + 1600L, "Multi-line lyric row $i", "多行歌词 $i", emptyList())
        }
        val track = Track("Multi", "Artist", "")
        val layouts = IslandLyricsLayout.Cache()
        val active = ActiveLyrics()
        val presentation = IslandLyricPresentation()
        val frames = 240
        var multiStepFrames = 0
        var prevLines = emptyList<LyricLine>()
        var transition = 1.0
        val springNs = LongArray(frames)
        val frameNs = LongArray(frames)

        ObsCanvas().use { canvas ->
            repeat(frames) { i ->
                val pos = i * 25L
                val snap = PlaybackSnapshot(track, lines.first(), pos, true, PlaybackStatus.READY,
                    lyrics = lines, translationsResolved = true)
                val visible = active.select(snap, true)
                if (visible != prevLines) {
                    transition = 0.0
                    prevLines = visible
                }
                transition = (transition + 0.016 / IslandLyricPresentation.DURATION).coerceAtMost(1.0)
                val layout = layouts.forSnapshot(snap, options, visible)
                val stepsBefore = presentation.springSteps
                val t0 = System.nanoTime()
                presentation.rows(layout, snap, transition)
                val t1 = System.nanoTime()
                springNs[i] = t1 - t0
                if (presentation.springSteps - stepsBefore > 1) multiStepFrames++

                val f0 = System.nanoTime()
                canvas.render(snap, options, FloatArray(4), 0.016)
                frameNs[i] = System.nanoTime() - f0
            }
        }
        val springSum = springNs.sum().toDouble()
        val frameSum = frameNs.sum().toDouble().coerceAtLeast(1.0)
        println(String.format(Locale.ROOT,
            "MULTILINE_SPRING n=%d multiStepFrames=%d (%.1f%%) steps=%d spring(p50=%.4f p95=%.4f) frame(p50=%.4f p95=%.4f) ms springShare=%.2f%%",
            frames, multiStepFrames, multiStepFrames * 100.0 / frames, presentation.springSteps,
            percentileMs(springNs, 50), percentileMs(springNs, 95),
            percentileMs(frameNs, 50), percentileMs(frameNs, 95),
            springSum * 100.0 / frameSum))
    }

    private fun measureCoverPremultiply() {
        val covers = List(30) { i -> syntheticCover(256, 256, 0x204080 + i * 0x050301) }
        val options = IslandSettings(enabled = false, obsEnabled = true, fixedWidth = true, sideContent = SideContent.COVER)
        val line = LyricLine(0, 5000, "Track switch cover premultiply", null, emptyList())
        val premulNs = LongArray(covers.size)
        val switchNs = LongArray(covers.size)
        ObsCanvas().use { canvas ->
            covers.forEachIndexed { i, cover ->
                val p0 = System.nanoTime()
                val bytes = ByteArray(cover.argb.size * 4)
                NativeDraw.premultiply(cover.argb, bytes)
                Image.makeRaster(ImageInfo(cover.width, cover.height, ColorType.BGRA_8888, ColorAlphaType.PREMUL),
                    bytes, cover.width * 4).close()
                premulNs[i] = System.nanoTime() - p0

                val snap = PlaybackSnapshot(Track("T$i", "A", ""), line, 100L, true, PlaybackStatus.READY,
                    metadata = TrackMetadata(durationMs = 5000, cover = cover, coverRgb = 0x204080))
                val f0 = System.nanoTime()
                canvas.render(snap, options, FloatArray(4), 0.016)
                switchNs[i] = System.nanoTime() - f0
            }
        }
        val share = premulNs.sum() * 100.0 / switchNs.sum().coerceAtLeast(1L)
        println(String.format(Locale.ROOT,
            "COVER_PREMULTIPLY 256x256 n=%d premul(p50=%.4f p95=%.4f) switchFrame(p50=%.4f p95=%.4f) ms share=%.2f%%",
            covers.size, percentileMs(premulNs, 50), percentileMs(premulNs, 95),
            percentileMs(switchNs, 50), percentileMs(switchNs, 95), share))
    }

    private fun percentileMs(samples: LongArray, percent: Int): Double {
        val sorted = samples.sortedArray()
        return sorted[(sorted.size - 1) * percent / 100] / 1e6
    }
}

private fun syntheticCover(width: Int, height: Int, seed: Int): CoverArtwork {
    val argb = IntArray(width * height) { index ->
        val x = index % width
        val y = index / width
        val r = (x * 255 / width) xor (seed ushr 16 and 255)
        val g = (y * 255 / height) xor (seed ushr 8 and 255)
        val b = ((x + y) * 127 / (width + height)) xor (seed and 255)
        (0xd8 shl 24) or ((r and 255) shl 16) or ((g and 255) shl 8) or (b and 255)
    }
    return CoverArtwork(width, height, argb)
}
