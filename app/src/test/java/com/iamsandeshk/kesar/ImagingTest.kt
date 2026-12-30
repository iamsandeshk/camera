package com.iamsandeshk.kesar

import com.iamsandeshk.kesar.imaging.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Random
import javax.imageio.ImageIO

class ImagingTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun cropOnlyTrims() {
        for ((w, h) in listOf(4000 to 3000, 3000 to 4000, 4080 to 3072, 8160 to 6120, 16320 to 12240, 1920 to 1440, 6048 to 4024, 4032 to 2268, 3000 to 3000)) {
            val s = centreCrop(w, h, Ratio.SQUARE); val f = centreCrop(w, h, Ratio.FOUR_THREE)
            assertEquals(minOf(w, h), s.w); assertEquals(s.w, s.h)
            assertTrue("one side must stay untouched: $w x $h -> $f", f.w == w || f.h == h)
            assertEquals(4 / 3.0, maxOf(f.w, f.h) / minOf(f.w, f.h).toDouble(), 0.001)
            for (b in listOf(s, f)) { assertTrue(b.x >= 0 && b.y >= 0 && b.x + b.w <= w && b.y + b.h <= h); assertTrue(kotlin.math.abs(w - b.w - 2 * b.x) <= 1) }
        }
        assertEquals(Box(0, 0, 3000, 4000), centreCrop(3000, 4000, Ratio.FOUR_THREE))
        assertEquals(Box(0, 500, 3000, 3000), centreCrop(3000, 4000, Ratio.SQUARE))
    }

    @Test fun orientationMapsAreExact() {
        val w = 5; val h = 3
        for (o in 1..8) {
            val uw = if (Orientation.swapsAxes(o)) h else w; val uh = if (Orientation.swapsAxes(o)) w else h
            val seen = HashSet<Long>()
            for (y in 0 until uh) for (x in 0 until uw) { val p = Orientation.toStored(o, x, y, w, h); assertTrue(p.toInt() in 0 until w && (p shr 32).toInt() in 0 until h); seen += p }
            assertEquals(15, seen.size)
            assertEquals(Box(0, 0, w, h), Orientation.storedBox(o, Box(0, 0, uw, uh), w, h))
        }
        // Orientation 6: the stored bottom-left corner is the upright top-left corner.
        assertEquals((2L shl 32) or 0L, Orientation.toStored(6, 0, 0, w, h))
    }

    private fun picture(w: Int, h: Int, seed: Long = 1) = ShortArray(w * h * 3).also { a ->
        val r = Random(seed)
        for (y in 0 until h) for (x in 0 until w) for (c in 0..2) a[(y * w + x) * 3 + c] = ((x * 60 + y * 90 + c * 9000 + r.nextInt(700)) and 0xFFFF).toShort()
    }

    @Test fun pngIsLossless16Bit() {
        val w = 301; val h = 173; val p = picture(w, h); val icc = ByteArray(600) { (it * 7).toByte() }; val exif = ExifBlock.build(shot(w, h))
        val o = ByteArrayOutputStream()
        PngWriter(o, w, h, icc, exif).use { for (y in 0 until h) it.writeRow(p, y * w * 3) }
        val back = ShortArray(w * 3)
        PngReader(o.toByteArray().inputStream()).use { r ->
            assertEquals(w, r.width); assertEquals(h, r.height); assertArrayEquals(icc, r.icc); assertArrayEquals(exif, r.exif)
            for (y in 0 until h) { r.readRow(back); for (i in back.indices) assertEquals(p[y * w * 3 + i], back[i]) }
        }
        // A second opinion from a decoder this project did not write.
        val plain = ByteArrayOutputStream(); PngWriter(plain, w, h).use { for (y in 0 until h) it.writeRow(p, y * w * 3) }
        val img = ImageIO.read(plain.toByteArray().inputStream()); val px = IntArray(3)
        assertEquals(16, img.sampleModel.getSampleSize(0))
        for (y in 0 until h) for (x in 0 until w) { img.raster.getPixel(x, y, px); for (c in 0..2) assertEquals(p[(y * w + x) * 3 + c].toInt() and 0xFFFF, px[c]) }
    }

    @Test fun jpeg100IsNearlyExact() {
        val w = 203; val h = 117; val p = ShortArray(w * h * 3); val r = Random(3)
        for (y in 0 until h) for (x in 0 until w) for (c in 0..2) p[(y * w + x) * 3 + c] = ((128 + 90 * kotlin.math.sin((x + c * 20) / 17.0) * kotlin.math.cos(y / 11.0) + r.nextInt(20)).toInt() * 257).toShort()
        val o = ByteArrayOutputStream(); JpegWriter(o, w, h, null, ExifBlock.build(shot(w, h))).use { for (y in 0 until h) it.writeRow(p, y * w * 3) }
        val img = ImageIO.read(o.toByteArray().inputStream()); assertEquals(w, img.width); assertEquals(h, img.height)
        var worst = 0; var sum = 0L
        for (y in 0 until h) for (x in 0 until w) for (c in 0..2) { val e = kotlin.math.abs((img.getRGB(x, y) shr (16 - 8 * c) and 255) - (p[(y * w + x) * 3 + c].toInt() and 0xFFFF) / 257); worst = maxOf(worst, e); sum += e }
        println("OUT JPEG 100: mean error %.2f, worst %d of 255".format(sum / (w * h * 3.0), worst)); assertTrue(worst <= 4)
        val f = tmp.newFile("a.jpg").apply { writeBytes(o.toByteArray()) }
        assertNotNull(JpegMetadata.read(f).exif)
    }

    private fun shot(w: Int, h: Int) = ExifBlock.Shot(w, h, "Maker", "Phone X", "2026:12:30 10:20:30", 200, 8_000_000, 6.9f, 24, 1.8f, "+05:30", "test")

    private fun tag(t: ByteArray, id: Int): Int? {
        val b = ByteBuffer.wrap(t).order(if (t[0].toInt() == 'I'.code) ByteOrder.LITTLE_ENDIAN else ByteOrder.BIG_ENDIAN)
        fun scan(at: Int): Int? { for (i in 0 until b.getShort(at)) { val e = at + 2 + i * 12; if ((b.getShort(e).toInt() and 0xFFFF) == id) return if (b.getShort(e + 2).toInt() == 3) b.getShort(e + 8).toInt() and 0xFFFF else b.getInt(e + 8) }; return null }
        return scan(b.getInt(4)) ?: scan(b.getInt(4)).let { null } ?: run { var sub = 0; for (i in 0 until b.getShort(b.getInt(4))) { val e = b.getInt(4) + 2 + i * 12; if ((b.getShort(e).toInt() and 0xFFFF) == 0x8769) sub = b.getInt(e + 8) }; if (sub > 0) scan(sub) else null }
    }

    @Test fun exifSurvivesAndDescribesTheNewPicture() {
        val e = ExifBlock.build(shot(4000, 3000))
        assertEquals(1, tag(e, 0x0112)); assertEquals(200, tag(e, 0x8827)); assertEquals(4000, tag(e, 0xA002))
        val b = ByteBuffer.wrap(e).order(ByteOrder.LITTLE_ENDIAN); val n = b.getShort(8)
        for (i in 0 until n) if (b.getShort(10 + i * 12).toInt() == 0x0112) b.putShort(18 + i * 12, 6)
        assertEquals(6, tag(e, 0x0112))
        val u = ExifBlock.forUpright(e, 3000, 3000)
        assertEquals(1, tag(u, 0x0112)); assertEquals(3000, tag(u, 0xA002)); assertEquals(3000, tag(u, 0xA003)); assertEquals(200, tag(u, 0x8827))
        assertEquals("the original block must not be modified", 6, tag(e, 0x0112))
    }

    @Test fun masterKeepsSizeAndTurnsUpright() {
        val w = 640; val h = 480; val l = ByteBuffer.allocateDirect(w * h); val c = ByteBuffer.allocateDirect(w * h / 2)
        for (y in 0 until h) for (x in 0 until w) l.put((if (x < 40 && y > h - 40) 250 else 60).toByte()); while (c.hasRemaining()) c.put(-128)
        val m = BurstMerge.merge(listOf(YuvFrame(w, h, l, c)))
        BurstMerge.writeUpright(m, 6) { a, b -> Rgb48File(tmp.newFile("m.raw"), a, b, true) }.use { f ->
            assertEquals(480, f.width); assertEquals(640, f.height)
            val row = ShortArray(3); f.readRow(5, 5, 1, row); assertTrue((row[0].toInt() and 0xFFFF) > 60000)
            f.readRow(600, 5, 1, row); assertTrue((row[0].toInt() and 0xFFFF) < 20000)
        }
    }

    @Test fun histogramSpansBlackToWhite() {
        for ((grey, bar) in listOf(0 to 0, 128 to 16, 255 to 31)) {
            val b = java.nio.ByteBuffer.allocate(400); for (i in 0 until 400) b.put(i, grey.toByte())
            val n = com.iamsandeshk.kesar.gl.brightnessBars(b, 100)
            org.junit.Assert.assertEquals("grey $grey", bar, n.indices.maxBy { n[it] }); org.junit.Assert.assertEquals(1f, n.sum(), 1e-6f)
        }
    }
}
