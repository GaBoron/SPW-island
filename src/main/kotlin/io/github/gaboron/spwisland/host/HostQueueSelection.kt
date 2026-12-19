// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.host

import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy

/** SPW and the plugin can load different copies of Kotlin. Keep the suspend call entirely
 * in the controller's class loader, passing only strings and exceptions across the boundary. */
internal class HostQueueSelection(private val controller: Any) {
    private val loader = controller.javaClass.classLoader
    private val continuation = loader.loadClass("kotlin.coroutines.Continuation")
    private val context = loader.loadClass("kotlin.coroutines.EmptyCoroutineContext").getField("INSTANCE").get(null)
    private val unit = loader.loadClass("kotlin.Unit").getField("INSTANCE").get(null)
    private val checkResult = loader.loadClass("kotlin.ResultKt").getMethod("throwOnFailure", Any::class.java)
    private val select = controller.javaClass.getMethod("selectQueueEntry\$Voxzen_composeApp",
        String::class.java, continuation)

    fun play(id: String, completed: (Throwable?) -> Unit) {
        val callback = Proxy.newProxyInstance(loader, arrayOf(continuation)) { proxy, method, args ->
            when (method.name) {
                "getContext" -> context
                "resumeWith" -> {
                    val failure = try {
                        checkResult.invoke(null, args.single())
                        null
                    } catch (error: InvocationTargetException) { error.targetException }
                    completed(failure)
                    null
                }
                "equals" -> proxy === args.single()
                "hashCode" -> System.identityHashCode(proxy)
                "toString" -> "SPW Island queue selection"
                else -> throw UnsupportedOperationException(method.name)
            }
        }
        // A suspended command returns the coroutine marker and resumes the callback later.
        if (select.invoke(controller, id, callback) === unit) completed(null)
    }
}
