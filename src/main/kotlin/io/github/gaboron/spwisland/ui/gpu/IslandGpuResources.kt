// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.ui.gpu

import io.github.gaboron.spwisland.core.CoverArtwork
import io.github.gaboron.spwisland.core.Word
import io.github.gaboron.spwisland.ui.ShapedText
import io.github.gaboron.spwisland.ui.WordGeometry
import org.jetbrains.skia.*
import java.awt.Shape
import java.util.LinkedHashMap
import org.jetbrains.skia.Paint as NativePaint

/** Native paths are prepared once per immutable geometry; no Graphics2D state enters this renderer. */
internal class IslandGpuResources : AutoCloseable {
    private val commands = ShapeCommands()
    private val paths = LinkedHashMap<Shape, Path>(128, .75f, true)
    private val runs = ArrayList<GlyphRun>(8)
    private val covers = LinkedHashMap<CoverArtwork, Image>(4, .75f, true)
    private val timed = ArrayList<TimedRun>(4)
    private val timedLines = ArrayList<TimedLine>(8)
    private val fill = NativePaint().apply { isAntiAlias = true }
    private val stroke = NativePaint().apply {
        isAntiAlias = true; mode = PaintMode.STROKE
        strokeCap = PaintStrokeCap.ROUND; strokeJoin = PaintStrokeJoin.ROUND
    }
    val glow = NativePaint()
    private val opacity = NativePaint()
    var brushes = run {
        NativeDraw.ensureBound()
        NativeDraw.createBrushes().also { check(it != 0L) { "无法创建歌词画笔" } }
    }
        private set
    private var shader: Shader? = null
    private var fillColor: Int? = null
    private var fillAlpha = Float.NaN
    private var fillBlend: BlendMode? = null
    private var strokeColor: Int? = null
    private var strokeAlpha = Float.NaN
    private var strokeSize = Float.NaN

    fun fill(color: Int, alpha: Float = 1f, blend: BlendMode = BlendMode.SRC_OVER): NativePaint {
        if (shader != null) { fill.shader = null; shader?.close(); shader = null; fillColor = null }
        if (fillColor != color) { fill.color = color; fillColor = color; fillAlpha = Float.NaN }
        val combined = (color ushr 24) / 255f * alpha
        if (fillAlpha != combined) { fill.setAlphaf(combined); fillAlpha = combined }
        if (fillBlend != blend) { fill.blendMode = blend; fillBlend = blend }
        return fill
    }

    fun stroke(color: Int, width: Float, alpha: Float = 1f): NativePaint {
        if (strokeColor != color) { stroke.color = color; strokeColor = color; strokeAlpha = Float.NaN }
        val combined = (color ushr 24) / 255f * alpha
        if (strokeAlpha != combined) { stroke.setAlphaf(combined); strokeAlpha = combined }
        if (strokeSize != width) { stroke.strokeWidth = width; strokeSize = width }
        return stroke
    }

    /** Call inside the silhouette clip. A light hairline and a dark inner edge work on either desktop tone. */
    fun blurBorder(canvas: Canvas, path: Path) {
        canvas.drawPath(path, stroke(0x48000000, 4f))
        canvas.drawPath(path, stroke(0x66ffffff, 2f))
    }

    fun gradient(start: Float, end: Float, colors: IntArray, stops: FloatArray, alpha: Float = 1f): NativePaint {
        val next = Shader.makeLinearGradient(start, 0f, end, 0f, Gradient(Gradient.Colors(
            colors.map { Color4f((it ushr 16 and 255) / 255f, (it ushr 8 and 255) / 255f,
                (it and 255) / 255f, (it ushr 24) / 255f) }.toTypedArray(), stops, FilterTileMode.CLAMP)))
        fill.shader = next; shader?.close(); shader = next
        fill.setAlphaf(alpha); fill.blendMode = BlendMode.SRC_OVER
        fillColor = null; fillAlpha = alpha; fillBlend = BlendMode.SRC_OVER
        return fill
    }

    /** Borrowed until another path/region lookup; eviction closes the native object. */
    fun path(shape: Shape): Path = paths[shape] ?: commands.path(shape).also {
        paths[shape] = it
        if (paths.size > 512) paths.entries.iterator().run { next().value.close(); remove() }
    }

    fun glyphRun(geometry: List<WordGeometry.Cell>): GlyphRun {
        val index = runs.indexOfFirst { it.geometry === geometry }
        if (index == 0) return runs[0]
        val run = if (index < 0) GlyphRun(geometry, commands) else runs.removeAt(index)
        runs.add(0, run)
        if (runs.size > 8) runs.removeLast().close()
        return run
    }

    fun timedLine(shaped: ShapedText, words: List<Word>): TimedLine {
        val index = timedLines.indexOfFirst { it.shaped === shaped && it.words === words }
        if (index == 0) return timedLines[0]
        val line = if (index < 0) TimedLine(shaped, words) else timedLines.removeAt(index)
        timedLines.add(0, line)
        if (timedLines.size > 8) timedLines.removeLast()
        return line
    }

    fun timedRun(shaped: ShapedText, words: List<Word>, first: Int, start: Int): TimedRun {
        val index = timed.indexOfFirst { it.shaped === shaped && it.words === words && it.first == first }
        if (index == 0) return timed[0]
        val run = if (index < 0) TimedRun(shaped, words, first, start, commands) else timed.removeAt(index)
        timed.add(0, run)
        if (timed.size > 4) timed.removeLast().close()
        return run
    }

    fun cover(source: CoverArtwork): Image = covers[source] ?: run {
        val bytes = ByteArray(source.argb.size * 4)
        NativeDraw.premultiply(source.argb, bytes)
        Image.makeRaster(ImageInfo(source.width, source.height, ColorType.BGRA_8888, ColorAlphaType.PREMUL), bytes, source.width * 4)
    }.also {
        covers[source] = it
        if (covers.size > 4) covers.entries.iterator().run { next().value.close(); remove() }
    }

    inline fun layer(canvas: Canvas, bounds: Rect, alpha: Float, draw: () -> Unit) {
        if (alpha <= 0f) return
        val save = if (alpha == 1f) canvas.save() else {
            opacity.setAlphaf(alpha.coerceIn(0f, 1f)); canvas.saveLayer(bounds, opacity)
        }
        try { draw() } finally { canvas.restoreToCount(save) }
    }

    override fun close() {
        runs.forEach(GlyphRun::close)
        runs.clear()
        NativeDraw.destroyBrushes(brushes)
        brushes = 0L
        glow.close()
        fill.close(); stroke.close(); opacity.close(); shader?.close(); shader = null
        paths.values.forEach(Path::close); paths.clear()
        timed.forEach(TimedRun::close)
        timed.clear()
        timedLines.clear()
        covers.values.forEach(Image::close); covers.clear()
    }
}

internal inline fun Canvas.scoped(draw: () -> Unit) {
    val count = save()
    try { draw() } finally { restoreToCount(count) }
}
