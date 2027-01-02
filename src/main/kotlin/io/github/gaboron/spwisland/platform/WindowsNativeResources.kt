// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.platform

import java.nio.file.Files
import java.nio.file.Path
import io.github.gaboron.spwisland.diagnostics.IslandLog

/** Loaded DLLs and running helpers must not pin files in the replaceable plugin directory. */
internal object WindowsNativeResources {
    private val directory by lazy {
        cleanupStaleDirectories()
        Files.createTempDirectory("spw-island-${ProcessHandle.current().pid()}-")
    }
    private val extracted = mutableMapOf<String, Path>()

    private fun cleanupStaleDirectories() {
        val tempRoot = runCatching { Path.of(System.getProperty("java.io.tmpdir")) }.getOrNull() ?: return
        val currentPid = ProcessHandle.current().pid()
        runCatching {
            Files.list(tempRoot).use { entries ->
                entries.forEach { entry ->
                    val name = entry.fileName?.toString() ?: return@forEach
                    if (!name.startsWith("spw-island-") || !Files.isDirectory(entry) || Files.isSymbolicLink(entry)) return@forEach
                    val pid = name.removePrefix("spw-island-").substringBefore('-').toLongOrNull() ?: return@forEach
                    if (pid == currentPid || ProcessHandle.of(pid).isPresent) return@forEach
                    runCatching {
                        Files.walk(entry).use { walk ->
                            walk.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) }
                        }
                    }
                }
            }
        }
    }

    @Synchronized fun extract(resource: String): Path = extracted.getOrPut(resource) {
        val target = directory.resolve(resource.substringAfterLast('/'))
        check(!Files.exists(target)) { "原生资源文件名重复：$resource" }
        WindowsNativeResources::class.java.getResourceAsStream(resource).use { input ->
            checkNotNull(input) { "插件中缺少原生资源：$resource" }
            Files.copy(input, target)
        }
        IslandLog.event("native", "resource.extracted", mapOf("resource" to resource.substringAfterLast('/')))
        target
    }

    fun skikoDirectory(): Path {
        val library = extract("/native/skiko/skiko-windows-x64.dll")
        extract("/native/skiko/icudtl.dat")
        return library.parent
    }
}
