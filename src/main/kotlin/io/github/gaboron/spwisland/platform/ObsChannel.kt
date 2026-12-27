// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.platform

import com.sun.jna.platform.win32.Kernel32
import com.sun.jna.platform.win32.WinBase
import com.sun.jna.platform.win32.WinNT
import java.lang.invoke.MethodHandles
import java.nio.ByteBuffer
import java.nio.ByteOrder
import io.github.gaboron.spwisland.core.IslandSettings

/** Local session only. OBS owns the reader heartbeat, the renderer owns all other fields.
 * Odd sequence means a write is in progress. Readers discard torn copies without blocking either process.
 */
internal class ObsChannel(name: String = "Local\\SPWIslandCanvas1") : AutoCloseable {
    private val kernel = Kernel32.INSTANCE
    private val mapping = checkNotNull(kernel.CreateFileMapping(WinBase.INVALID_HANDLE_VALUE, null,
        WinNT.PAGE_READWRITE, 0, CAPACITY, name))
    private val view = kernel.MapViewOfFile(mapping, WinNT.FILE_MAP_WRITE, 0, 0, CAPACITY)
        ?: run {
            kernel.CloseHandle(mapping)
            error("无法映射 OBS 画布")
        }
    private val bytes = view.getByteBuffer(0, CAPACITY.toLong()).order(ByteOrder.LITTLE_ENDIAN)
    var publishedBytes = 0L
        private set
    var fullPublishes = 0L
        private set
    var foregroundOnlyPublishes = 0L
        private set

    fun connected(): Boolean {
        val reader = ints.getVolatile(bytes, 0) as Int
        return reader != 0 && kernel.GetTickCount() - reader in 0..1500
    }

    fun publish(width: Int, height: Int, material: Int, pixels: ByteBuffer, settings: IslandSettings) {
        require(width in 1..MAX_WIDTH && height in 1..MAX_HEIGHT && material in 0..2)
        require(pixels.remaining() == width * height * 4 * if (material == 0) 1 else 2)
        val odd = (bytes.getInt(4) + 1) or 1
        ints.setVolatile(bytes, 4, odd)
        bytes.putInt(12, width).putInt(16, height).putInt(20, material)
        bytes.putInt(24, settings.obsX).putInt(28, settings.obsY)
        bytes.putInt(32, settings.obsWidth).putInt(36, settings.obsHeight)
        bytes.putInt(40, settings.obsScale)
        bytes.put(HEADER, pixels, pixels.position(), pixels.remaining())
        publishedBytes += pixels.remaining()
        fullPublishes++
        pulse()
        ints.setVolatile(bytes, 4, odd + 1)
    }

    fun pulse() = ints.setVolatile(bytes, 8, kernel.GetTickCount())

    override fun close() {
        ints.setVolatile(bytes, 8, 0)
        kernel.UnmapViewOfFile(view)
        kernel.CloseHandle(mapping)
    }

    companion object {
        const val MAX_WIDTH = 3600
        const val MAX_HEIGHT = 1024
        private const val HEADER = 64
        private const val CAPACITY = HEADER + MAX_WIDTH * MAX_HEIGHT * 8
        private val ints = MethodHandles.byteBufferViewVarHandle(IntArray::class.java, ByteOrder.LITTLE_ENDIAN)
    }
}
