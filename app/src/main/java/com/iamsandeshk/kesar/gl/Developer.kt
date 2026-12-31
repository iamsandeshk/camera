package com.iamsandeshk.kesar.gl

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Matrix
import android.graphics.Rect
import android.opengl.GLES30.*
import android.opengl.GLUtils
import com.iamsandeshk.kesar.data.FilterCatalog
import com.iamsandeshk.kesar.data.FilterRecipe
import com.iamsandeshk.kesar.data.HalfTable
import com.iamsandeshk.kesar.data.Look
import com.iamsandeshk.kesar.imaging.Box
import com.iamsandeshk.kesar.imaging.Orientation
import com.iamsandeshk.kesar.imaging.Rgb48File
import java.io.Closeable
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.max
import kotlin.math.min

/** Upright, full-resolution pixels, read piece by piece. */
interface PictureSource : Closeable {
    val width: Int
    val height: Int
    fun upload(p: FilmPipeline, b: Box): Tex
    /** The area at reduced size with mipmaps, at least [short] pixels on its short side when the picture allows. */
    fun small(p: FilmPipeline, b: Box, short: Int): Tex
}

class JpegSource(file: File, private val exif: Int) : PictureSource {
    @Suppress("DEPRECATION")
    private val decoder = checkNotNull(BitmapRegionDecoder.newInstance(file.path, false)) { "photo could not be opened" }
    override val width = if (Orientation.swapsAxes(exif)) decoder.height else decoder.width
    override val height = if (Orientation.swapsAxes(exif)) decoder.width else decoder.height

    fun bitmap(b: Box, sample: Int = 1): Bitmap {
        val s = Orientation.storedBox(exif, b, decoder.width, decoder.height)
        val o = BitmapFactory.Options().apply { inSampleSize = sample; inPreferredConfig = Bitmap.Config.ARGB_8888 }
        val raw = checkNotNull(decoder.decodeRegion(Rect(s.x, s.y, s.x + s.w, s.y + s.h), o)) { "photo could not be decoded" }
        if (exif <= 1) return raw
        val m = Matrix().apply {
            when (exif) {      // right-angle turns and flips only, so no pixel is resampled
                2 -> postScale(-1f, 1f); 3 -> postRotate(180f); 4 -> postScale(1f, -1f)
                5 -> { postRotate(90f); postScale(-1f, 1f) }; 6 -> postRotate(90f)
                7 -> { postRotate(270f); postScale(-1f, 1f) }; 8 -> postRotate(270f)
            }
        }
        return Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, m, false).also { if (it !== raw) raw.recycle() }
    }

    override fun upload(p: FilmPipeline, b: Box): Tex = put(p, bitmap(b), false)

    override fun small(p: FilmPipeline, b: Box, short: Int): Tex {
        var s = 1
        while (min(b.w, b.h) / (s * 2) >= short) s *= 2
        return put(p, bitmap(b, s), true)
    }

    private fun put(p: FilmPipeline, bmp: Bitmap, mip: Boolean): Tex {
        val t = p.texture(bmp.width, bmp.height, GL_RGBA8, GL_RGBA, GL_UNSIGNED_BYTE, mip = mip)
        GLUtils.texSubImage2D(GL_TEXTURE_2D, 0, 0, 0, bmp)
        if (mip) glGenerateMipmap(GL_TEXTURE_2D)
        bmp.recycle(); return t
    }

    override fun close() = decoder.recycle()
}

class MasterSource(private val f: Rgb48File) : PictureSource {
    override val width = f.width
    override val height = f.height

    override fun upload(p: FilmPipeline, b: Box): Tex {
        val d = ByteBuffer.allocateDirect(b.w * b.h * 6).order(ByteOrder.nativeOrder()).asShortBuffer(); val row = ShortArray(b.w * 3)
        for (y in 0 until b.h) {
            f.readRow(b.y + y, b.x, b.w, row)
            for (i in row.indices) row[i] = HalfTable.of[row[i].toInt() and 0xFFFF]
            d.put(row)
        }
        d.flip()
        return p.texture(b.w, b.h, GL_RGB16F, GL_RGB, GL_HALF_FLOAT, d)
    }

    override fun small(p: FilmPipeline, b: Box, short: Int): Tex {
        var s = 1
        while (min(b.w, b.h) / (s * 2) >= short) s *= 2
        val w = b.w / s; val h = b.h / s; val row = ShortArray(b.w * 3); val sum = LongArray(w * 3)
        // RGBA half float can be mipmapped wherever it can be drawn to; otherwise 8-bit is enough for this small copy.
        val high = p.halfFloat; val n = s.toLong() * s
        val d = ByteBuffer.allocateDirect(w * h * if (high) 8 else 4).order(ByteOrder.nativeOrder())
        for (y in 0 until h) {
            sum.fill(0)
            for (k in 0 until s) {
                f.readRow(b.y + y * s + k, b.x, b.w, row)
                for (x in 0 until w * s) { val o = x / s * 3; for (c in 0..2) sum[o + c] += row[x * 3 + c].toLong() and 0xFFFF }
            }
            for (x in 0 until w) {
                for (c in 0..2) { val v = (sum[x * 3 + c] / n).toInt(); if (high) d.putShort(HalfTable.of[v]) else d.put((v / 257).toByte()) }
                if (high) d.putShort(HalfTable.of[65535]) else d.put(-1)
            }
        }
        d.flip()
        val t = if (high) p.texture(w, h, GL_RGBA16F, GL_RGBA, GL_HALF_FLOAT, d, true) else p.texture(w, h, GL_RGBA8, GL_RGBA, GL_UNSIGNED_BYTE, d, true)
        glGenerateMipmap(GL_TEXTURE_2D)
        return t
    }

    override fun close() = f.close()
}

/** Renders finished pictures off screen. Create, use and close on one thread. */
class Developer(private val catalog: FilterCatalog) : Closeable {
    private val egl = Egl(patient = true)
    private val pipe = FilmPipeline(catalog)

    /**
     * Renders [crop] of the source at full resolution and hands over finished 16-bit rows in order.
     * Work is cut into tiles that overlap by exactly what the look needs, so tiles leave no seams.
     */
    fun develop(src: PictureSource, crop: Box, look: Look, tile: Int = 1024, progress: (Float) -> Unit = {}, row: (ShortArray, Int) -> Unit) {
        val r = catalog[look.filter]; val m = pipe.margin(r.effects, look, min(crop.w, crop.h))
        val size = min(tile, pipe.maxTexture - 2 * m).coerceAtLeast(64)
        val base = src.small(pipe, crop, 1024); val glow = pipe.glow(base, r.effects); pipe.delete(base)
        val bandH = min(size, 512); val band = ShortArray(crop.w * bandH * 3); val line = IntArray(size * 4)
        val read = ByteBuffer.allocateDirect(size * bandH * 16).order(ByteOrder.nativeOrder()).asIntBuffer()
        var y = 0
        while (y < crop.h) {
            val h = min(bandH, crop.h - y); var x = 0
            while (x < crop.w) {
                val w = min(size, crop.w - x)
                val x0 = max(0, x - m); val y0 = max(0, y - m); val x1 = min(crop.w, x + w + m); val y1 = min(crop.h, y + h + m)
                val t = src.upload(pipe, Box(crop.x + x0, crop.y + y0, x1 - x0, y1 - y0))
                val out = pipe.texture(w, h, GL_RGBA16UI, GL_RGBA_INTEGER, GL_UNSIGNED_SHORT)
                glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_NEAREST); glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_NEAREST)
                pipe.into(out)
                pipe.film(r, look, glow, t, x0, y0, crop.w, crop.h, x, y, true)
                read.clear(); glReadPixels(0, 0, w, h, GL_RGBA_INTEGER, GL_UNSIGNED_INT, read)
                val err = glGetError(); check(err == GL_NO_ERROR) { "OpenGL error $err while developing" }
                for (yy in 0 until h) {
                    read.position(yy * w * 4); read.get(line, 0, w * 4)
                    var o = (yy * crop.w + x) * 3
                    for (i in 0 until w) { band[o++] = line[i * 4].toShort(); band[o++] = line[i * 4 + 1].toShort(); band[o++] = line[i * 4 + 2].toShort() }
                }
                pipe.delete(t, out); x += w
            }
            for (yy in 0 until h) row(band, yy * crop.w * 3)
            y += h; progress(y.toFloat() / crop.h)
        }
        pipe.delete(glow)
    }

    /** Screen-size rendering for the gallery and editor, through the same passes. */
    fun preview(src: PictureSource, crop: Box, look: Look, short: Int): Bitmap = Session(src, crop, short).use { it.render(look) }

    /** Keeps one small source picture on the GPU while sliders move. */
    inner class Session(src: PictureSource, crop: Box, short: Int) : Closeable {
        private val base = src.small(pipe, crop, short)
        private val k = min(1f, short.toFloat() / min(base.w, base.h))
        private val w = (base.w * k).toInt().coerceAtLeast(1); private val h = (base.h * k).toInt().coerceAtLeast(1)
        private val scene = pipe.resize(base, w, h)

        fun render(look: Look): Bitmap {
            val r = catalog[look.filter]; val g = pipe.glow(base, r.effects); val out = pipe.target(w, h, false)
            pipe.into(out); pipe.film(r, look, g, scene, 0, 0, w, h, 0, 0, false)
            val b = ByteBuffer.allocateDirect(w * h * 4); glReadPixels(0, 0, w, h, GL_RGBA, GL_UNSIGNED_BYTE, b)
            pipe.delete(g); pipe.delete(out)
            return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { copyPixelsFromBuffer(b) }
        }

        override fun close() = pipe.delete(base, scene)
    }

    override fun close() = egl.release()
}
