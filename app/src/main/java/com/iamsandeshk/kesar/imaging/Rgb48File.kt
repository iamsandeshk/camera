package com.iamsandeshk.kesar.imaging

import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteOrder
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel

/** A full-size 16-bit RGB picture kept on disk and memory-mapped, so size is not limited by app memory. */
class Rgb48File(val file: File, val width: Int, val height: Int, create: Boolean) : Closeable {
    private val raf = RandomAccessFile(file, if (create) "rw" else "r")
    private val rowBytes = width * 6L
    private val rowsPerMap = maxOf(1, (MAP_LIMIT / rowBytes).toInt())
    private val maps: List<MappedByteBuffer>

    init {
        val total = rowBytes * height
        if (create) raf.setLength(total)
        check(raf.length() >= total) { "picture file is shorter than expected" }
        maps = (0 until height step rowsPerMap).map { y ->
            val rows = minOf(rowsPerMap, height - y)
            raf.channel.map(
                if (create) FileChannel.MapMode.READ_WRITE else FileChannel.MapMode.READ_ONLY,
                y * rowBytes, rows * rowBytes,
            ).also { it.order(ByteOrder.nativeOrder()) }
        }
    }

    /** Copies w pixels of row y, starting at x, into out as RGB shorts. Safe to call from several threads. */
    fun readRow(y: Int, x: Int, w: Int, out: ShortArray, offset: Int = 0) {
        val b = maps[y / rowsPerMap].duplicate().order(ByteOrder.nativeOrder())
        b.position(((y % rowsPerMap) * rowBytes + x * 6L).toInt())
        b.asShortBuffer().get(out, offset, w * 3)
    }

    fun writeRow(y: Int, row: ShortArray) {
        val b = maps[y / rowsPerMap].duplicate().order(ByteOrder.nativeOrder())
        b.position(((y % rowsPerMap) * rowBytes).toInt())
        b.asShortBuffer().put(row, 0, width * 3)
    }

    override fun close() = raf.close()

    private companion object { const val MAP_LIMIT = 512L * 1024 * 1024 }
}
