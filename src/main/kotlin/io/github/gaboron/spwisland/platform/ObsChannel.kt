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
    @Volatile private var closed = false
    private var lastMaskToken: Any? = null
    private var lastWidth = 0
    private var lastHeight = 0
    private var lastMaterial = 0
    private var lastSequence = 0
    var publishedBytes = 0L
        private set
    var fullPublishes = 0L
        private set
    var foregroundOnlyPublishes = 0L
        private set

    fun connected(): Boolean {
        if (closed) return false
        val reader = ints.getVolatile(bytes, 0) as Int
        return reader != 0 && kernel.GetTickCount() - reader in 0..1500
    }

    fun publish(width: Int, height: Int, material: Int, pixels: ByteBuffer, settings: IslandSettings,
                maskToken: Any? = null) {
        if (closed) return
        require(width in 1..MAX_WIDTH && height in 1..MAX_HEIGHT && material in 0..2)
        val planeBytes = width * height * 4
        require(pixels.remaining() == planeBytes * if (material == 0) 1 else 2)
        val currentSequence = bytes.getInt(4)
        val reuseMask = material != 0 &&
            maskToken != null &&
            maskToken === lastMaskToken &&
            width == lastWidth &&
            height == lastHeight &&
            material == lastMaterial &&
            currentSequence == lastSequence &&
            (currentSequence and 1) == 0
        clearLastMask()
        val odd = (currentSequence + 1) or 1
        ints.setVolatile(bytes, 4, odd)
        bytes.putInt(12, width).putInt(16, height).putInt(20, material)
        bytes.putInt(24, settings.obsX).putInt(28, settings.obsY)
        bytes.putInt(32, settings.obsWidth).putInt(36, settings.obsHeight)
        bytes.putInt(40, settings.obsScale)
        val writeLength = if (reuseMask) planeBytes else pixels.remaining()
        bytes.put(HEADER, pixels, pixels.position(), writeLength)
        publishedBytes += writeLength
        if (reuseMask) foregroundOnlyPublishes++ else fullPublishes++
        pulse()
        val even = odd + 1
        ints.setVolatile(bytes, 4, even)
        if (material != 0 && maskToken != null) {
            lastMaskToken = maskToken
            lastWidth = width
            lastHeight = height
            lastMaterial = material
            lastSequence = even
        }
    }

    private fun clearLastMask() {
        lastMaskToken = null
        lastWidth = 0
        lastHeight = 0
        lastMaterial = 0
        lastSequence = 0
    }

    fun pulse() {
        if (!closed) ints.setVolatile(bytes, 8, kernel.GetTickCount())
    }

    override fun close() {
        if (closed) return
        closed = true
        clearLastMask()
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
