// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.host

import io.github.gaboron.spwisland.core.PlaybackQueue
import java.lang.classfile.ClassFile
import java.lang.classfile.Opcode
import java.lang.classfile.instruction.FieldInstruction
import java.lang.classfile.instruction.InvokeInstruction
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.lang.reflect.ParameterizedType

/** Resolve SPW's renamed queue and media getters once, without loading a Compose player page. */
internal class HostQueueEntries(state: Class<*>, mode: Class<*>) {
    private val loader = state.classLoader
    private val getters = queueGetters(state, mode)
    private val original = getters[1]
    private val index = getters[2]
    private val shuffled = getters[3]
    private val entry = ((original.genericReturnType as ParameterizedType).actualTypeArguments.single()
        as ParameterizedType).rawType as Class<*>
    private val media = entry.methods.single { it.parameterCount == 0 && it.returnType == Any::class.java }
    // The host identifies occurrences by both item and queue slot. Use its own key function.
    private val key = loader.loadClass("com.xuncorp.voxzen.service.PlaybackCommand\$MoveBefore")
        .declaredMethods.single {
            Modifier.isStatic(it.modifiers) && it.parameterTypes.singleOrNull() == entry &&
                it.returnType == String::class.java
        }.also { check(it.trySetAccessible()) }
    private val mediaType = loader.loadClass("com.xuncorp.pisces.PiscesMediaItem")
    private val formatters = methods(loader.loadClass("com.xuncorp.voxzen.util.PiscesUtilKt"))
    private val title = mediaGetter("getUiTitle")
    private val artist = mediaGetter("getUiArtist")

    fun read(state: Any, shuffle: Boolean): PlaybackQueue {
        val ordered = original.invoke(state) as List<*>
        val current = ordered.getOrNull(index.invoke(state) as Int)?.let(::id)
        val actual = if (shuffle) shuffled.invoke(state) as List<*> else ordered
        val entries = actual.map { item ->
            val track = media.invoke(item)
            PlaybackQueue.Entry(id(item), (title.invoke(track) as? String).orEmpty(),
                (artist.invoke(track) as? String).orEmpty())
        }
        return PlaybackQueue(entries, entries.indexOfFirst { it.id == current })
    }

    private fun id(item: Any?) = key.invoke(null, item) as String

    private fun mediaGetter(format: String): Method {
        val getter = formatters.single { it.methodName().equalsString(format) }
            .code().orElseThrow().elementList().filterIsInstance<InvokeInstruction>()
            .filter { it.owner().asInternalName() == mediaType.name.replace('.', '/') &&
                it.type().equalsString("()Ljava/lang/String;") }
            .map { it.name().stringValue() }.distinct().single()
        return mediaType.getMethod(getter)
    }

    // SPW constructs snapshots in mode, original list/index, shuffled list/index, flag order.
    // Match public getters by their field access, never by reflection enumeration order.
    private fun queueGetters(type: Class<*>, mode: Class<*>): List<Method> {
        val members = methods(type)
        val constructor = "(${mode.descriptorString()}Ljava/util/List;ILjava/util/List;IZ)V"
        val fields = members.single { it.methodName().equalsString("<init>") &&
            it.methodType().equalsString(constructor) }.code().orElseThrow().elementList()
            .filterIsInstance<FieldInstruction>().filter { it.opcode() == Opcode.PUTFIELD }
        check(fields.size == 6)
        val readers = members.filter { it.methodType().stringValue().startsWith("()") &&
            !it.methodName().equalsString("hashCode") && !it.methodName().equalsString("toString") }
        return fields.map { field ->
            val getter = readers.single { method ->
                method.code().orElseThrow().elementList().filterIsInstance<FieldInstruction>()
                    .singleOrNull()?.let { it.opcode() == Opcode.GETFIELD && it.field() == field.field() } == true
            }
            type.getMethod(getter.methodName().stringValue())
        }
    }

    private fun methods(type: Class<*>) = checkNotNull(type.getResourceAsStream(
        "/${type.name.replace('.', '/')}.class")).use { ClassFile.of().parse(it.readBytes()).methods() }
}
