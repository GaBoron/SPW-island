// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.ui.gpu

import io.github.gaboron.spwisland.core.*
import io.github.gaboron.spwisland.ui.*
import org.jetbrains.skia.*
import java.awt.Color

/** Draws cached native glyph paths directly, sharing the existing timing and font shaping. */
internal class IslandGpuLyrics(private val resources: IslandGpuResources) {
    val adaptiveContrast = IslandLyricContrast()
    private val presentation = IslandLyricPresentation()
    private val placementCache = LyricTextPlacement()
    private val hsb = FloatArray(3)

    fun rows(canvas: Canvas, frame: IslandGpuFrame, width: Float, height: Float, inset: Float) {
        presentation.rows(frame.lyrics, frame.snapshot, frame.transition).forEach { pose ->
            if (pose.opacity <= 0f) return@forEach
            val block = pose.layout.block
            val palette = IslandPalette.from(frame.settings, pose.coverRgb)
            val time = pose.time + frame.settings.offsetMs
            canvas.scoped {
                canvas.clipRect(Rect.makeXYWH(inset - 8, 2f, width - inset * 2 + 16, height - 4f), ClipMode.INTERSECT, true)
                canvas.translate(width / 2, height / 2 + pose.y.toFloat())
                canvas.scale(pose.scale.toFloat(), pose.scale.toFloat())
                canvas.translate(-width / 2, -pose.layout.mainBaseline)
                line(canvas, block.shapedMain, block.main, block.timedWords,
                    if (block.timedWords.isNotEmpty()) time else (time - (block.line?.startMs ?: 0)).coerceAtLeast(0),
                    inset, pose.layout.mainBaseline, width - inset * 2, block.mainFont.size2D,
                    frame.settings.karaoke, frame.settings.performance.detailedKaraoke,
                    palette.colors(palette.lyric, frame.nativeBlur), pose.opacity, block.longTones, adaptive = true)
                block.shapedSub?.let { shaped -> line(canvas, shaped, block.sub.orEmpty(), emptyList(),
                    (time - (block.line?.startMs ?: 0)).coerceAtLeast(0), inset, pose.layout.subBaseline,
                    width - inset * 2, block.subFont.size2D, false, false,
                    palette.colors(palette.theme.translation, frame.nativeBlur), pose.opacity, adaptive = true) }
            }
        }
    }

    fun line(canvas: Canvas, shaped: ShapedText, text: String, words: List<Word>, time: Long,
             x: Float, baseline: Float, available: Float, size: Float, karaoke: Boolean, detailed: Boolean,
             colors: LyricColors, alpha: Float, longTones: BooleanArray? = null,
             adaptive: Boolean = false) {
        if (text.isEmpty() || available <= 0) return
        val color = colors.text.rgb
        val adaptiveLine = adaptive && adaptiveContrast.active
        val placement = placementCache.calculate(shaped, text, words, time, x, available, karaoke, detailed)
        canvas.scoped {
            canvas.clipRect(Rect.makeXYWH(x - size * .16f, baseline - shaped.layout.ascent - size * .3f,
                available + size * .32f, shaped.layout.ascent + shaped.layout.descent + size * .6f), ClipMode.INTERSECT, true)
            canvas.translate(placement.origin, baseline)
            if (adaptiveLine) adaptiveContrast.prepareLine(canvas,
                maxOf(shaped.left, x - placement.origin), minOf(shaped.right, x + available - placement.origin),
                shaped.layout.ascent, shaped.layout.descent, color)
            when {
                !karaoke || words.isEmpty() -> {
                    val path = resources.path(shaped.outline)
                    val paint = resources.fill(color, alpha)
                    outline(canvas, path, size, colors.outline, alpha, adaptiveLine)
                    canvas.drawPath(path, paint)
                }
                placement.lightweight -> {
                    val path = resources.path(shaped.outline)
                    outline(canvas, path, size, colors.outline, alpha, adaptiveLine)
                    canvas.drawPath(path, resources.fill(colors.dim.rgb, alpha))
                    val width = if (shaped.layout.isLeftToRight) placement.boundary - shaped.left else shaped.right - placement.boundary
                    if (width > 0) {
                        val start = if (shaped.layout.isLeftToRight) shaped.left else placement.boundary
                        canvas.clipRect(Rect.makeXYWH(start, -shaped.layout.ascent, width, shaped.layout.ascent + shaped.layout.descent), ClipMode.INTERSECT, true)
                        canvas.drawPath(path, resources.fill(color, alpha))
                    }
                }
                placement.geometry == null -> timed(canvas, shaped, words, time, size, colors, alpha, adaptiveLine,
                    x - placement.origin - size * .16f, x - placement.origin + available + size * .16f)
                else -> words(canvas, shaped, words, placement.geometry, time, size, colors, alpha,
                    longTones, adaptiveLine, x - placement.origin - size * .16f,
                    x - placement.origin + available + size * .16f)
            }
        }
    }

    private fun words(canvas: Canvas, shaped: ShapedText, words: List<Word>, geometry: List<WordGeometry.Cell>,
                      time: Long, size: Float, colors: LyricColors, alpha: Float,
                      longTones: BooleanArray?, adaptive: Boolean, left: Float, right: Float) {
        val run = resources.glyphRun(geometry)
        val batch = run.motion
        batch.sample(words, geometry, longTones, time)
        val shader = if (adaptive) adaptiveContrast.lineShader else null
        val outline = if (shader == null && colors.outline == null) null else
            resources.stroke((colors.outline ?: IslandTheme.DARK.outline).rgb, (size * .09f).coerceAtLeast(1.5f), alpha)
        val color = colors.text
        if (batch.glowCount > 0) {
            Color.RGBtoHSB(color.red, color.green, color.blue, hsb)
            resources.glow.color = Color.HSBtoRGB(hsb[0], minOf(hsb[1], .18f), 1f)
            run.drawGlow(canvas, size, left, right, resources.glow, alpha)
        }
        if (shader != null) outline?.shader = shader
        try {
            NativeDraw.glyphs(canvas, resources.brushes, run.paths, run.layout, batch.input, batch.poses, words.size,
                time, size, left, right, shaped.layout.isLeftToRight, color.rgb, colors.dim.rgb, alpha,
                outline, null, null)
        } finally {
            if (shader != null) outline?.shader = null
        }
    }

    private fun timed(canvas: Canvas, shaped: ShapedText, words: List<Word>, time: Long, size: Float,
                      colors: LyricColors, alpha: Float, adaptive: Boolean, left: Float, right: Float) {
        val source = resources.path(shaped.outline)
        outline(canvas, source, size, colors.outline, alpha, adaptive)
        fun draw(run: TimedRun) {
            NativeDraw.glyphs(canvas, resources.brushes, run.paths, run.bounds, run.timings, null, run.count,
                time, size, left, right, shaped.layout.isLeftToRight, colors.text.rgb, colors.dim.rgb, alpha,
                null, source, run.ink)
        }
        if (words.size <= TimedRun.CAPACITY) {
            draw(resources.timedRun(shaped, words, 0, 0))
            return
        }
        for (span in resources.timedLine(shaped, words).spans) {
            // Match the two-pixel guard in NativeDraw.glyphs.
            if (span.right < left - 2f || span.left > right + 2f) continue
            draw(resources.timedRun(shaped, words, span.first, span.start))
        }
    }

    private fun outline(canvas: Canvas, path: Path, size: Float,
                        color: Color?, alpha: Float, adaptive: Boolean) {
        if (!adaptive && color == null) return
        val paint = resources.stroke((color ?: IslandTheme.DARK.outline).rgb, (size * .09f).coerceAtLeast(1.5f), alpha)
        if (adaptive && adaptiveContrast.draw(canvas, path, paint)) return
        if (color != null) canvas.drawPath(path, paint)
    }
}
