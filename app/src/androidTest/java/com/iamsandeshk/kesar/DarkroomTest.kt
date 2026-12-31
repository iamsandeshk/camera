package com.iamsandeshk.kesar

import android.graphics.Bitmap
import android.net.Uri
import android.util.Log
import androidx.exifinterface.media.ExifInterface
import androidx.test.platform.app.InstrumentationRegistry
import com.iamsandeshk.kesar.data.*
import com.iamsandeshk.kesar.gl.*
import com.iamsandeshk.kesar.imaging.*
import com.iamsandeshk.kesar.save.Darkroom
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import kotlin.math.abs
import kotlin.math.sin

/** Runs the shipped renderer and saver on Android itself. */
class DarkroomTest {
    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext
    private val app = ctx.applicationContext as App
    private fun say(s: String) { Log.i("KesarTest", s) }

    private fun scene(w: Int, h: Int, f: File, orientation: Int) {
        val px = IntArray(w * h) { i ->
            val x = i % w; val y = i / w
            val r = (128 + 90 * sin(x / 61f) + 30 * sin(y / 7f)).toInt(); val g = y * 255 / h; val b = (x * 255 / w)
            if (abs(x - w / 3) + abs(y - h / 3) < h / 16) -1 else (255 shl 24) or (r.coerceIn(0, 255) shl 16) or (g shl 8) or b
        }
        f.outputStream().use { Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.JPEG, 100, it) }
        ExifInterface(f).apply { setAttribute(ExifInterface.TAG_ORIENTATION, orientation.toString()); setAttribute(ExifInterface.TAG_MODEL, "Test phone"); setAttribute(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY, "320"); saveAttributes() }
    }

    @Test fun tilesLeaveNoSeamsAndPreviewMatches() {
        val f = File(ctx.cacheDir, "t.jpg"); scene(1000, 754, f, 6)
        var worst = 0; var off = 0.0
        Developer(app.catalog).use { dev -> JpegSource(f, 6).use { src ->
            assertEquals(754, src.width); assertEquals(1000, src.height)
            val c = centreCrop(src.width, src.height, Ratio.FOUR_THREE)
            for (id in listOf("motion_film", "mono_scan", "golden_hour", "flash_dream").map { p -> app.catalog.all.filter { it.id.startsWith(p) }.maxBy { it.effects.blur * 5 + it.effects.scanJitter * 9 + abs(it.effects.chroma) * 9 + it.effects.grain } }.map { it.id }) {
                fun whole(tile: Int) = ShortArray(c.w * c.h * 3).also { o -> var y = 0; dev.develop(src, c, Look(id), tile) { row, at -> System.arraycopy(row, at, o, y++ * c.w * 3, c.w * 3) } }
                val a = whole(2048); val b = whole(300)
                val m = a.indices.maxOf { abs((a[it].toInt() and 0xFFFF) - (b[it].toInt() and 0xFFFF)) }; worst = maxOf(worst, m)
                val p = dev.preview(src, c, Look(id), 360); var s = 0.0; var n = 0; val k = c.w / p.width.toFloat()
                for (y in 4 until p.height - 4 step 9) for (x in 4 until p.width - 4 step 9) {      // 24-pixel averages
                    for (ch in 0..2) {
                        var u = 0.0; var v = 0.0
                        for (j in -3..3) for (i in -3..3) { u += p.getPixel(x + i, y + j) shr (16 - 8 * ch) and 255; v += (a[(((y + j) * k).toInt() * c.w + ((x + i) * k).toInt()) * 3 + ch].toInt() and 0xFFFF) / 257.0 }
                        s += abs(u - v) / 49; n++
                    }
                }
                off = maxOf(off, s / n); say("$id: tiles differ by at most %.2f/255, small preview by %.2f/255 on average".format(m / 257f, s / n))
            }
        } }
        assertTrue("tile seam $worst", worst <= 257 * 1.5); assertTrue("preview mismatch $off", off < 4)
    }

    /** Stands in for phones with a telephoto: frames of one scene through a 1x and a 3x lens. */
    @Test fun lensFramesAreFusedWithoutChangingTheSize() {
        val w = 640; val h = 480; val id = "91000"; val lib = app.library; val dir = lib.dir(id); val rnd = java.util.Random(5)
        fun scene(x: Double, y: Double): Double { val c = kotlin.math.floor(x / 60).toInt() * 31 + kotlin.math.floor(y / 45).toInt() * 17; return 118 + 34 * sin(x / 97) + 17 * sin(x * .61 + 3 * sin(y * .021)) + 13 * sin(x * 2.1 - y * 1.6) + (Math.floorMod(c * 7919, 41) - 20) * .9 }
        // The footprint of a pixel is wider than the pixel: real lenses are a little soft, which is what the telephoto can improve.
        fun lens(z: Double, n: Int) = DoubleArray(w * h) { i -> var s = 0.0; for (a in 0 until n) for (b in 0 until n) s += scene(w / 2 + (i % w + ((a + .5) / n - .5) * 1.55 - w / 2) / z, h / 2 + (i / w + ((b + .5) / n - .5) * 1.55 - h / 2) / z); s / (n * n) }
        fun store(name: String, v: DoubleArray, zoom: Float): Frame { val o = ByteArray(w * h * 3 / 2) { i -> if (i < w * h) (v[i] + rnd.nextGaussian() * 4).toInt().coerceIn(0, 255).toByte() else 128.toByte() }; File(dir, name).writeBytes(o); return Frame(name, w, h, zoom) }
        val near = lens(1.0, 3); val far = lens(3.0, 2)
        val p = lib.put(Photo(id, System.currentTimeMillis(), Kind.BURST, Ratio.FOUR_THREE, Look("honey_rose_tea_rose"), exif = 6, frames = List(3) { store("f$it.yuv", near, 1f) } + List(2) { store("f${3 + it}.yuv", far, 3f) }))
        val d = Darkroom(ctx, app.catalog, lib).develop(p, true, false); say("lens fusion: ${d.note}; ${d.latest}")
        assertEquals(h, d.latest!!.w); assertEquals(w, d.latest!!.h); assertTrue(d.note!!, "added detail" in d.note!!); assertTrue(d.frames.isEmpty()); assertTrue(lib.master(id).exists()); assertFalse(File(dir, "f0.yuv").exists())
        lib.delete(id)
    }

    @Test fun savedPhotosHaveTheExactCropSize() {
        val lib = app.library; val dark = Darkroom(ctx, app.catalog, lib)
        for ((i, t) in listOf(Triple(Ratio.FOUR_THREE, true, 6), Triple(Ratio.SQUARE, true, 1), Triple(Ratio.SQUARE, false, 8), Triple(Ratio.FOUR_THREE, false, 3)).withIndex()) {
            val (ratio, png, o) = t; val id = "9000$i"; scene(1008, 756, lib.original(id), o)
            val before = lib.original(id).readBytes()
            val p = dark.develop(lib.put(Photo(id, System.currentTimeMillis() + i, Kind.SINGLE, ratio, Look("honey_rose_tea_rose"))), png, false)
            val e = p.latest!!; val up = if (o >= 5) 756 to 1008 else 1008 to 756; val want = centreCrop(up.first, up.second, ratio)
            assertEquals(want.w, e.w); assertEquals(want.h, e.h); assertEquals(up.first, p.sourceW)
            assertArrayEquals("original changed", before, lib.original(id).readBytes())
            val real = ctx.contentResolver.openInputStream(Uri.parse(e.uri))!!.use { it.readBytes() }
            assertEquals(real.size.toLong(), e.bytes)
            if (png) PngReader(real.inputStream()).use { r -> assertEquals(want.w, r.width); val row = ShortArray(want.w * 3); val seen = HashSet<Short>(); repeat(want.h) { r.readRow(row); for (k in row.indices step 3) seen += row[k] }; say("16-bit PNG: ${seen.size} different red levels"); assertTrue(seen.size > 1000) }
            val x = ExifInterface(real.inputStream()); assertEquals(1, x.getAttributeInt(ExifInterface.TAG_ORIENTATION, -1)); assertEquals("Test phone", x.getAttribute(ExifInterface.TAG_MODEL)); assertEquals("320", x.getAttribute(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY))
            say("$ratio png=$png exif=$o: ${up.first}x${up.second} -> saved ${e.w}x${e.h}, ${e.bytes} bytes, ${e.mime}")
            val close = com.iamsandeshk.kesar.ui.closeUp(ctx, e)!!; assertEquals("the gallery must zoom into the full-size file", want.w to want.h, close.width to close.height)
            // Editing again starts from the same untouched original.
            val again = dark.develop(lib.update(id) { it.copy(look = Look("mono_scan_raster", 80)) }!!, png, false); assertEquals(2, again.exports.size); assertEquals(e.w, again.latest!!.w)
            lib.delete(id); assertNull(lib[id]); assertFalse(File(ctx.filesDir, "originals/$id").exists())
            assertTrue(runCatching { ctx.contentResolver.openInputStream(Uri.parse(e.uri))!!.close() }.isFailure)
        }
    }

    @Test fun everyFilterLoadsAndRenders() {
        assertEquals(60, app.catalog.all.size); assertEquals(6, app.catalog.families.size); app.catalog.families.forEach { f -> assertEquals(10, app.catalog.all.count { it.family == f }) }
        val f = File(ctx.cacheDir, "s.jpg"); scene(640, 480, f, 1)
        Developer(app.catalog).use { d -> JpegSource(f, 1).use { s -> d.Session(s, Box(0, 0, 640, 480), 120).use { q -> val seen = app.catalog.all.map { r -> q.render(Look(r.id)).let { b -> IntArray(b.width * b.height).also { b.getPixels(it, 0, b.width, 0, 0, b.width, b.height) }.contentHashCode() } }; assertEquals(60, seen.toSet().size) } } }
    }
}
