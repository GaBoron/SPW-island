// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.ui.gpu

import io.github.gaboron.spwisland.core.performance
import io.github.gaboron.spwisland.ui.*
import org.jetbrains.skia.*
import io.github.gaboron.spwisland.platform.WindowsDesktopBackdrop

/** Compose the background, lyrics and controls on the same Skia canvas. */
internal class IslandGpuScene(nanoTime: () -> Long = System::nanoTime) : AutoCloseable {
    private val resources = IslandGpuResources()
    private val lyrics = IslandGpuLyrics(resources)
    private val sides = IslandGpuSides(resources)
    private val background = IslandGpuBackground(resources, nanoTime)
    private val controls = IslandGpuControls(resources, lyrics)
    val glassFailure get() = background.glassFailure
    val flowFailure get() = background.flowFailure
    val glassWaitingForCrop get() = background.waitingForCrop

    fun paint(canvas: Canvas, frame: IslandGpuFrame, hover: IslandHoverGeometry.Frame,
              backdrop: WindowsDesktopBackdrop.Sample? = null, context: DirectContext? = null) {
        if (frame.width <= 0 || frame.height <= 0) return
        resources.layer(canvas, hover.opacity.toFloat(), bounds = {
            val bounds = hover.shape.bounds2D
            Rect.makeLTRB(bounds.minX.toFloat() - 1, bounds.minY.toFloat() - 1,
                bounds.maxX.toFloat() + 1, bounds.maxY.toFloat() + 1)
        }) {
            canvas.clipPath(resources.path(hover.shape), ClipMode.INTERSECT, true)
            val palette = IslandPalette.from(frame.settings, frame.snapshot.metadata.coverRgb)
            val liquid = background.draw(canvas, frame, hover, palette, backdrop, context)
            lyrics.adaptiveContrast.begin(if (liquid) background.materialShader else null, canvas, context)
            resources.layer(canvas, hover.contentOpacity.toFloat(), bounds = {
                Rect.makeXYWH(0f, hover.contentOffsetY.toFloat(), frame.width.toFloat(), frame.height.toFloat())
            }) {
                canvas.translate(0f, hover.contentOffsetY.toFloat())
                canvas.clipRect(Rect.makeWH(frame.width.toFloat(), frame.height.toFloat()), ClipMode.INTERSECT, true)
                content(canvas, frame, palette, hover)
            }
            if (liquid) background.drawHighlight(canvas, hover)
        }
    }

    private fun content(canvas: Canvas, frame: IslandGpuFrame, palette: IslandPalette, hover: IslandHoverGeometry.Frame) {
        val (contentX, contentY, contentWidth, lyricHeight) = frame.content
        val layout = IslandContentLayout.from(frame.lyrics.blocks.first().mainLineHeight, frame.settings.sideContent.showsSides)
        canvas.scoped {
            canvas.clipPath(resources.path(hover.lyrics), ClipMode.INTERSECT, true)
            canvas.translate(contentX, contentY)
            sides.leading(canvas, frame.settings.sideContent, frame.snapshot.metadata.cover, frame.bands,
                layout.leadingCenterX, lyricHeight / 2, layout.leadingSize, palette.spectrum.rgb)
            lyrics.rows(canvas, frame, contentWidth, lyricHeight, layout.textInset)
            sides.trailing(canvas, frame.settings.sideContent, frame.snapshot, frame.bands, layout.statusCenterX(contentWidth),
                lyricHeight / 2, layout.leadingSize, palette, frame.settings.performance.animateLayout)
        }
        controls.draw(canvas, frame)
    }

    override fun close() { lyrics.adaptiveContrast.close(); background.close(); resources.close() }
}
