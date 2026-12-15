// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.platform

import java.awt.GraphicsConfiguration
import java.awt.Point
import java.awt.Rectangle
import java.awt.geom.AffineTransform

/** EDT-only. A crop is client-relative, so a stationary rectangle can move between displays. */
internal class DesktopCropRequests {
    private var owner = 0L
    private var input = 0L
    private var display: GraphicsConfiguration? = null
    private val scale = AffineTransform()
    private val origin = Point()
    private val crop = Rectangle()

    fun update(owner: Long, input: Long, display: GraphicsConfiguration, scale: AffineTransform,
               screenX: Int, screenY: Int, x: Int, y: Int, width: Int, height: Int): Boolean {
        if (this.owner == owner && this.input == input && this.display === display &&
            this.scale == scale && origin.x == screenX && origin.y == screenY &&
            crop.x == x && crop.y == y && crop.width == width && crop.height == height) return false
        this.owner = owner
        this.input = input
        this.display = display
        this.scale.setTransform(scale)
        origin.setLocation(screenX, screenY)
        crop.setBounds(x, y, width, height)
        return true
    }

    fun reset() {
        display = null
    }
}
