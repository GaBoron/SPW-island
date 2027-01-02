// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.platform

import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.SendChannel
import org.jetbrains.skia.*
import org.jetbrains.skiko.SkiaLayer
import org.jetbrains.skiko.SkiaLayerProperties
import java.lang.invoke.MethodHandle
import java.lang.invoke.MethodHandles
import java.lang.reflect.Field
import java.util.concurrent.atomic.AtomicBoolean

/** Version-bound Skiko 0.150.1 access; no native object layouts or COM pointer offsets. */
internal class WindowsGpuTextureImport internal constructor(
    private val redrawerProvider: () -> Any?,
    private val expectedRedrawerClass: String = DIRECT3D_REDRAWER_CLASS
) {
    constructor(layer: SkiaLayer) : this({ redrawerGetter?.invoke(layer) })

    data class Adapter(val name: String, val priority: Int)
    class BackdropWake(private val job: Job, private val frames: SendChannel<Unit>) {
        private val pending = AtomicBoolean()

        fun request(): Boolean {
            if (!job.isActive) return false
            if (!pending.compareAndSet(false, true)) return true
            if (frames.trySend(Unit).isSuccess) return true
            pending.set(false)
            return false
        }

        // One send can already be posted to the EDT while another is buffered in Skiko.
        // Keep one capture wake outstanding until the EDT is ready to take the latest frame.
        fun sampleStarted() { pending.set(false) }
    }

    private data class WakeAccess(val job: Job, val channel: SendChannel<Unit>)
    private data class Access(val redrawer: Any, val lock: Any, val handler: Any, val context: MethodHandle,
                              val adapter: Adapter, val wake: WakeAccess?)
    @Volatile private var access: Access? = null
    @Volatile private var incompatible = false
    @Volatile var failure: String? = null
        private set

    private fun find(): Access? {
        if (incompatible) return null
        return try {
            val redrawer = redrawerProvider() ?: return null
            access?.takeIf { it.redrawer === redrawer } ?: run {
                if (redrawer.javaClass.name != expectedRedrawerClass) {
                    failure = "当前绘制后端不是 Skiko Direct3D：${redrawer.javaClass.simpleName}"
                    return null
                }
                fun field(type: Class<*>, name: String) = type.getDeclaredField(name).apply { isAccessible = true }
                val type = redrawer.javaClass
                val lock = field(type, "drawLock").get(redrawer)
                val handler = field(type, "contextHandler").get(redrawer)
                val contextField = findField(handler.javaClass, "context")
                    ?: throw NoSuchFieldException("context")
                val contextGetter = MethodHandles.lookup().unreflectGetter(contextField)
                val name = type.getMethod("getAdapterName").invoke(redrawer) as String
                val properties = field(type, "properties").get(redrawer) as SkiaLayerProperties
                val wake = probeWake(redrawer)
                Access(redrawer, lock, handler, contextGetter, Adapter(name, properties.adapterPriority.ordinal), wake)
                    .also { access = it; failure = null }
            }
        } catch (error: Throwable) {
            val cause = error.cause ?: error
            failure = "Skiko 接口访问失败：${cause.javaClass.simpleName}: ${cause.message}"
            incompatible = true
            null
        }
    }

    private fun probeWake(redrawer: Any): WakeAccess? = try {
        val dispatcher = redrawer.javaClass.getDeclaredField("frameDispatcher").apply { isAccessible = true }
            .get(redrawer)
        val job = dispatcher.javaClass.getDeclaredField("job").apply { isAccessible = true }.get(dispatcher) as Job
        @Suppress("UNCHECKED_CAST")
        val channel = dispatcher.javaClass.getDeclaredField("frameChannel").apply { isAccessible = true }
            .get(dispatcher) as SendChannel<Unit>
        WakeAccess(job, channel)
    } catch (_: ReflectiveOperationException) {
        null
    } catch (_: RuntimeException) {
        null
    }

    val adapter: Adapter? get() = find()?.adapter

    /** Skiko still records on the EDT. Capture can post to its conflated queue from the listener. */
    fun backdropWake(): BackdropWake? {
        if (java.lang.Boolean.getBoolean("spw.island.capture.edtRedraw")) return null
        val wake = find()?.wake ?: return null
        // scheduleFrame itself mutates EDT-owned state. Only the channel is shared across threads.
        return BackdropWake(wake.job, wake.channel)
    }

    fun diagnosticState(): Map<String, Any?> {
        val current = access
        return mapOf(
            "sharedImportAvailable" to (current != null && !incompatible),
            "fastWakeAvailable" to (current?.wake != null && !java.lang.Boolean.getBoolean("spw.island.capture.edtRedraw")),
            "incompatible" to incompatible,
            "failure" to failure
        )
    }

    /** Call only while holding this bridge's draw lock. */
    val context: DirectContext? get() = find()?.let { it.context.invoke(it.handler) as? DirectContext }

    inline fun <T> locked(block: () -> T): T {
        val lock = currentLock() ?: return block()
        return synchronized(lock, block)
    }

    @PublishedApi internal fun currentLock(): Any? = find()?.lock ?: access?.lock

    fun image(resource: Long, width: Int, height: Int): Image? {
        val current = find() ?: error("Skiko Direct3D 导入接口不可用")
        return synchronized(current.lock) {
            // Stock Skiko creates its context on the first playback, after the first recording.
            val context = current.context.invoke(current.handler) as? DirectContext ?: return@synchronized null
            check(!context.isClosed) { "Skiko Direct3D 上下文已释放" }
            BackendRenderTarget.makeDirect3D(width, height, resource, 87, 1, 1).use { target ->
                checkNotNull(Surface.makeFromBackendRenderTarget(context, target, SurfaceOrigin.TOP_LEFT,
                    SurfaceColorFormat.BGRA_8888, null)) { "Direct3D 快照无法包装为 Skia 表面" }.use { surface ->
                    // A wrapped non-texture RT snapshot is a GPU copy into a Skia-owned image.
                    // The native snapshot stays immutable while the capture slot can already be reused.
                    surface.makeImageSnapshot()
                }
            }
        }
    }

    fun release(image: Image) = locked { image.close() }

    companion object {
        private const val DIRECT3D_REDRAWER_CLASS = "org.jetbrains.skiko.redrawer.Direct3DRedrawer"
        private val redrawerGetter: MethodHandle? = try {
            MethodHandles.lookup().unreflect(SkiaLayer::class.java.getMethod("getRedrawer\$skiko"))
        } catch (_: ReflectiveOperationException) {
            null
        }

        private fun findField(type: Class<*>, name: String): Field? {
            var current: Class<*>? = type
            while (current != null) {
                try {
                    return current.getDeclaredField(name).apply { isAccessible = true }
                } catch (_: NoSuchFieldException) {
                    current = current.superclass
                }
            }
            return null
        }
    }
}
