// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.ui

import io.github.gaboron.spwisland.core.PlaybackQueue
import java.awt.AlphaComposite
import java.awt.Color
import java.awt.Font
import java.awt.Graphics2D
import java.awt.Shape
import java.awt.geom.Path2D
import java.awt.geom.RoundRectangle2D
import java.text.BreakIterator
import java.util.Locale

/** Cache the same text outlines, row highlights and scroll indicator for Swing and Skia. */
internal class QueueContent(width: Int, rows: Int, queue: PlaybackQueue?, first: Int, hovered: Int) {
    data class Part(val shape: Shape, val x: Float, val y: Float, val color: Color)
    val parts = buildList {
        fun label(text: ShapedText, x: Float, baseline: Float, color: Color) {
            add(Part(text.outline, x, baseline, color))
        }
        val entries = queue?.entries.orEmpty()
        label(LyricTypography.shape("播放队列", heading), 19f, 23f, primary)
        if (entries.isEmpty()) {
            val message = if (queue == null) "正在读取…" else queue.message ?: "队列为空"
            val status = fit(message, title, width - 24f)
            label(status, (width - status.width) / 2, QueueIsland.HEADER + rows * QueueIsland.ROW / 2f + 2f, muted)
            return@buildList
        }
        val end = minOf(first + rows, entries.size)
        val count = LyricTypography.shape("${entries.size} 首", detail)
        if (width - count.width > 98) label(count, width - count.width - 19f, 23f, muted)
        for (index in first until end) {
            val entry = entries[index]
            val current = index == queue?.currentIndex
            val y = (QueueIsland.HEADER + (index - first) * QueueIsland.ROW).toFloat()
            if (current || index == hovered) {
                val background = if (index == hovered) highlight else selection
                add(Part(RoundRectangle2D.Float(0f, 0f, width - 22f, QueueIsland.ROW - 1f, 18f, 18f),
                    10f, y, background))
            }
            if (current) add(Part(triangle, 21f, y + 9f, accent))
            else {
                val number = LyricTypography.shape((index + 1).toString(), numberFont)
                if (number.width <= 29f) label(number, 25f - number.width / 2f, y + 18f, muted)
            }
            val available = width - 60f
            val artist = entry.artist.takeIf { it.isNotBlank() && available >= 110f }
                ?.let { fit(it, detail, available * .38f) }
            val name = fit(entry.title.ifBlank { "未知曲目" }, title, available - (artist?.width?.plus(8f) ?: 0f))
            label(name, 40f, y + 19f, if (current) accent else primary)
            if (artist != null) label(artist, 48f + name.width, y + 19f, muted)
        }
        if (entries.size > rows) {
            val track = rows * QueueIsland.ROW - 10f
            val length = maxOf(12f, track * rows / entries.size)
            val y = QueueIsland.HEADER + 5f + (track - length) * first / (entries.size - rows)
            add(Part(RoundRectangle2D.Float(0f, 0f, 2.5f, length, 2.5f, 2.5f), width - 8f, y, thumb))
        }
    }

    fun paint(target: Graphics2D, island: QueueIsland) {
        val layer = target.create() as Graphics2D
        try {
            layer.translate(island.left, island.bounds.y)
            layer.clipRect(0, 0, island.width.toInt(), island.bounds.height)
            layer.composite = AlphaComposite.SrcOver.derive(island.opacity)
            for (part in parts) {
                layer.translate(part.x.toDouble(), part.y.toDouble())
                layer.color = part.color
                layer.fill(part.shape)
                layer.translate(-part.x.toDouble(), -part.y.toDouble())
            }
        } finally { layer.dispose() }
    }

    private companion object {
        val heading = SystemUiFont.derive(Font.BOLD, 13f)
        val title = SystemUiFont.derive(Font.PLAIN, 13f)
        val detail = SystemUiFont.derive(Font.PLAIN, 11f)
        val numberFont = SystemUiFont.derive(Font.PLAIN, 10f)
        val primary = Color(230, 234, 242)
        val muted = Color(165, 174, 192)
        val accent = Color(174, 212, 255)
        val selection = Color(130, 182, 255, 36)
        val highlight = Color(255, 255, 255, 45)
        val thumb = Color(255, 255, 255, 96)
        val triangle = Path2D.Float().apply {
            moveTo(0f, 0f)
            lineTo(8f, 5f)
            lineTo(0f, 10f)
            closePath()
        }

        fun fit(text: String, font: Font, width: Float): ShapedText {
            val sample = text.take(128)
            val full = LyricTypography.shape(sample, font)
            if (full.width <= width && sample == text) return full
            val ellipsis = LyricTypography.shape("…", font)
            val breaks = BreakIterator.getCharacterInstance(Locale.ROOT).apply { setText(sample) }
            val cut = full.layout.hitTestChar((width - ellipsis.width).coerceAtLeast(0f), 0f).insertionIndex
            var end = if (breaks.isBoundary(cut)) cut else breaks.preceding(cut)
            while (end > 0) {
                val short = LyricTypography.shape(sample.substring(0, end) + "…", font)
                if (short.width <= width) return short
                end = breaks.preceding(end)
            }
            return ellipsis
        }
    }
}
