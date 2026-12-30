package com.iamsandeshk.kesar.imaging

import java.io.BufferedInputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.Inflater
import kotlin.math.abs

/** Streaming lossless PNG writer: 16-bit RGB, one row at a time, with colour profile and EXIF. */
class PngWriter(
    private val out: OutputStream,
    private val width: Int,
    private val height: Int,
    icc: ByteArray? = null,
    exif: ByteArray? = null,
    level: Int = 4,
) : Closeable {
    private val rowBytes = width * 6
    private var prev = ByteArray(rowBytes)
    private var cur = ByteArray(rowBytes)
    private val candidates = Array(3) { ByteArray(rowBytes + 1) }
    private val deflater = Deflater(level).apply { setStrategy(Deflater.FILTERED) }
    private val buf = ByteArray(1 shl 16)
    private var used = 0
    private var rows = 0

    init {
        out.write(SIGNATURE)
        chunk("IHDR", ByteArray(13).also {
            int(it, 0, width); int(it, 4, height)
            it[8] = 16; it[9] = 2
        })
        if (icc != null) {
            val d = Deflater(9); d.setInput(icc); d.finish()
            val z = ByteArray(icc.size + 256); var n = 0
            while (!d.finished()) n += d.deflate(z, n, z.size - n)
            d.end()
            chunk("iCCP", "ICC profile".toByteArray(Charsets.ISO_8859_1) + byteArrayOf(0, 0) + z.copyOf(n))
        } else {
            chunk("sRGB", byteArrayOf(0))
        }
        if (exif != null) chunk("eXIf", exif)
    }

    /** rgb holds width*3 unsigned 16-bit samples. */
    fun writeRow(rgb: ShortArray, offset: Int = 0) {
        check(rows < height) { "too many rows" }
        val c = cur
        for (i in 0 until width * 3) {
            val v = rgb[offset + i].toInt()
            c[2 * i] = (v shr 8).toByte(); c[2 * i + 1] = v.toByte()
        }
        // Pick the filter with the smallest residual: Sub, Up or Paeth.
        val (sub, up, paeth) = candidates
        sub[0] = 1; up[0] = 2; paeth[0] = 4
        var s1 = 0L; var s2 = 0L; var s4 = 0L
        val p = prev
        for (i in 0 until rowBytes) {
            val x = c[i].toInt() and 255
            val a = if (i >= 6) c[i - 6].toInt() and 255 else 0
            val b = p[i].toInt() and 255
            val q = if (i >= 6) p[i - 6].toInt() and 255 else 0
            val r1 = (x - a).toByte(); val r2 = (x - b).toByte(); val r4 = (x - predict(a, b, q)).toByte()
            sub[i + 1] = r1; up[i + 1] = r2; paeth[i + 1] = r4
            s1 += abs(r1.toInt()); s2 += abs(r2.toInt()); s4 += abs(r4.toInt())
        }
        deflater.setInput(if (s4 <= s1 && s4 <= s2) paeth else if (s2 <= s1) up else sub)
        while (!deflater.needsInput()) pump()
        cur = p; prev = c
        rows++
    }

    private fun pump() {
        val n = deflater.deflate(buf, used, buf.size - used)
        used += n
        if (used == buf.size) flushData()
    }

    private fun flushData() {
        if (used > 0) { chunk("IDAT", buf, used); used = 0 }
    }

    /** Finishes the file. The stream itself is left open for the caller. */
    override fun close() {
        check(rows == height) { "expected $height rows, got $rows" }
        deflater.finish()
        while (!deflater.finished()) pump()
        deflater.end()
        flushData()
        chunk("IEND", ByteArray(0))
        out.flush()
    }

    private fun chunk(type: String, data: ByteArray, n: Int = data.size) {
        val head = ByteArray(8)
        int(head, 0, n)
        type.toByteArray(Charsets.US_ASCII).copyInto(head, 4)
        out.write(head); out.write(data, 0, n)
        val crc = CRC32().apply { update(head, 4, 4); update(data, 0, n) }.value.toInt()
        int(head, 0, crc)
        out.write(head, 0, 4)
    }

    companion object {
        val SIGNATURE = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        private fun int(b: ByteArray, o: Int, v: Int) {
            b[o] = (v ushr 24).toByte(); b[o + 1] = (v ushr 16).toByte(); b[o + 2] = (v ushr 8).toByte(); b[o + 3] = v.toByte()
        }

        internal fun predict(a: Int, b: Int, c: Int): Int {
            val p = a + b - c
            val pa = abs(p - a); val pb = abs(p - b); val pc = abs(p - c)
            return if (pa <= pb && pa <= pc) a else if (pb <= pc) b else c
        }
    }
}

/** Streaming reader for the 16-bit RGB masters written above. Keeps all 16 bits. */
class PngReader(input: InputStream) : Closeable {
    private val data = DataInputStream(BufferedInputStream(input, 1 shl 16))
    private val inflater = Inflater()
    private var left = 0
    private val inBuf = ByteArray(1 shl 16)
    val width: Int
    val height: Int
    var icc: ByteArray? = null; private set
    var exif: ByteArray? = null; private set
    private var prev: ByteArray
    private var cur: ByteArray

    init {
        val sig = ByteArray(8); data.readFully(sig)
        require(sig.contentEquals(PngWriter.SIGNATURE)) { "not a PNG" }
        var w = 0; var h = 0
        while (true) {
            val n = data.readInt()
            val type = ByteArray(4).also { data.readFully(it) }.toString(Charsets.US_ASCII)
            if (type == "IDAT") { left = n; break }
            val d = ByteArray(n).also { data.readFully(it) }
            data.readInt()
            when (type) {
                "IHDR" -> {
                    val b = java.nio.ByteBuffer.wrap(d); w = b.int; h = b.int
                    require(d[8].toInt() == 16 && d[9].toInt() == 2 && d[12].toInt() == 0) { "not a 16-bit RGB master" }
                }
                "eXIf" -> exif = d
                "iCCP" -> {
                    val z = d.indexOf(0) + 2
                    icc = java.util.zip.InflaterInputStream(d.inputStream(z, d.size - z)).readBytes()
                }
            }
        }
        width = w; height = h
        prev = ByteArray(w * 6); cur = ByteArray(w * 6)
    }

    private fun fill(out: ByteArray, n: Int) {
        var o = 0
        while (o < n) {
            if (inflater.needsInput()) {
                while (left == 0) {
                    data.readInt()
                    left = data.readInt()
                    val t = ByteArray(4).also { data.readFully(it) }.toString(Charsets.US_ASCII)
                    if (t != "IDAT") throw EOFException("picture data ended early")
                }
                val k = data.read(inBuf, 0, minOf(left, inBuf.size))
                if (k < 0) throw EOFException()
                left -= k
                inflater.setInput(inBuf, 0, k)
            }
            o += inflater.inflate(out, o, n - o)
        }
    }

    private val tag = ByteArray(1)

    fun readRow(rgb: ShortArray) {
        fill(tag, 1)
        val c = cur; val p = prev
        fill(c, c.size)
        when (tag[0].toInt()) {
            0 -> Unit
            1 -> for (i in 6 until c.size) c[i] = (c[i] + c[i - 6]).toByte()
            2 -> for (i in c.indices) c[i] = (c[i] + p[i]).toByte()
            3 -> for (i in c.indices) {
                val a = if (i >= 6) c[i - 6].toInt() and 255 else 0
                c[i] = (c[i] + (a + (p[i].toInt() and 255)) / 2).toByte()
            }
            4 -> for (i in c.indices) {
                val a = if (i >= 6) c[i - 6].toInt() and 255 else 0
                val q = if (i >= 6) p[i - 6].toInt() and 255 else 0
                c[i] = (c[i] + PngWriter.predict(a, p[i].toInt() and 255, q)).toByte()
            }
            else -> error("bad PNG filter")
        }
        for (i in 0 until width * 3) rgb[i] = (((c[2 * i].toInt() and 255) shl 8) or (c[2 * i + 1].toInt() and 255)).toShort()
        cur = p; prev = c
    }

    override fun close() { inflater.end(); data.close() }
}
