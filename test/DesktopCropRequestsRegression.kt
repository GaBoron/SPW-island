// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.platform

import java.awt.geom.AffineTransform
import java.awt.image.BufferedImage

internal fun checkDesktopCropRequests() {
    fun display(type: Int) = BufferedImage(1, 1, type).createGraphics().let {
        try { it.deviceConfiguration } finally { it.dispose() }
    }
    val requests = DesktopCropRequests()
    var display = display(BufferedImage.TYPE_INT_ARGB)
    val scale = AffineTransform()
    var screenX = 100
    var input = 0L
    fun send(owner: Long = 1, left: Int = -32, width: Int = 320) =
        requests.update(owner, input, display, scale, screenX, 50, left, 0, width, 96)

    check(send())
    repeat(240) { check(!send()) }
    screenX = -400
    check(send() && !send())
    display = display(BufferedImage.TYPE_INT_RGB)
    check(send() && !send())
    scale.setToScale(1.5, 1.5)
    check(send() && !send())
    input = 2L
    check(send() && !send())
    check(send(left = 0) && send(left = 0, width = 352))
    check(send(owner = 3, left = 0, width = 352))
    requests.reset()
    check(send(owner = 3, left = 0, width = 352))
    println("Desktop crop coalescing, movement, display, scale, peer and restart checks passed")
}
