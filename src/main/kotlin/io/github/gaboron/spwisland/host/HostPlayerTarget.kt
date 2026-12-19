// SPDX-License-Identifier: GPL-3.0-only
// Structural discovery adapted from GaBoron/SPW-Lyrics (MIT), Copyright (c) 2026 GaBoron.
// The original license is retained in licenses/SPW-Lyrics-MIT.txt.
package io.github.gaboron.spwisland.host

import java.io.IOException
import java.lang.classfile.Attributes
import java.lang.classfile.ClassFile
import java.lang.classfile.constantpool.StringEntry
import java.lang.classfile.instruction.ConstantInstruction
import java.lang.classfile.instruction.InvokeInstruction
import java.lang.reflect.AccessFlag
import java.net.JarURLConnection
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CancellationException
import java.util.jar.JarFile

/** Resolve the host's surface and player sheet without loading or executing its classes. */
@JvmRecord
data class HostPlayerTarget(val composition: Member, val caller: String, val sheetLocal: Member, val expanded: Member) {
    @JvmRecord
    data class Member(val owner: String, val name: String, val descriptor: String)
    private data class Body(val member: Member, val calls: List<Member>, val trace: String?)

    companion object {
        private const val COMPOSER = "Landroidx/compose/runtime/Composer;"
        private const val SURFACE = "com.xuncorp.voxzen.ui.main.surface.MainSurface"
        private const val CONTENT_TRACE = "${SURFACE}Content ("
        private const val ROOT_TRACE = "$SURFACE ("
        private const val SHEET = "com/xuncorp/voxzen/ui/component/PlayerSheetState"
        private const val LOCAL = "()Landroidx/compose/runtime/ProvidableCompositionLocal;"
        private const val SHEET_LOCAL = "()Landroidx/compose/runtime/ProvidableCompositionLocal<L$SHEET;>;"

        @JvmStatic
        @Throws(Exception::class)
        fun discover(host: Class<*>): HostPlayerTarget {
            val location = host.protectionDomain.codeSource?.location
            if (location?.protocol == "file") return discover(Path.of(location.toURI()))
            val resource = host.getResource("/${host.name.replace('.', '/')}.class")
            if (resource?.protocol == "jar") {
                val archive = (resource.openConnection() as JarURLConnection).jarFileURL
                if (archive.protocol == "file") return discover(Path.of(archive.toURI()))
            }
            throw IOException("Host code source is unavailable")
        }

        @JvmStatic
        @Throws(IOException::class)
        fun discover(archive: Path): HostPlayerTarget {
            val scan = Scan()
            if (Files.isDirectory(archive)) {
                Files.walk(archive).use { files ->
                    files.filter { it.toString().endsWith(".class") }.forEach { scan.parse(Files.readAllBytes(it)) }
                }
            } else {
                JarFile(archive.toFile()).use { jar ->
                    for (entry in jar.entries()) {
                        if (entry.name.endsWith(".class")) scan.parse(jar.getInputStream(entry).use { it.readAllBytes() })
                    }
                }
            }
            return scan.resolve()
        }
    }

    private class Scan {
        private val classFile = ClassFile.of()
        private val bodies = mutableListOf<Body>()
        private val sheetLocals = mutableListOf<Member>()

        fun parse(bytes: ByteArray) {
            if (Thread.currentThread().isInterrupted) throw CancellationException()
            val pool = String(bytes, Charsets.ISO_8859_1)
            if (COMPOSER !in pool && SHEET_LOCAL !in pool) return
            val type = classFile.parse(bytes)
            val owner = type.thisClass().asInternalName()
            for (method in type.methods()) {
                val code = method.code().orElse(null) ?: continue
                val descriptor = method.methodType().stringValue()
                if (descriptor == LOCAL && method.flags().has(AccessFlag.STATIC) &&
                    method.findAttribute(Attributes.signature()).orElse(null)?.signature()?.stringValue() == SHEET_LOCAL) {
                    sheetLocals += Member(owner, method.methodName().stringValue(), descriptor)
                }
                if (COMPOSER !in descriptor) continue
                val calls = mutableListOf<Member>()
                var trace: String? = null
                for (instruction in code) {
                    when (instruction) {
                        is InvokeInstruction -> calls += Member(instruction.owner().asInternalName(),
                            instruction.name().stringValue(), instruction.type().stringValue())
                        is ConstantInstruction.LoadConstantInstruction -> {
                            val text = (instruction.constantEntry() as? StringEntry)?.stringValue() ?: continue
                            if (text.startsWith(ROOT_TRACE)) trace = ROOT_TRACE
                            if (text.startsWith(CONTENT_TRACE)) trace = CONTENT_TRACE
                        }
                        else -> Unit
                    }
                }
                bodies += Body(Member(owner, method.methodName().stringValue(), descriptor), calls, trace)
            }
        }

        fun resolve(): HostPlayerTarget {
            val surface = bodies.filter { it.trace == ROOT_TRACE && it.member.descriptor.endsWith("${COMPOSER}I)V") }
                .unique("main surface").member
            val content = bodies.filter { it.trace == CONTENT_TRACE && it.member.owner == surface.owner }
                .unique("main surface content")
            val local = sheetLocals.filter { it in content.calls }.unique("player sheet local")
            val expanded = content.calls.filter { it.owner == SHEET && it.descriptor == "()Z" }
                .distinct().unique("expanded player")
            val caller = bodies.filter { it.member.owner != surface.owner }
                .flatMap { body -> body.calls.filter { it == surface }.map { body.member.owner } }
                .unique("main surface call site")
            return HostPlayerTarget(surface, caller, local, expanded)
        }

        private fun <T> List<T>.unique(role: String): T =
            singleOrNull() ?: throw IOException("$role: expected one match, found $size")
    }
}
