// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.host

import io.github.gaboron.spwhooks.queue.HostQueueSelection

import java.net.URLClassLoader
import kotlin.coroutines.Continuation
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.coroutines.suspendCoroutine

/** Emulate the host's suspend signature with its own copy of the Kotlin runtime. */
internal class QueueControllerFixture {
    private lateinit var waiting: Continuation<Unit>

    @JvmName("selectQueueEntry\$Voxzen_composeApp")
    suspend fun select(id: String) {
        if (id == "immediate") return
        check(id == "delayed")
        suspendCoroutine<Unit> { waiting = it }
    }

    fun finish(failure: Throwable?) {
        if (failure == null) waiting.resume(Unit) else waiting.resumeWithException(failure)
    }
}

internal fun checkQueueSelection() {
    val test = QueueControllerFixture::class.java
    val paths = arrayOf(test.protectionDomain.codeSource.location, Unit::class.java.protectionDomain.codeSource.location)
    URLClassLoader(paths, ClassLoader.getPlatformClassLoader()).use { loader ->
        val type = loader.loadClass(test.name)
        val controller = type.getConstructor().newInstance()
        val finish = type.getMethod("finish", Throwable::class.java)
        val selection = HostQueueSelection(controller)
        val results = mutableListOf<Throwable?>()
        selection.play("immediate") { results.add(it) }
        selection.play("delayed") { results.add(it) }
        check(results == listOf(null))
        finish.invoke(controller, null as Throwable?)
        val rejected = IllegalStateException("Entry removed")
        selection.play("delayed") { results.add(it) }
        finish.invoke(controller, rejected)
        check(results == listOf(null, null, rejected))
    }
    println("Playback queue selection across isolated Kotlin runtimes passed")
}
