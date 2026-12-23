// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.ui

import io.github.gaboron.spwisland.core.*
import java.awt.Color
import java.awt.Point
import java.awt.Rectangle
import java.awt.event.MouseEvent
import java.awt.event.MouseWheelEvent
import javax.swing.JButton
import javax.swing.SwingUtilities
import kotlin.math.abs
import kotlin.math.pow

internal fun checkQueuePlacement() {
    checkQueueDrop()
    checkQueueCanvasStability()
    for (width in listOf(400, 800, 1600)) {
        val screen = Rectangle(-width, -50, width, 800)
        for (x in listOf(-width, -width / 2 - 142, -285)) {
            for (y in listOf(-50, 320, 690)) {
                val main = Rectangle(x, y, 285, 60)
                val island = checkNotNull(ControlIsland.place(screen, main, VerticalAnchor.TOP, 640, 1.0, 1.0))
                val list = checkNotNull(island.queue).bounds
                val controls = island.bounds
                val origin = Point(x - island.main.x, y - island.main.y)
                check(screen.contains(Rectangle(origin.x, origin.y, island.panelWidth, island.panelHeight)))
                check(controls.maxX < list.x && controls.centerY in list.minY..list.maxY)
                if (x == -width / 2 - 142) {
                    check(controls.centerX < island.main.centerX && list.centerX > island.main.centerX)
                    if (width >= 800) check(island.main.centerX in controls.minX..controls.maxX)
                }
                val gap = Point(list.x - 5, controls.centerY.toInt())
                val frame = IslandHoverGeometry.frame(main.width, main.height, false, 95,
                    IslandHoverMotion.Pose.SHOWN, controls = island)
                check(!frame.shape.contains(gap) && island.retainsHover(gap.x, gap.y, 18))
                check(frame.shape.contains(list.centerX, list.centerY))
            }
        }
    }
}

private fun checkQueueDrop() {
    val screen = Rectangle(0, 0, 1200, 800)
    for (y in listOf(0, 740)) {
        val main = Rectangle(450, y, 300, 60)
        fun shape(reveal: Double): Pair<ControlIsland, java.awt.Shape> {
            val island = checkNotNull(ControlIsland.place(screen, main, VerticalAnchor.TOP, 640, 1.0, reveal))
            return island to IslandHoverGeometry.frame(main.width, main.height, false, 95,
                IslandHoverMotion.Pose.SHOWN, controls = island).shape
        }
        val (attached, bulb) = shape(.36)
        val x = attached.bounds.maxX
        val center = attached.bounds.centerY
        check(bulb.contains(x + 1, center) && bulb.contains(x + 17, center))
        check(!bulb.contains(x + 1, center + 10) && bulb.contains(x + 17, center + 10))
        val (detached, drop) = shape(.47)
        val edge = detached.bounds.maxX
        check(!drop.contains(edge + 2, center) && drop.contains(edge + 21, center))
        val before = shape(ControlIsland.PINCH - .001).second.bounds2D
        val after = shape(ControlIsland.PINCH + .001).second.bounds2D
        check(abs(before.maxX - after.maxX) < 2)
    }
}

private fun checkQueueCanvasStability() {
    val screen = Rectangle(0, 0, 1920, 1080)
    val dummy = Rectangle(100, 200, 300, 120)
    check(ControlIsland.extent(false) == ControlIsland.EXTENT)
    check(ControlIsland.extent(true) == QueueIsland.MAX_HEIGHT + ControlIsland.GAP + ControlIsland.BOUNCE)
    check(ControlIsland.reservedWidth(360, false) == 360)
    check(ControlIsland.reservedWidth(360, true) == ControlIsland.WIDTH + ControlIsland.GAP + QueueIsland.WIDTH)
    check(ControlIsland.canvasBounds(screen, Rectangle(820, 0, 280, 58), VerticalAnchor.TOP,
        640, java.awt.Insets(2, 15, 2, 15), false, dummy) == dummy)

    val cases = listOf(
        Triple(Rectangle(0, 0, 280, 58), IslandAnchor(HorizontalAnchor.LEFT, VerticalAnchor.TOP), 640),
        Triple(Rectangle(820, 0, 280, 58), IslandAnchor(HorizontalAnchor.CENTER, VerticalAnchor.TOP), 640),
        Triple(Rectangle(280, 0, 280, 58), IslandAnchor(HorizontalAnchor.LEFT, VerticalAnchor.TOP), 640),
        Triple(Rectangle(1640, 0, 280, 58), IslandAnchor(HorizontalAnchor.RIGHT, VerticalAnchor.TOP), 640),
        Triple(Rectangle(820, 511, 280, 58), IslandAnchor(HorizontalAnchor.CENTER, VerticalAnchor.CENTER), 640),
        Triple(Rectangle(820, 1022, 280, 58), IslandAnchor(HorizontalAnchor.CENTER, VerticalAnchor.BOTTOM), 640),
        Triple(Rectangle(820, 0, 280, 58), IslandAnchor(HorizontalAnchor.CENTER, VerticalAnchor.TOP), 360),
        Triple(Rectangle(820, 0, 280, 100), IslandAnchor(HorizontalAnchor.CENTER, VerticalAnchor.TOP), 640)
    )
    for (notch in listOf(false, true)) {
        for ((main, anchor, maxWidth) in cases) {
            if (notch && anchor.vertical != VerticalAnchor.TOP) continue
            var canvasWidth = 0
            var canvasHeight = 0
            var current = Rectangle()
            fun step(expansion: Double, reveal: Double): Rectangle {
                val controls = ControlIsland.place(screen, main, anchor.vertical, maxWidth, expansion, reveal)
                val island = if (controls == null) main else Rectangle(
                    main.x - controls.main.x, main.y - controls.main.y, controls.panelWidth, controls.panelHeight)
                val hoverPadding = IslandHoverGeometry.padding(main.width, main.height, notch)
                val presentation = Rectangle(island.x - hoverPadding.left, island.y - hoverPadding.top,
                    island.width + hoverPadding.left + hoverPadding.right,
                    island.height + hoverPadding.top + hoverPadding.bottom).intersection(screen)
                val controlExtent = ControlIsland.extent(true)
                val placementBounds = ControlIsland.canvasBounds(screen, main, anchor.vertical,
                    maxWidth, hoverPadding, true, presentation)
                val targetCanvasHeight = maxOf(main.height + controlExtent, 22 * 4 + ControlIsland.EXTENT + 60)
                val reservedWidth = ControlIsland.reservedWidth(maxWidth, true)
                val canvasPadding = IslandHoverGeometry.padding(maxOf(reservedWidth, main.width), targetCanvasHeight, notch)
                canvasWidth = maxOf(canvasWidth, reservedWidth + canvasPadding.left + canvasPadding.right, placementBounds.width)
                canvasHeight = maxOf(canvasHeight, targetCanvasHeight + canvasPadding.top + canvasPadding.bottom, placementBounds.height)
                val preferred = IslandPlacement.bounds(screen, IslandPlacement.anchorPoint(placementBounds, anchor),
                    canvasWidth, canvasHeight, anchor)
                current = IslandPlacement.stableCanvasBounds(screen, placementBounds, preferred, current)
                return current
            }
            val initial = step(0.0, 0.0)
            for ((expansion, reveal) in listOf(1.0 to 0.0, 1.0 to .01, 1.0 to .5, 1.0 to 1.0, 1.0 to 0.0)) {
                val next = step(expansion, reveal)
                check(next == initial) { "Window moved on queue open (notch=$notch, main=$main, maxWidth=$maxWidth): $initial -> $next" }
            }
        }
    }
}

internal fun checkQueueInteraction() {
    check(!IslandSettings().controlPlaybackQueue && IslandSettingsDefaults.values["control_playback_queue"] == false)
    val screen = Rectangle(0, 0, 1400, 800)
    val main = Rectangle(550, 0, 300, 58)
    val entries = List(16) { PlaybackQueue.Entry("entry-$it", "同名歌曲", "歌手") }
    var queue = PlaybackQueue(entries, 7)
    val visibility = mutableListOf<Boolean>()
    val played = mutableListOf<String>()
    val actions = object : PlaybackActions {
        override fun previous() {}
        override fun toggle() {}
        override fun next() {}
        override fun showQueue(visible: Boolean) { visibility.add(visible) }
        override fun queueSnapshot() = queue
        override fun playQueueEntry(id: String) { played.add(id) }
        override fun adjustVolume(delta: Double, completed: (Double?) -> Unit) = error("Queue scrolled volume")
    }
    IslandPanel(actions).use { panel ->
        panel.settings = IslandSettings(controlPlaybackQueue = true, scrollVolume = true)
        panel.snapshot = PlaybackSnapshot(Track("Track", "Artist", ""), null, 0, true,
            PlaybackStatus.READY, playbackMode = PlaybackMode.SHUFFLE)
        panel.animatedWidth = main.width.toDouble()
        panel.expanded = true
        fun frame(instant: Boolean = false): ControlIsland {
            val amount = panel.updateQueue(1.0 / 120, instant)
            val island = checkNotNull(ControlIsland.place(screen, main, VerticalAnchor.TOP, 640, 1.0, amount))
            panel.controlIsland = island
            panel.setSize(island.panelWidth, island.panelHeight)
            panel.doLayout()
            return island
        }
        frame()
        val buttons = panel.components.filterIsInstance<JButton>().filter { it.isVisible }.sortedBy { it.x }
        check(panel.gpuFrame().controls.map { it.icon } == listOf(PlaybackIcon.SHUFFLE, PlaybackIcon.PREVIOUS,
            PlaybackIcon.PAUSE, PlaybackIcon.NEXT, PlaybackIcon.QUEUE))
        check(visibility.isEmpty())
        val button = buttons.last()
        val start = button.x - panel.mainBounds.x
        var previous = start
        button.doClick(0)
        repeat(78) { i ->
            if (i == 10 || i == 16) button.doClick(0)
            val state = frame()
            val left = button.x - state.main.x
            check(abs(left - previous) < 10)
            previous = left
            check(state.retainsHover(start + button.width / 2 + state.main.x, button.y + 12, 18))
            if (i in listOf(7, 35, 43, 54, 77)) {
                checkControlPixels(panel) { pixel ->
                    check(pixel(button.x + 20, button.y + 12) ushr 24 > 0)
                }
            }
        }
        check(previous < start && !panel.queueAnimating)
        val list = checkNotNull(panel.controlIsland?.queue).bounds
        check(panel.controlIsland?.queue?.rows == 7)
        val point = Point(list.x + 56, list.y + 76)
        val target = SwingUtilities.getDeepestComponentAt(panel, point.x, point.y)
        check(target is QueuePanel)
        checkControlPixels(panel) { pixel ->
            check(pixel(list.x - 5, point.y) ushr 24 == 0)
            check(pixel(list.x + 24, point.y) and 255 > 190) // Current row marker
            check((list.x + 40..list.x + 100).any { x -> (point.y - 6..point.y + 6).any { y ->
                pixel(x, y) and 255 > 170
            } })
        }
        // A palette change must refresh an already visible queue without changing the track or scroll position.
        val original = panel.settings
        val originalTrack = panel.snapshot
        check(button.foreground == Color.WHITE)
        panel.settings = original.copy(backgroundStyle = IslandBackgroundStyle.CLASSIC_LIGHT)
        frame()
        checkControlPixels(panel) { pixel ->
            check((pixel(list.x + 24, point.y) ushr 16 and 255) < 80)
            check((pixel(list.x + 35, point.y) ushr 16 and 255) > 180)
        }
        check(buttons.all { it.foreground.red < 90 })
        check(button.foreground == IslandTheme.LIGHT.foreground)
        checkQueueAccentModes(panel, button, list, point, original, originalTrack, ::frame)
        panel.settings = original
        panel.snapshot = originalTrack
        frame()
        check(buttons.all { it.foreground.red > 100 })
        check(button.foreground == Color.WHITE)
        fun mouse(id: Int) = target.dispatchEvent(MouseEvent(target, id, 0, 0, 56, 76, 1, false, MouseEvent.BUTTON1))
        fun click() {
            mouse(MouseEvent.MOUSE_PRESSED)
            mouse(MouseEvent.MOUSE_RELEASED)
        }
        click()
        panel.dispatchEvent(MouseWheelEvent(panel, MouseEvent.MOUSE_WHEEL, 0, 0, point.x, point.y, 0,
            false, MouseWheelEvent.WHEEL_UNIT_SCROLL, 1, 2))
        click()
        check(played == listOf("entry-7", "entry-9"))
        checkQueueDrag(panel, target, played)
        mouse(MouseEvent.MOUSE_PRESSED)
        queue = PlaybackQueue(entries.reversed(), 1)
        frame()
        mouse(MouseEvent.MOUSE_RELEASED)
        queue = PlaybackQueue()
        frame()
        click()
        check(played == listOf("entry-7", "entry-9", "entry-15", "entry-0"))
        button.doClick(0)
        check(frame(instant = true).queue == null && button.x - panel.mainBounds.x == start)
        button.doClick(0)
        check(frame(instant = true).queue?.reveal == 1.0)
        // A single row fits between the lyrics and the lower edge of this work area.
        screen.height = main.height + ControlIsland.EXTENT
        queue = PlaybackQueue(entries, 7)
        check(frame().queue?.rows == 1)
        for (id in listOf(MouseEvent.MOUSE_PRESSED, MouseEvent.MOUSE_RELEASED)) {
            target.dispatchEvent(MouseEvent(target, id, 0, 0, 56, 48, 1, false, MouseEvent.BUTTON1))
        }
        check(played.last() == "entry-7")
        panel.settings = panel.settings.copy(controlPlaybackQueue = false)
        check(frame().queue == null && !button.isVisible)
        panel.settings = panel.settings.copy(controlPlaybackQueue = true)
        frame()
        button.doClick(0)
        check(frame(instant = true).queue != null)
        panel.expanded = false
        check(frame(instant = true).queue == null && !target.isVisible)
        check(visibility == listOf(true, false, true, false, true, false, true, false))
    }
    println("Playback queue drop, seven-row rendering, scrollbar capture and selection checks passed")
}

private fun checkQueueAccentModes(
    panel: IslandPanel,
    queueButton: JButton,
    list: Rectangle,
    point: Point,
    baseSettings: IslandSettings,
    baseSnapshot: PlaybackSnapshot,
    frame: () -> ControlIsland
) {
    fun luminance(color: Color): Double {
        fun linear(channel: Int): Double {
            val value = channel / 255.0
            return if (value <= .04045) value / 12.92 else ((value + .055) / 1.055).pow(2.4)
        }
        return .2126 * linear(color.red) + .7152 * linear(color.green) + .0722 * linear(color.blue)
    }
    fun contrast(first: Color, second: Color): Double {
        val a = luminance(first)
        val b = luminance(second)
        return (maxOf(a, b) + .05) / (minOf(a, b) + .05)
    }

    val red = 0xffd93025.toInt()
    val green = 0xff1ea84c.toInt()
    val covers = listOf(0xffd93025.toInt(), 0xffead020.toInt(), 0xff1ea84c.toInt(),
        0xff18a8b8.toInt(), 0xff2266dd.toInt(), 0xff8f3ad9.toInt())
    val modePairs = listOf(
        Triple(IslandBackgroundStyle.CLASSIC, IslandBackgroundStyle.CLASSIC_COLOR, false),
        Triple(IslandBackgroundStyle.CLASSIC_LIGHT, IslandBackgroundStyle.CLASSIC_LIGHT_COLOR, false),
        Triple(null, IslandBackgroundStyle.ARTWORK_FLOW, true)
    )
    for ((monoStyle, coloredStyle, isFlow) in modePairs) {
        if (monoStyle != null) {
            val monoSettings = baseSettings.copy(backgroundStyle = monoStyle)
            val monoTheme = monoSettings.islandTheme
            val monoPalette = IslandPalette.from(monoSettings, red)
            check(monoPalette.accent == monoTheme.foreground)
            check(monoPalette.lyric == monoTheme.foreground)
            check(monoPalette.spectrum == monoTheme.foreground)
            check(monoPalette.background == monoTheme.background)
        }

        val coloredSettings = baseSettings.copy(backgroundStyle = coloredStyle)
        val coloredTheme = coloredSettings.islandTheme
        for (fallback in listOf(null, 0xff808080.toInt(), 0xffa09898.toInt())) {
            val fallbackPalette = IslandPalette.from(coloredSettings, fallback)
            check(fallbackPalette.accent == coloredTheme.foreground)
            check(fallbackPalette.lyric == coloredTheme.foreground)
            check(fallbackPalette.spectrum == coloredTheme.foreground)
            if (!isFlow) check(fallbackPalette.background == coloredTheme.background)
        }
        val minContrast = if (coloredTheme.light) 4.5 else 10.0
        for (cover in covers) {
            val palette = IslandPalette.from(coloredSettings, cover)
            check(palette.accent != coloredTheme.foreground)
            check(palette.lyric != coloredTheme.foreground)
            check(palette.spectrum != coloredTheme.foreground)
            if (!isFlow) check(palette.background != coloredTheme.background)
            check(contrast(palette.accent, palette.background) >= minContrast) {
                "Insufficient accent contrast for style=$coloredStyle cover=${cover.toUInt().toString(16)}"
            }
        }
    }
    for (style in listOf(IslandBackgroundStyle.GAUSSIAN_BLUR, IslandBackgroundStyle.LIQUID_GLASS)) {
        val backdropPalette = IslandPalette.from(baseSettings.copy(backgroundStyle = style), red)
        check(backdropPalette.accent == IslandTheme.DARK.foreground)
        check(backdropPalette.lyric == IslandTheme.DARK.foreground)
        check(backdropPalette.spectrum == IslandTheme.DARK.foreground)
    }

    val coloredDark = baseSettings.copy(backgroundStyle = IslandBackgroundStyle.CLASSIC_COLOR)
    panel.settings = coloredDark
    panel.snapshot = baseSnapshot.copy(metadata = TrackMetadata(coverRgb = red))
    frame()
    val darkRed = IslandPalette.from(coloredDark, red).accent
    check(queueButton.foreground == darkRed)
    check(panel.progress.foreground == darkRed)
    val darkRedQueue = checkNotNull(panel.gpuFrame().queue)
    check(darkRedQueue.accent == darkRed)
    checkControlPixels(panel) { pixel ->
        val marker = pixel(list.x + 24, point.y)
        check((marker ushr 16 and 255) > (marker and 255) + 60) { "Dark queue marker did not adopt red album accent" }
    }

    // Changing an unrelated setting keeps the cached queue when accent and theme match.
    panel.settings = coloredDark.copy(scrollVolume = false)
    frame()
    check(checkNotNull(panel.gpuFrame().queue) === darkRedQueue)

    // Changing the cover hue must refresh the queue cache, open queue button and progress bar.
    panel.snapshot = baseSnapshot.copy(metadata = TrackMetadata(coverRgb = green))
    frame()
    val darkGreen = IslandPalette.from(coloredDark.copy(scrollVolume = false), green).accent
    check(queueButton.foreground == darkGreen)
    check(panel.progress.foreground == darkGreen)
    check(checkNotNull(panel.gpuFrame().queue) !== darkRedQueue)
    checkControlPixels(panel) { pixel ->
        val marker = pixel(list.x + 24, point.y)
        check((marker ushr 8 and 255) > (marker ushr 16 and 255) + 60) { "Dark queue marker did not update to green album accent" }
    }

    // A light theme with a colorful cover uses a readable dark-toned album accent.
    val coloredLight = baseSettings.copy(backgroundStyle = IslandBackgroundStyle.CLASSIC_LIGHT_COLOR)
    panel.settings = coloredLight
    panel.snapshot = baseSnapshot.copy(metadata = TrackMetadata(coverRgb = red))
    frame()
    val lightRed = IslandPalette.from(coloredLight, red).accent
    check(queueButton.foreground == lightRed)
    check(panel.progress.foreground == lightRed)
    checkControlPixels(panel) { pixel ->
        val marker = pixel(list.x + 24, point.y)
        check((marker ushr 16 and 255) > (marker and 255) + 60) { "Light queue marker did not adopt red album accent" }
    }

    // A near-gray cover falls back to monochrome black on light theme.
    panel.snapshot = baseSnapshot.copy(metadata = TrackMetadata(coverRgb = 0xff999090.toInt()))
    frame()
    check(queueButton.foreground == IslandTheme.LIGHT.foreground)
    check(panel.progress.foreground == IslandTheme.LIGHT.foreground)
}

private fun checkQueueDrag(panel: IslandPanel, target: QueuePanel, played: List<String>) {
    val short = QueueScrollbar(target.width, 7, 8)
    val start = short.thumbTop(0)
    short.grab(0, 70)
    check(short.dragTo(75) == 0 && short.thumbTop(0) == start + 5)
    short.release()
    check(short.thumbTop(0) == start)

    val bar = target.width - 8
    fun mouse(id: Int, x: Int, y: Int) {
        val button = if (id == MouseEvent.MOUSE_DRAGGED) MouseEvent.NOBUTTON else MouseEvent.BUTTON1
        target.dispatchEvent(MouseEvent(target, id, 0, 0, x, y, 1, false, button))
    }
    fun clickRow(y: Int) {
        mouse(MouseEvent.MOUSE_PRESSED, 50, y)
        mouse(MouseEvent.MOUSE_RELEASED, 50, y)
    }
    mouse(MouseEvent.MOUSE_PRESSED, bar, 165)
    check(panel.draggingControl)
    mouse(MouseEvent.MOUSE_DRAGGED, target.width + 70, target.height + 50)
    check(panel.draggingControl)
    mouse(MouseEvent.MOUSE_RELEASED, 50, target.height + 50)
    check(!panel.draggingControl && played.size == 2)
    clickRow(222)
    check(played.last() == "entry-15")
    mouse(MouseEvent.MOUSE_PRESSED, bar, 192)
    mouse(MouseEvent.MOUSE_DRAGGED, 50, -60)
    mouse(MouseEvent.MOUSE_RELEASED, 50, 48)
    check(played.size == 3)
    clickRow(48)
    check(played.last() == "entry-0")
    mouse(MouseEvent.MOUSE_PRESSED, bar, 220)
    check(panel.draggingControl)
    target.cancelGesture()
    check(!panel.draggingControl)
    mouse(MouseEvent.MOUSE_RELEASED, 50, 48)
    check(played.size == 4)
}
