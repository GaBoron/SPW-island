// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.ui.gpu

import io.github.gaboron.spwisland.platform.WindowsEngine
import org.jetbrains.skia.Canvas
import org.jetbrains.skia.Paint
import org.jetbrains.skia.Path
import org.jetbrains.skia.PathBuilder
import java.lang.foreign.SymbolLookup
import java.nio.DoubleBuffer
import java.nio.FloatBuffer
import java.nio.LongBuffer

/** Resolve only the Skiko runtime already loaded for this plugin. Each scene owns one native brush set. */
internal object NativeDraw {
    init {
        WindowsEngine.ensureLoaded()
        check(Canvas::class.java.classLoader === javaClass.classLoader) { "Skiko 类加载器不匹配" }
        val anchor = SymbolLookup.loaderLookup().find("Java_org_jetbrains_skia_CanvasKt__1nDrawPath")
            .orElseThrow { IllegalStateException("当前 Skiko 缺少绘制接口") }
        bind(anchor.address())
    }

    private external fun bind(drawPath: Long)
    external fun createBrushes(): Long
    external fun destroyBrushes(handle: Long)
    external fun append(builder: PathBuilder, commands: DoubleBuffer, count: Int)
    external fun contour(commands: DoubleBuffer, length: Int, tolerance: Double, segments: Int, output: FloatBuffer): Int
    external fun premultiply(argb: IntArray, bgra: ByteArray)
    external fun parts(canvas: Canvas, paths: Array<Path?>, offsets: FloatArray, colors: IntArray,
                       count: Int, alpha: Float, brushes: Long)
    external fun glyphs(canvas: Canvas, brushes: Long, paths: Array<Path>,
                        layout: DoubleBuffer, timings: LongBuffer, poses: DoubleBuffer?, count: Int,
                        time: Long, size: Float, left: Float, right: Float, ltr: Boolean,
                        text: Int, dim: Int, glowTint: Int, alpha: Float,
                        outline: Paint?, clipSource: Path?, ink: Array<Path?>?)
}
