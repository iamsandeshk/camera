package com.iamsandeshk.kesar.imaging

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** EXIF (TIFF block) and ICC profile, copied byte for byte from a JPEG. */
class JpegMetadata(val exif: ByteArray?, val icc: ByteArray?) {
    companion object {
        fun read(file: File): JpegMetadata = RandomAccessFile(file, "r").use { f ->
            var exif: ByteArray? = null
            val icc = sortedMapOf<Int, ByteArray>()
            if (f.readUnsignedShort() != 0xFFD8) return@use JpegMetadata(null, null)
            while (f.filePointer < f.length() - 4) {
                if (f.readUnsignedByte() != 0xFF) break
                var m = f.readUnsignedByte()
                while (m == 0xFF) m = f.readUnsignedByte()
                if (m == 0xDA || m == 0xD9) break
                val d = ByteArray(f.readUnsignedShort() - 2).also { f.readFully(it) }
                if (m == 0xE1 && exif == null && d.starts("Exif\u0000\u0000")) exif = d.copyOfRange(6, d.size)
                if (m == 0xE2 && d.starts("ICC_PROFILE\u0000")) icc[d[12].toInt() and 255] = d.copyOfRange(14, d.size)
            }
            JpegMetadata(exif, if (icc.isEmpty()) null else icc.values.reduce { a, b -> a + b })
        }

        private fun ByteArray.starts(s: String) = size > s.length && s.indices.all { this[it] == s[it].code.toByte() }
    }
}

/** Minimal EXIF editing: enough to keep the camera's own tags while describing the new upright picture. */
object ExifBlock {
    private const val ORIENTATION = 0x0112
    private const val EXIF_IFD = 0x8769
    private const val PIXEL_X = 0xA002
    private const val PIXEL_Y = 0xA003

    /** Copy with orientation 1, the new size, and the stale embedded thumbnail unlinked. */
    fun forUpright(tiff: ByteArray, width: Int, height: Int): ByteArray {
        val out = tiff.copyOf()
        val b = ByteBuffer.wrap(out)
        b.order(if (out[0] == 'I'.code.toByte()) ByteOrder.LITTLE_ENDIAN else ByteOrder.BIG_ENDIAN)
        fun ifd(at: Int, visit: (tag: Int, entry: Int) -> Unit): Int {
            if (at <= 0 || at + 2 > out.size) return 0
            val n = b.getShort(at).toInt() and 0xFFFF
            if (at + 2 + n * 12 + 4 > out.size) return 0
            for (i in 0 until n) visit(b.getShort(at + 2 + i * 12).toInt() and 0xFFFF, at + 2 + i * 12)
            return at + 2 + n * 12
        }
        fun set(entry: Int, v: Int) = if (b.getShort(entry + 2).toInt() == 3) {
            b.putShort(entry + 8, v.toShort()); b.putShort(entry + 10, 0); Unit
        } else { b.putInt(entry + 8, v); Unit }
        var sub = 0
        val next = ifd(b.getInt(4)) { tag, e ->
            when (tag) {
                ORIENTATION -> set(e, 1)
                EXIF_IFD -> sub = b.getInt(e + 8)
                0x0100 -> set(e, width)
                0x0101 -> set(e, height)
            }
        }
        if (next > 0) b.putInt(next, 0)
        ifd(sub) { tag, e -> if (tag == PIXEL_X) set(e, width) else if (tag == PIXEL_Y) set(e, height) }
        return out
    }

    data class Shot(
        val width: Int, val height: Int, val make: String, val model: String, val dateTime: String,
        val iso: Int? = null, val exposureNs: Long? = null, val focalMm: Float? = null, val focal35: Int? = null,
        val aperture: Float? = null, val offset: String? = null, val description: String? = null,
    )

    /** Builds a fresh EXIF block for pictures merged from raw camera frames, which carry none of their own. */
    fun build(s: Shot): ByteArray {
        class Tag(val id: Int, val type: Int, val count: Int, val data: ByteArray)
        fun le(n: Int) = ByteBuffer.allocate(n).order(ByteOrder.LITTLE_ENDIAN)
        fun ascii(id: Int, v: String) = (v.toByteArray(Charsets.UTF_8) + 0).let { Tag(id, 2, it.size, it) }
        fun short(id: Int, v: Int) = Tag(id, 3, 1, le(4).putShort(v.toShort()).array())
        fun long(id: Int, v: Int) = Tag(id, 4, 1, le(4).putInt(v).array())
        fun ratio(id: Int, a: Int, b: Int) = Tag(id, 5, 1, le(8).putInt(a).putInt(b).array())
        val exif = buildList {
            s.exposureNs?.takeIf { it > 0 }?.let {
                add(if (it < 500_000_000) ratio(0x829A, 1, (1e9 / it).toInt().coerceAtLeast(1)) else ratio(0x829A, (it / 1_000_000).toInt(), 1000))
            }
            s.aperture?.let { add(ratio(0x829D, (it * 100).toInt(), 100)) }
            s.iso?.let { add(short(0x8827, it.coerceAtMost(65535))) }
            add(Tag(0x9000, 7, 4, "0232".toByteArray()))
            add(ascii(0x9003, s.dateTime)); add(ascii(0x9004, s.dateTime))
            s.offset?.let { add(ascii(0x9010, it)); add(ascii(0x9011, it)) }
            s.focalMm?.let { add(ratio(0x920A, (it * 100).toInt(), 100)) }
            add(short(0xA001, 1))
            add(long(PIXEL_X, s.width)); add(long(PIXEL_Y, s.height))
            s.focal35?.let { add(short(0xA405, it)) }
        }
        val main = buildList {
            s.description?.let { add(ascii(0x010E, it)) }
            add(ascii(0x010F, s.make)); add(ascii(0x0110, s.model))
            add(short(ORIENTATION, 1)); add(ascii(0x0131, "Kesar")); add(ascii(0x0132, s.dateTime))
            add(long(EXIF_IFD, 0))
        }
        fun size(t: List<Tag>) = 2 + t.size * 12 + 4 + t.sumOf { if (it.data.size > 4) it.data.size + (it.data.size and 1) else 0 }
        val b = le(8 + size(main) + size(exif))
        b.put("II".toByteArray()).putShort(42).putInt(8)
        val exifAt = 8 + size(main)
        fun put(at: Int, tags: List<Tag>) {
            var extra = at + 2 + tags.size * 12 + 4
            b.position(at); b.putShort(tags.size.toShort())
            tags.forEachIndexed { i, t ->
                b.position(at + 2 + i * 12)
                b.putShort(t.id.toShort()).putShort(t.type.toShort()).putInt(t.count)
                if (t.id == EXIF_IFD) b.putInt(exifAt)
                else if (t.data.size <= 4) b.put(t.data.copyOf(4))
                else {
                    b.putInt(extra); b.position(extra); b.put(t.data)
                    extra += t.data.size + (t.data.size and 1)
                }
            }
            b.position(at + 2 + tags.size * 12); b.putInt(0)
        }
        put(8, main); put(exifAt, exif)
        return b.array()
    }
}
