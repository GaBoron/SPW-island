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

/** Cache the same text outlines, row highlights and scrollbar for Swing and Skia. */
internal class QueueContent(width: Int, rows: Int, queue: PlaybackQueue?, first: Int, hovered: Int,
                            scrollbar: QueueScrollbar?, active: Boolean, val theme: IslandTheme) {
    data class Part(val shape: Shape, val x: Float, val y: Float, val color: Color)
    val parts = buildList {
        val primary = if (theme.light) theme.button else Color(230, 234, 242)
        val muted = theme.muted
        val accent = if (theme.light) theme.activeButton else Color(174, 212, 255)
        val selection = if (theme.light) Color(19, 105, 212, 28) else Color(130, 182, 255, 36)
        val highlight = if (theme.light) Color(0, 0, 0, 24) else Color(255, 255, 255, 45)
        val thumb = if (theme.light) Color(0, 0, 0, 96) else Color(255, 255, 255, 96)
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
        if (scrollbar != null) {
            val size = if (active) 5f else 3f
            add(Part(RoundRectangle2D.Float(0f, 0f, size, scrollbar.length, size, size),
                width - 7.5f - size / 2, scrollbar.thumbTop(first), if (active) primary else thumb))
        }
    }

    fun paint(target: Graphics2D, island: QueueIsland) {
        val layer = target.create() as Graphics2D
        try {
            layer.translate(island.contentX, island.contentY)
            layer.scale(island.scale, island.scale)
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
