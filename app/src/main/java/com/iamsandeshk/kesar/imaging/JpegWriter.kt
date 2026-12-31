package com.iamsandeshk.kesar.imaging

import java.io.Closeable
import java.io.OutputStream
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Streaming baseline JPEG writer at quality 100: every quantiser step is 1 and colour is not
 * subsampled (4:4:4). Android's own encoder needs the whole picture in memory; this needs 8 rows.
 */
class JpegWriter(
    private val out: OutputStream,
    private val width: Int,
    private val height: Int,
    icc: ByteArray? = null,
    exif: ByteArray? = null,
) : Closeable {
    private val rows = Array(8) { ShortArray(width * 3) }
    private var filled = 0
    private var total = 0
    private val dc = IntArray(3)
    private val block = FloatArray(64)
    private val tmp = FloatArray(64)
    private val zz = IntArray(64)
    private val buf = ByteArray(1 shl 16)
    private var n = 0
    private var bits = 0
    private var nbits = 0

    init {
        require(width <= 65535 && height <= 65535) { "too large for JPEG" }
        out.write(byteArrayOf(0xFF.toByte(), 0xD8.toByte()))
        if (exif != null && exif.size + 8 < 65535) {
            seg(0xE1, "Exif".toByteArray() + byteArrayOf(0, 0) + exif)
        } else {
            seg(0xE0, "JFIF".toByteArray() + byteArrayOf(0, 1, 1, 0, 0, 1, 0, 1, 0, 0))
        }
        if (icc != null) {
            val parts = icc.toList().chunked(65000)
            parts.forEachIndexed { i, p -> seg(0xE2, "ICC_PROFILE".toByteArray() + byteArrayOf(0, (i + 1).toByte(), parts.size.toByte()) + p.toByteArray()) }
        }
        seg(0xDB, ByteArray(65) { if (it == 0) 0 else 1 })
        seg(0xC0, byteArrayOf(8, (height shr 8).toByte(), height.toByte(), (width shr 8).toByte(), width.toByte(), 3,
            1, 0x11, 0, 2, 0x11, 0, 3, 0x11, 0))
        seg(0xC4, byteArrayOf(0) + DC_BITS + DC_VALS)
        seg(0xC4, byteArrayOf(0x10) + AC_BITS + AC_VALS)
        seg(0xDA, byteArrayOf(3, 1, 0, 2, 0, 3, 0, 0, 63, 0))
    }

    private fun seg(marker: Int, d: ByteArray) {
        val l = d.size + 2
        out.write(byteArrayOf(0xFF.toByte(), marker.toByte(), (l shr 8).toByte(), l.toByte())); out.write(d)
    }

    fun writeRow(rgb: ShortArray, offset: Int = 0) {
        System.arraycopy(rgb, offset, rows[filled], 0, width * 3)
        total++
        if (++filled == 8) { encodeRows(); filled = 0 }
    }

    private fun encodeRows() {
        var bx = 0
        while (bx < width) {
            for (c in 0..2) {
                for (y in 0..7) for (x in 0..7) {
                    val i = minOf(bx + x, width - 1) * 3
                    val r = (rows[y][i].toInt() and 0xFFFF) / 257f
                    val g = (rows[y][i + 1].toInt() and 0xFFFF) / 257f
                    val b = (rows[y][i + 2].toInt() and 0xFFFF) / 257f
                    block[y * 8 + x] = when (c) {
                        0 -> 0.299f * r + 0.587f * g + 0.114f * b - 128f
                        1 -> -0.168736f * r - 0.331264f * g + 0.5f * b
                        else -> 0.5f * r - 0.418688f * g - 0.081312f * b
                    }
                }
                encodeBlock(c)
            }
            bx += 8
        }
    }

    private fun encodeBlock(c: Int) {
        for (y in 0..7) for (u in 0..7) {
            var s = 0f
            for (x in 0..7) s += block[y * 8 + x] * COS[u * 8 + x]
            tmp[y * 8 + u] = s
        }
        for (u in 0..7) for (v in 0..7) {
            var s = 0f
            for (y in 0..7) s += tmp[y * 8 + u] * COS[v * 8 + y]
            zz[ZIG[v * 8 + u]] = s.roundToInt().coerceIn(-1023, 1023)
        }
        val d = zz[0] - dc[c]; dc[c] = zz[0]
        var size = 32 - Integer.numberOfLeadingZeros(kotlin.math.abs(d))
        put(DC_CODE[size], DC_LEN[size]); if (size > 0) put(if (d < 0) d - 1 + (1 shl size) else d, size)
        var run = 0
        for (k in 1..63) {
            val v = zz[k]
            if (v == 0) { run++; continue }
            while (run > 15) { put(AC_CODE[0xF0], AC_LEN[0xF0]); run -= 16 }
            size = 32 - Integer.numberOfLeadingZeros(kotlin.math.abs(v))
            val s = (run shl 4) or size
            put(AC_CODE[s], AC_LEN[s]); put(if (v < 0) v - 1 + (1 shl size) else v, size)
            run = 0
        }
        if (run > 0) put(AC_CODE[0], AC_LEN[0])
    }

    private fun put(v: Int, l: Int) {
        bits = (bits shl l) or (v and ((1 shl l) - 1)); nbits += l
        while (nbits >= 8) {
            val b = (bits ushr (nbits - 8)) and 255
            byte(b); if (b == 255) byte(0)
            nbits -= 8
        }
        bits = bits and ((1 shl nbits) - 1)
    }

    private fun byte(b: Int) {
        buf[n++] = b.toByte()
        if (n == buf.size) { out.write(buf); n = 0 }
    }

    override fun close() {
        check(total == height) { "expected $height rows, got $total" }
        if (filled > 0) {
            for (y in filled..7) rows[filled - 1].copyInto(rows[y])
            encodeRows()
        }
        if (nbits > 0) put(0x7F, 8 - nbits)
        out.write(buf, 0, n)
        out.write(byteArrayOf(0xFF.toByte(), 0xD9.toByte()))
        out.flush()
    }

    private companion object {
        val COS = FloatArray(64) { i ->
            val u = i / 8; val x = i % 8
            ((if (u == 0) sqrt(0.125) else 0.5) * cos((2 * x + 1) * u * PI / 16)).toFloat()
        }
        /** Zig-zag index of each coefficient. */
        val ZIG = IntArray(64).also { z ->
            var i = 0
            for (s in 0..14) for (k in 0..s) {
                val (r, c) = if (s % 2 == 0) (s - k) to k else k to (s - k)
                if (r < 8 && c < 8) z[r * 8 + c] = i++
            }
        }
        val DC_BITS = byteArrayOf(0, 1, 5, 1, 1, 1, 1, 1, 1, 0, 0, 0, 0, 0, 0, 0)
        val DC_VALS = ByteArray(12) { it.toByte() }
        val AC_BITS = byteArrayOf(0, 2, 1, 3, 3, 2, 4, 3, 5, 5, 4, 4, 0, 0, 1, 0x7d)
        val AC_VALS = ("01020300041105122131410613516107227114328191a1082342b1c11552d1f02433627282090a161718191a25262728292a3435363738393a" +
            "434445464748494a535455565758595a636465666768696a737475767778797a838485868788898a92939495969798999aa2a3a4a5a6a7a8a9aa" +
            "b2b3b4b5b6b7b8b9bac2c3c4c5c6c7c8c9cad2d3d4d5d6d7d8d9dae1e2e3e4e5e6e7e8e9eaf1f2f3f4f5f6f7f8f9fa")
            .chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        val DC_CODE = IntArray(256); val DC_LEN = IntArray(256)
        val AC_CODE = IntArray(256); val AC_LEN = IntArray(256)

        init { table(DC_BITS, DC_VALS, DC_CODE, DC_LEN); table(AC_BITS, AC_VALS, AC_CODE, AC_LEN) }

        fun table(bits: ByteArray, vals: ByteArray, code: IntArray, len: IntArray) {
            var c = 0; var k = 0
            for (l in 1..16) {
                repeat(bits[l - 1].toInt() and 255) { val v = vals[k++].toInt() and 255; code[v] = c++; len[v] = l }
                c = c shl 1
            }
        }
    }
}
