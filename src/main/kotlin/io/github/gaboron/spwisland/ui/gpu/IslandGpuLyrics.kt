// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.ui.gpu

import io.github.gaboron.spwisland.core.*
import io.github.gaboron.spwisland.longtone.LongToneAnalysis
import io.github.gaboron.spwisland.ui.*
import org.jetbrains.skia.*
import java.awt.Color

/** Draws cached native glyph paths directly, sharing the existing timing and font shaping. */
internal class IslandGpuLyrics(private val resources: IslandGpuResources) {
    val adaptiveContrast = IslandLyricContrast()
    private val motion by lazy { LyricMotionBatch() }
    private val placementCache = LyricTextPlacement()
    private val hsb = FloatArray(3)

    fun rows(canvas: Canvas, frame: IslandGpuFrame, width: Float, height: Float, inset: Float) {
        IslandLyricPresentation.rows(frame.lyrics, frame.previousLyrics, height, frame.transition, frame.settings.fontSize).forEach { pose ->
            val snapshot = if (pose.previous) frame.outgoing ?: return@forEach else frame.snapshot
            val block = pose.layout.block
            val palette = IslandPalette.from(frame.settings, snapshot.metadata.coverRgb)
            val time = snapshot.positionMs + frame.settings.offsetMs
            canvas.scoped {
                canvas.clipRect(Rect.makeXYWH(inset - 8, 2f, width - inset * 2 + 16, height - 4f), ClipMode.INTERSECT, true)
                canvas.translate(width / 2, height / 2 + pose.offset.toFloat())
                canvas.scale(pose.scale.toFloat(), pose.scale.toFloat()); canvas.translate(-width / 2, -height / 2)
                line(canvas, block.shapedMain, block.main, block.timedWords,
                    if (block.timedWords.isNotEmpty()) time else (time - (block.line?.startMs ?: 0)).coerceAtLeast(0),
                    inset, pose.layout.mainBaseline, width - inset * 2, block.mainFont.size2D,
                    frame.settings.karaoke, frame.settings.performance.detailedKaraoke,
                    palette.colors(palette.lyric, frame.nativeBlur), pose.opacity, frame.longTones, adaptive = true,
                    allowLongTone = block.allowLongTone)
                block.shapedSub?.let { shaped -> line(canvas, shaped, block.sub.orEmpty(), emptyList(),
                    (time - (block.line?.startMs ?: 0)).coerceAtLeast(0), inset, pose.layout.subBaseline,
                    width - inset * 2, block.subFont.size2D, false, false,
                    palette.colors(palette.theme.translation, frame.nativeBlur), pose.opacity, frame.longTones, adaptive = true) }
            }
        }
    }

    fun line(canvas: Canvas, shaped: ShapedText, text: String, words: List<Word>, time: Long,
             x: Float, baseline: Float, available: Float, size: Float, karaoke: Boolean, detailed: Boolean,
             colors: LyricColors, alpha: Float, longTones: LongToneAnalysis? = null,
             adaptive: Boolean = false, allowLongTone: Boolean = true) {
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
                    longTones.takeIf { allowLongTone }, adaptiveLine, x - placement.origin - size * .16f,
                    x - placement.origin + available + size * .16f)
            }
        }
    }

    private fun words(canvas: Canvas, shaped: ShapedText, words: List<Word>, geometry: List<WordGeometry.Cell>,
                      time: Long, size: Float, colors: LyricColors, alpha: Float,
                      longTones: LongToneAnalysis?, adaptive: Boolean, left: Float, right: Float) {
        val batch = motion
        batch.sample(words, geometry, longTones?.forWords(words), time)
        val run = resources.glyphRun(geometry)
        val shader = if (adaptive) adaptiveContrast.lineShader else null
        val outline = if (shader == null && colors.outline == null) null else
            resources.stroke((colors.outline ?: IslandTheme.DARK.outline).rgb, (size * .09f).coerceAtLeast(1.5f), alpha)
        val color = colors.text
        Color.RGBtoHSB(color.red, color.green, color.blue, hsb)
        val tint = Color.HSBtoRGB(hsb[0], minOf(hsb[1], .18f), 1f)
        if (shader != null) outline?.shader = shader
        try {
            NativeDraw.glyphs(canvas, resources, run.paths, run.layout, batch.input, batch.poses, words.size,
                time, size, left, right, shaped.layout.isLeftToRight, color.rgb, colors.dim.rgb, tint, alpha,
                resources.glyphFill, resources.glyphGlow, outline, null, null)
        } finally {
            if (shader != null) outline?.shader = null
        }
    }

    private fun timed(canvas: Canvas, shaped: ShapedText, words: List<Word>, time: Long, size: Float,
                      colors: LyricColors, alpha: Float, adaptive: Boolean, left: Float, right: Float) {
        val source = resources.path(shaped.outline)
        outline(canvas, source, size, colors.outline, alpha, adaptive)
        var first = 0
        var start = 0
        while (first < words.size) {
            val run = resources.timedRun(shaped, words, first, start)
            NativeDraw.glyphs(canvas, resources, run.paths, run.bounds, run.timings, null, run.count,
                time, size, left, right, shaped.layout.isLeftToRight, colors.text.rgb, colors.dim.rgb, 0, alpha,
                resources.glyphFill, resources.glyphGlow, null, source, run.ink)
            first += run.count
            start = run.end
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
