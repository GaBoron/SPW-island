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

/** Unrecoverable Skiko binding mismatch latched per plugin class loader. */
internal class SkikoBindingException(message: String, cause: Throwable? = null) : IllegalStateException(message, cause)

/** Resolve only the Skiko runtime already loaded for this plugin. Each scene owns one native brush set. */
internal object NativeDraw {
    @Volatile private var bound = false
    @Volatile private var bindingFailure: SkikoBindingException? = null

    init {
        WindowsEngine.ensureLoaded()
    }

    /** Verify and bind required Skiko drawing symbols once per plugin class loader. */
    fun ensureBound() {
        if (bound) return
        bindingFailure?.let { throw it }
        synchronized(this) {
            if (bound) return
            bindingFailure?.let { throw it }
            try {
                verifyRequiredBindings(
                    canvasLoader = Canvas::class.java.classLoader,
                    expectedLoader = javaClass.classLoader,
                    findAnchor = {
                        SymbolLookup.loaderLookup().find("Java_org_jetbrains_skia_CanvasKt__1nDrawPath")
                            .map { it.address() }.orElse(null)
                    },
                    binder = ::bind
                )
                bound = true
            } catch (error: SkikoBindingException) {
                bindingFailure = error
                throw error
            }
        }
    }

    internal fun verifyRequiredBindings(
        canvasLoader: ClassLoader?,
        expectedLoader: ClassLoader?,
        findAnchor: () -> Long?,
        binder: (Long) -> Unit
    ) {
        if (canvasLoader !== expectedLoader) {
            throw SkikoBindingException("Skiko 类加载器不匹配")
        }
        val anchor = findAnchor()
            ?: throw SkikoBindingException("当前 Skiko 缺少绘制接口")
        try {
            binder(anchor)
        } catch (error: SkikoBindingException) {
            throw error
        } catch (error: Throwable) {
            throw SkikoBindingException("Skiko 必需符号绑定失败：${error.message ?: error.javaClass.simpleName}", error)
        }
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
                        text: Int, dim: Int, alpha: Float,
                        outline: Paint?, clipSource: Path?, ink: Array<Path?>?)
}
