// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.host

import io.github.gaboron.spwhooks.playback.VolumeBindings

import com.xuncorp.spw.workshop.api.WorkshopApi
import java.lang.reflect.InvocationTargetException
import javax.swing.SwingUtilities

/** Updates SPW 1.19's player, Compose state and saved volume without the hotkey's toast. */
internal class HostVolumeControl(private val report: (Throwable) -> Unit) : AutoCloseable {
    private val binding by lazy { runCatching { VolumeBindings.resolve(WorkshopApi::class.java.classLoader) } }
    @Volatile private var closed = false
    private var failureReported = false

    fun adjust(delta: Double, completed: (Double?) -> Unit) = change(delta, false, completed)
    fun set(value: Double, completed: (Double?) -> Unit) = change(value, true, completed)

    private fun change(input: Double, absolute: Boolean, completed: (Double?) -> Unit) {
        val operation = {
            val value = if (closed || !input.isFinite()) null else try {
                val target = binding.getOrThrow()
                val current = target.read.invoke(target.config) as Float
                check(current.isFinite() && current in 0f..1f) { "SPW 返回了无效音量" }
                val next = if (absolute) input.coerceIn(0.0, 1.0).toFloat() else
                    (current + input.coerceIn(-1.0, 1.0).toFloat()).coerceIn(0f, 1f)
                if (next != current) {
                    target.update.invoke(target.config, next)
                    target.change.invoke(target.controller, next)
                    target.save.invoke(target.storage, "volume", next)
                }
                (target.read.invoke(target.config) as Float).toDouble().also {
                    check(it.isFinite() && it in 0.0..1.0) { "SPW 返回了无效音量" }
                }
            } catch (error: Exception) {
                if (!failureReported) {
                    failureReported = true
                    val cause = (error as? InvocationTargetException)?.targetException ?: error
                    report(IllegalStateException("当前 SPW 的词岛音量控制不可用：${cause.message}", cause))
                }
                null
            }
            completed(value)
        }
        if (SwingUtilities.isEventDispatchThread()) operation() else SwingUtilities.invokeLater(operation)
    }

    override fun close() { closed = true }
}
