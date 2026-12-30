package com.iamsandeshk.kesar

import com.iamsandeshk.kesar.imaging.*
import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.util.Random
import kotlin.math.*

/** Photographs a known synthetic scene through simulated lenses, so quality can be measured exactly. */
class BurstMergeTest {
    private val w = 960; private val h = 720

    /** Continuous scene: soft shading, edges and texture down to about 1.3 base pixels. */
    private fun scene(x: Double, y: Double): Double {
        var v = 118 + 34 * sin(x / 97) * cos(y / 71)
        v += 17 * sin(x * 0.61 + 3 * sin(y * 0.021)) * (0.5 + 0.5 * sin(y * 0.013))
        v += 15 * sin(y * 1.17 + x * 0.35) * (0.5 + 0.5 * cos(x * 0.011))
        v += 13 * sin(x * 2.1 - y * 1.6) * (0.5 + 0.5 * sin((x + y) * 0.009))
        val c = floor(x / 60).toInt() * 31 + floor(y / 45).toInt() * 17
        return v + (Math.floorMod(c * 7919, 41) - 20) * 0.9
    }

    private val cache = HashMap<String, FloatArray>()
    /** What an ideal noiseless sensor pixel of this lens would record. */
    private fun ideal(zoom: Double, dx: Double, dy: Double, scale: Double = 1.0, soft: Double = 0.55): FloatArray = cache.getOrPut("$zoom $dx $dy $scale $soft") {
        val o = FloatArray(w * h); val off = doubleArrayOf(-0.375, -0.125, 0.125, 0.375)
        java.util.stream.IntStream.range(0, h).parallel().forEach { y -> for (x in 0 until w) {
            var s = 0.0
            for (j in off) for (i in off) s += scene(w / 2.0 + (x + 0.5 - w / 2.0 + i * (1 + soft)) / zoom * scale + dx, h / 2.0 + (y + 0.5 - h / 2.0 + j * (1 + soft)) / zoom * scale + dy)
            o[y * w + x] = (s / 16).toFloat()
        } }
        o
    }
    private fun shoot(p: FloatArray, seed: Long, noise: Double, zoom: Float = 1f, gain: Double = 1.0, patch: ((Int, Int) -> Float?)? = null): YuvFrame {
        val r = Random(seed); val l = ByteBuffer.allocateDirect(w * h); val c = ByteBuffer.allocateDirect(w * h / 2)
        for (y in 0 until h) for (x in 0 until w) l.put(((patch?.invoke(x, y) ?: p[y * w + x]) * gain + r.nextGaussian() * noise).roundToInt().coerceIn(0, 255).toByte())
        while (c.hasRemaining()) c.put((128 + r.nextGaussian() * noise / 2).roundToInt().toByte())
        return YuvFrame(w, h, l, c, zoom)
    }
    private fun psnr(m: Merged, t: FloatArray, x0: Int, y0: Int, x1: Int, y1: Int): Double {
        var s = 0.0
        for (y in y0 until y1) for (x in x0 until x1) { val e = (m.y[y * w + x].toInt() and 0xFFFF) / 256.0 - t[y * w + x]; s += e * e }
        return 10 * log10(255.0 * 255 / (s / ((x1 - x0) * (y1 - y0))))
    }
    private val truth by lazy { ideal(1.0, 0.0, 0.0, soft = 0.0) }      // pixel-sharp picture of the scene at 1x
    private val shake = listOf(0.0 to 0.0, 1.3 to -0.7, -2.4 to 1.9, 3.6 to 2.2, -0.45 to -3.1, 5.2 to -4.4, -6.7 to 0.35, 2.55 to 6.1)
    private fun burst(n: Int, noise: Double = 6.0) = shake.take(n).mapIndexed { i, (x, y) -> shoot(ideal(1.0, x, y), 10L + i, noise) }

    @Test fun burstBeatsOnePhotoEverywhere() {
        val one = BurstMerge.merge(burst(1)); val many = BurstMerge.merge(burst(8)) { println("burst: %.1f of %d frames used on average, noise %.1f".format(it.used, it.frames, it.noise)) }
        val a = psnr(one, truth, 16, 16, w - 16, h - 16); val b = psnr(many, truth, 16, 16, w - 16, h - 16)
        println("whole picture: one photo %.2f dB, 8-photo burst %.2f dB".format(a, b))
        assertEquals(w, many.w); assertEquals(h, many.h)
        assertTrue("burst gained only ${b - a} dB", b > a + 4)
    }

    @Test fun lensZoomAddsDetailToTheCentre() {
        for (zoom in listOf(3f, 5f)) {
            val many = BurstMerge.merge(burst(8))
            val x0 = (w / 2 - w / zoom / 2 * 0.85).toInt(); val y0 = (h / 2 - h / zoom / 2 * 0.85).toInt()
            val before = psnr(many, truth, x0, y0, w - x0, h - y0); val outside = many.y.copyOf()
            // A real telephoto: other viewpoint, 1.7% scale error, darker, its own noise.
            val tele = listOf(0.0 to 0.0, 0.6 to -0.3).mapIndexed { i, (x, y) -> shoot(ideal(zoom.toDouble(), 7.3 + x, -5.1 + y, 1.017), 50L + i, 7.0, zoom, 0.93) }
            val r = BurstMerge.fuseZoom(many, tele, zoom)
            val after = psnr(many, truth, x0, y0, w - x0, h - y0)
            println("%.0fx lens centre: burst %.2f dB, burst + lens %.2f dB (match %.3f, scale %.4f, used on %.0f%%)".format(zoom, before, after, r.match, r.scale, r.coverage * 100))
            assertTrue(r.applied); assertTrue("lens gained only ${after - before} dB", after > before + 0.8)
            for (y in 0 until y0 / 2) for (x in 0 until w) assertEquals(outside[y * w + x], many.y[y * w + x])
        }
    }

    @Test fun lensFrameOfSomethingElseIsIgnored() {
        val many = BurstMerge.merge(burst(4)); val before = many.y.copyOf()
        val r = BurstMerge.fuseZoom(many, listOf(shoot(ideal(3.0, 4000.0, 2500.0), 9, 6.0, 3f)), 3f)
        val changed = before.indices.maxOf { abs((before[it].toInt() and 0xFFFF) - (many.y[it].toInt() and 0xFFFF)) } / 256.0
        val mean = before.indices.sumOf { abs((before[it].toInt() and 0xFFFF) - (many.y[it].toInt() and 0xFFFF)).toDouble() } / 256 / before.size
        println("wrong lens frame: applied=${r.applied}, match ${r.match}, mean change %.3f, max %.1f levels".format(mean, changed))
        assertTrue(mean < 0.05)
    }

    @Test fun movingThingsDoNotGhost() {
        val box = { cx: Int -> { x: Int, y: Int -> if (x in cx until cx + 90 && y in 300 until 420) 225f else null } }
        val f = shake.take(6).mapIndexed { i, (x, y) -> shoot(ideal(1.0, x, y), 70L + i, 6.0, patch = box(300 + i * 40)) }
        val m = BurstMerge.merge(f)
        fun mean(x0: Int, x1: Int, ref: (Int) -> Double) = (310 until 410).sumOf { y -> (x0 until x1).sumOf { x -> (m.y[y * w + x].toInt() and 0xFFFF) / 256.0 - ref(y * w + x) } } / (100.0 * (x1 - x0))
        val inside = mean(310, 380) { 225.0 }; val trail = mean(400, 580) { truth[it].toDouble() }
        println("moving box: inside error %.2f, trail error %.2f levels".format(inside, trail))
        assertTrue(abs(inside) < 2); assertTrue(abs(trail) < 2)
    }

    @Test fun fullSizeSpeed() {
        val fw = 4000; val fh = 3000; val r = Random(1); val base = ByteArray(fw * fh) { i -> (scene((i % fw).toDouble(), (i / fw).toDouble()) + r.nextInt(9) - 4).toInt().coerceIn(0, 255).toByte() }
        val c = ByteBuffer.allocateDirect(fw * fh / 2).also { while (it.hasRemaining()) it.put(-128) }
        val f = (0 until 8).map { k -> YuvFrame(fw, fh, ByteBuffer.allocateDirect(fw * fh).also { b -> for (y in 0 until fh) for (x in 0 until fw) b.put(base[min(fh - 1, y + k) * fw + min(fw - 1, x + 2 * k)]) }, c) }
        val t = System.nanoTime(); val m = BurstMerge.merge(f); println("12 MP x 8 frames merged in %.1f s on this machine".format((System.nanoTime() - t) / 1e9)); assertEquals(fw * fh, m.y.size)
    }
}
