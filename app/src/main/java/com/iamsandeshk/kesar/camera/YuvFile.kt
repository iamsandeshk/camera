package com.iamsandeshk.kesar.camera

import android.graphics.BitmapFactory
import android.graphics.Rect
import androidx.camera.core.ImageProxy
import com.iamsandeshk.kesar.data.Frame
import com.iamsandeshk.kesar.imaging.YuvFrame
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

/** Uncompressed frames on disk: luma, then Cb/Cr pairs. */
object YuvFile {
    private fun <T> create(file: File, w: Int, h: Int, body: (ByteBuffer) -> T): T = RandomAccessFile(file, "rw").use { f ->
        f.setLength(w * h * 3L / 2)
        body(f.channel.map(FileChannel.MapMode.READ_WRITE, 0, w * h * 3L / 2))
    }

    fun write(image: ImageProxy, file: File): Frame {
        val w = image.width and 1.inv(); val h = image.height and 1.inv()
        create(file, w, h) { out ->
            val y = image.planes[0]; val row = ByteArray(w)
            val src = y.buffer.duplicate()
            for (r in 0 until h) { src.position(r * y.rowStride); src.get(row); out.put(row) }
            val u = image.planes[1]; val v = image.planes[2]; val s = u.pixelStride; val n = (w / 2 - 1) * s + 1
            val a = ByteArray(n); val b = ByteArray(n); val ub = u.buffer.duplicate(); val vb = v.buffer.duplicate()
            for (r in 0 until h / 2) {
                ub.position(r * u.rowStride); ub.get(a); vb.position(r * v.rowStride); vb.get(b)
                var i = 0; var k = 0
                while (k < w) { row[k++] = a[i]; row[k++] = b[i]; i += s }
                out.put(row)
            }
        }
        return Frame(file.name, w, h)
    }

    /** For phones that can only stream full-size JPEGs: the frame is unpacked once, at full size. */
    fun fromJpeg(jpeg: File, file: File): Frame {
        @Suppress("DEPRECATION") val d = checkNotNull(android.graphics.BitmapRegionDecoder.newInstance(jpeg.path, false))
        val w = d.width and 1.inv(); val h = d.height and 1.inv(); val band = 256
        create(file, w, h) { out ->
            val px = IntArray(w * band)
            for (y0 in 0 until h step band) {
                val n = minOf(band, h - y0); val b = d.decodeRegion(Rect(0, y0, w, y0 + n), BitmapFactory.Options())
                b.getPixels(px, 0, w, 0, 0, w, n); b.recycle()
                for (y in 0 until n) for (x in 0 until w) {
                    val p = px[y * w + x]; val r = p shr 16 and 255; val g = p shr 8 and 255; val c = p and 255
                    out.put((y0 + y) * w + x, (0.299f * r + 0.587f * g + 0.114f * c + 0.5f).toInt().coerceAtMost(255).toByte())
                }
                for (y in 0 until n step 2) for (x in 0 until w step 2) {
                    var r = 0; var g = 0; var c = 0
                    for (k in intArrayOf(0, 1, w, w + 1)) { val p = px[y * w + x + k]; r += p shr 16 and 255; g += p shr 8 and 255; c += p and 255 }
                    val o = w * h + (y0 + y) / 2 * w + x
                    out.put(o, (128 + (-0.168736f * r - 0.331264f * g + 0.5f * c) / 4 + 0.5f).toInt().coerceIn(0, 255).toByte())
                    out.put(o + 1, (128 + (0.5f * r - 0.418688f * g - 0.081312f * c) / 4 + 0.5f).toInt().coerceIn(0, 255).toByte())
                }
            }
        }
        d.recycle()
        return Frame(file.name, w, h)
    }

    fun open(dir: File, f: Frame): YuvFrame = RandomAccessFile(File(dir, f.file), "r").use {
        val n = f.w.toLong() * f.h
        YuvFrame(f.w, f.h, it.channel.map(FileChannel.MapMode.READ_ONLY, 0, n), it.channel.map(FileChannel.MapMode.READ_ONLY, n, n / 2), f.zoom)
    }
}
