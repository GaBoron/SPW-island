// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.host

import io.github.gaboron.spwisland.diagnostics.IslandLog
import io.github.gaboron.spwisland.platform.WindowsEngine
import java.nio.file.Path

/** SPW notifications and directory changes share one native wait and one reload thread. */
internal class IslandConfigWatch(private val path: Path, private val refresh: () -> Boolean,
                                 private val report: (Throwable) -> Unit) : AutoCloseable {
    private external fun create(directory: String, file: String): Long
    private external fun await(handle: Long, complete: Boolean): Int
    private external fun signal(handle: Long, stop: Boolean)
    private external fun destroy(handle: Long)

    private var handle = 0L
    @Volatile private var closed = false
    private val worker = IslandLog.thread("SPW Island settings sync") { watch() }

    @Synchronized fun start() {
        if (!closed) worker.start()
    }

    @Synchronized fun request() {
        if (!closed && handle != 0L) signal(handle, false)
    }

    private fun watch() {
        try {
            WindowsEngine.ensureLoaded()
            val file = path.toAbsolutePath()
            val current = create(file.parent.toString(), file.fileName.toString())
            check(current != 0L) { "无法创建 Windows 配置监听器" }
            synchronized(this) { handle = current }
            // The first read also covers host hints received before the directory was armed.
            while (!closed) {
                val complete = runCatching(refresh).onFailure(report).getOrDefault(false)
                when (await(current, complete)) {
                    0 -> return
                    1 -> continue
                    else -> error("Windows 配置监听失败")
                }
            }
        } catch (error: Throwable) {
            if (!closed) report(error)
        } finally {
            val previous = synchronized(this) { handle.also { handle = 0L } }
            if (previous != 0L) destroy(previous)
        }
    }

    @Synchronized override fun close() {
        if (closed) return
        closed = true
        if (handle != 0L) signal(handle, true)
    }
}
