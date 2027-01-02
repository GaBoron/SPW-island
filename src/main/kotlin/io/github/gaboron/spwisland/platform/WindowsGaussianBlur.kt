// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.platform

import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.ptr.PointerByReference
import io.github.gaboron.spwisland.core.GlassStatus
import io.github.gaboron.spwisland.diagnostics.IslandLog
import java.awt.Shape
import java.awt.Window
import java.awt.geom.AffineTransform
import java.awt.geom.PathIterator
import javax.swing.SwingUtilities

/** DWM follows the HWND and the desktop. Only changes to the local silhouette need a native call. */
internal class WindowsGaussianBlur(private val owner: Window) : AutoCloseable {
    private interface Api : Library {
        fun BlurCreate(window: Pointer, handle: PointerByReference): Int
        fun BlurUpdate(handle: Pointer, path: FloatArray, count: Int, winding: Int, opacity: Float): Int
        fun BlurDestroy(handle: Pointer)
    }

    private companion object {
        val api: Api by lazy {
            val library = WindowsNativeResources.extract("/native/spw-island-glass.dll")
            Native.load(library.toString(), Api::class.java)
        }
    }

    private var handle: Pointer? = null
    private var failure: String? = null
    private var previous: Shape? = null
    private var previousX = 0
    private var previousY = 0
    private var previousScaleX = 0f
    private var previousScaleY = 0f
    private var previousOpacity = 0f
    private var previousCount = 0
    private var previousWinding = PathIterator.WIND_EVEN_ODD
    private val transform = AffineTransform()
    private var path = FloatArray(256)
    private val points = FloatArray(6)
    val active get() = handle != null
    val status get() = when {
        failure != null -> GlassStatus("使用经典背景", failure.orEmpty(), warning = true)
        active -> GlassStatus("Windows 原生合成", "模糊效果受系统透明效果和电源策略影响。")
        else -> GlassStatus("等待窗口显示")
    }

    fun update(shape: Shape, x: Int, y: Int, scaleX: Float, scaleY: Float, opacity: Float = 1f) {
        check(SwingUtilities.isEventDispatchThread())
        if (failure != null || !owner.isDisplayable) return
        val sameGeometry = previous === shape && previousX == x && previousY == y &&
            previousScaleX == scaleX && previousScaleY == scaleY
        if (sameGeometry && previousOpacity == opacity) return
        try {
            val current = handle ?: run {
                val result = PointerByReference()
                checkResult(api.BlurCreate(Native.getWindowPointer(owner), result), "创建")
                checkNotNull(result.value).also { handle = it }
            }
            if (!sameGeometry) {
                transform.setToScale(scaleX.toDouble(), scaleY.toDouble())
                transform.translate(x.toDouble(), y.toDouble())
                val segments = shape.getPathIterator(transform)
                var count = 0
                while (!segments.isDone) {
                    val type = segments.currentSegment(points)
                    val size = when (type) {
                        PathIterator.SEG_CLOSE -> 0
                        PathIterator.SEG_QUADTO -> 4
                        PathIterator.SEG_CUBICTO -> 6
                        else -> 2
                    }
                    if (count + size + 1 > path.size) path = path.copyOf(path.size * 2)
                    path[count++] = type.toFloat()
                    points.copyInto(path, count, 0, size)
                    count += size
                    segments.next()
                }
                previousCount = count
                previousWinding = segments.windingRule
            }
            checkResult(api.BlurUpdate(current, path, previousCount, previousWinding, opacity), "裁剪")
            previous = shape
            previousX = x
            previousY = y
            previousScaleX = scaleX
            previousScaleY = scaleY
            previousOpacity = opacity
        } catch (error: Throwable) {
            close()
            failure = error.message ?: error.javaClass.simpleName
            IslandLog.failure("rendering", "gaussian.classic_fallback", error)
        }
    }

    private fun checkResult(code: Int, action: String) {
        check(code >= 0) { "Windows 原生模糊${action}失败，HRESULT 0x${code.toUInt().toString(16)}" }
    }

    override fun close() {
        failure = null
        val current = handle ?: return
        check(SwingUtilities.isEventDispatchThread())
        handle = null
        previous = null
        api.BlurDestroy(current)
    }
}
