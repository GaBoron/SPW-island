// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.host

import com.xuncorp.spw.workshop.api.PluginPermission
import com.xuncorp.spw.workshop.api.WorkshopApi
import io.github.gaboron.spwisland.core.*
import io.github.gaboron.spwisland.diagnostics.DiagnosticExecutors
import io.github.gaboron.spwisland.diagnostics.IslandLog
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/** Reads the host queue off the render thread; only confirmed modes reach the playback snapshot. */
internal class HostPlaybackQueue(
    private val settings: () -> IslandSettings,
    private val hostActive: () -> Boolean,
    private val changed: (PlaybackMode?) -> Unit,
    private val report: (Throwable) -> Unit
) : AutoCloseable {
    private class Binding {
        private val loader = WorkshopApi::class.java.classLoader
        private val controllerType = Class.forName("com.xuncorp.voxzen.service.PlaybackController", false, loader)
        private val flowType = Class.forName("kotlinx.coroutines.flow.StateFlow", false, loader)
        private val controller = controllerType.getField("INSTANCE").get(null)
        private val queue = controllerType.getMethod("getPlaybackQueueState").also {
            check(flowType.isAssignableFrom(it.returnType))
        }
        private val value = flowType.getMethod("getValue")
        private val change = controllerType.methods.single {
            it.name == "changePlaybackMode" && it.returnType == Void.TYPE &&
                it.parameterTypes.singleOrNull()?.isEnum == true
        }
        private val modeType = change.parameterTypes.single()
        private val modes = modeType.enumConstants.associateBy { (it as Enum<*>).name }
        private val names = mapOf(
            PlaybackMode.SEQUENTIAL to "CircleEnd", PlaybackMode.REPEAT_ALL to "Circle",
            PlaybackMode.REPEAT_ONE to "RepeatOne", PlaybackMode.SHUFFLE to "Random"
        )
        private var mode: Method? = null
        private val entries by lazy { runCatching { HostQueueEntries(state().javaClass, modeType) } }
        val selection by lazy { HostQueueSelection(controller) }

        init { check(modes.keys.containsAll(names.values)) { "SPW 播放模式不兼容" } }

        fun state(): Any = checkNotNull(value.invoke(queue.invoke(controller))) { "SPW 播放队列状态不可用" }

        fun read(state: Any): PlaybackMode {
            // SPW can rename the queue state and enum. The setter and getter still share the enum type.
            val getter = mode?.takeIf { it.declaringClass.isInstance(state) } ?: state.javaClass.methods.single {
                it.parameterCount == 0 && it.returnType == modeType
            }.also { mode = it }
            val name = (getter.invoke(state) as Enum<*>).name
            return names.entries.single { it.value == name }.key
        }

        fun cycle() { change.invoke(controller, modes.getValue(names.getValue(read(state()).next()))) }

        fun snapshot(state: Any, mode: PlaybackMode) = entries.getOrThrow().read(state, mode == PlaybackMode.SHUFFLE)
    }

    private val worker = DiagnosticExecutors.scheduled(IslandLog.threads("SPW Island playback queue")).apply {
        removeOnCancelPolicy = true
    }
    private val binding by lazy { runCatching { Binding() } }
    @Volatile private var closed = false
    private var pending: ScheduledFuture<*>? = null
    private var failureLogged = false
    private var queueFailureLogged = false
    private var lastState: Any? = null
    @Volatile private var visible = false
    @Volatile var snapshot: PlaybackQueue? = null
        private set

    fun show(visible: Boolean) {
        this.visible = visible
        if (visible) refresh() else submit { clearEntries() }
    }

    fun trackChanged() {
        if (visible) refresh()
    }

    fun play(id: String) = submit {
        val current = settings()
        if (!current.enabled || !current.controlPlaybackQueue || !hostActive()) return@submit
        try {
            check(canRead()) { "需要曲库读取权限" }
            val host = binding.getOrThrow()
            val state = host.state()
            val queue = if (lastState === state) snapshot else host.snapshot(state, host.read(state))
            check(queue?.entries?.any { it.id == id } == true) { "播放队列已变化" }
            host.selection.play(id) { error ->
                submit {
                    if (error != null) playFailed(error)
                    schedule(0)
                }
            }
        } catch (error: Exception) {
            playFailed(cause(error))
            schedule(0)
        }
    }

    private fun playFailed(error: Throwable) = report(IllegalStateException("无法播放所选曲目，请检查 SPW 队列", error))

    private fun canRead() = WorkshopApi.manager.isPermissionGranted(PluginPermission.LIBRARY_READ)

    fun refresh() = submit { schedule(0) }

    fun cycle() = submit {
        if (!hostActive()) return@submit
        try {
            binding.getOrThrow().cycle()
            // The host applies queue commands asynchronously. Publish its acknowledgement on a later read.
            schedule(150)
        } catch (error: Exception) {
            failed(error)
            report(IllegalStateException("当前 SPW 的播放模式切换不可用", cause(error)))
        }
    }

    private fun submit(action: () -> Unit) {
        if (closed) return
        try { worker.execute { if (!closed) action() } }
        catch (error: RejectedExecutionException) { if (!closed) throw error }
    }

    private fun schedule(delay: Long) {
        pending?.cancel(false)
        if (!closed) pending = worker.schedule(::sample, delay, TimeUnit.MILLISECONDS)
    }

    private fun sample() {
        if (closed) return
        val current = settings()
        val showQueue = current.enabled && current.controlPlaybackQueue && visible
        if (!showQueue) clearEntries()
        if (!current.enabled) {
            changed(null)
            return
        }
        try {
            if (hostActive()) {
                val host = binding.getOrThrow()
                val state = host.state()
                val mode = host.read(state)
                changed(mode)
                if (showQueue) readEntries(host, state, mode)
            } else {
                changed(null)
                if (showQueue) clearEntries("外部音源未提供播放队列")
            }
        } catch (error: Exception) {
            if (showQueue) clearEntries("当前 SPW 不支持播放队列")
            failed(error)
        }
        if (!closed) schedule(current.performance.playbackQueueIntervalMs)
    }

    // Share the mode sampler's performance budget. SPW publishes immutable queue states.
    private fun readEntries(host: Binding, state: Any, mode: PlaybackMode) {
        try {
            if (!canRead()) clearEntries("请授予曲库读取权限")
            else if (state !== lastState) {
                snapshot = host.snapshot(state, mode)
                lastState = state
            }
        } catch (error: Exception) {
            clearEntries("当前 SPW 不支持播放队列")
            if (!queueFailureLogged) {
                queueFailureLogged = true
                IslandLog.failure("host", "queue.unavailable", cause(error))
            }
        }
    }

    private fun clearEntries(message: String? = null) {
        lastState = null
        if (message == null) snapshot = null
        else if (snapshot?.message != message) snapshot = PlaybackQueue(message = message)
    }

    private fun failed(error: Exception) {
        changed(null)
        if (!failureLogged) {
            failureLogged = true
            IslandLog.failure("host", "playback_mode.unavailable", cause(error))
        }
    }

    private fun cause(error: Exception): Throwable =
        if (error is InvocationTargetException) error.targetException else error

    override fun close() {
        closed = true
        worker.shutdownNow()
        clearEntries()
        changed(null)
    }
}
