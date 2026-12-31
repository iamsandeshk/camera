package com.iamsandeshk.kesar.imaging

import java.nio.ByteBuffer
import java.util.stream.IntStream
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * One uncompressed camera frame. luma is w*h bytes; chroma is (w/2)*(h/2) pairs of Cb, Cr.
 * Buffers may be memory-mapped files, so a burst does not have to fit in the app's heap.
 */
class YuvFrame(val w: Int, val h: Int, val luma: ByteBuffer, val chroma: ByteBuffer, val zoom: Float = 1f) {
    init { require(w % 2 == 0 && h % 2 == 0); require(luma.capacity() >= w * h && chroma.capacity() >= w * h / 2) }
}

/** Merged picture at the size of one frame: 8.8 fixed point, so averaging gains real extra levels. */
class Merged(val w: Int, val h: Int, val y: ShortArray, val cb: ShortArray, val cr: ShortArray)

class MergeReport(val frames: Int, val used: Float, val noise: Float)
class ZoomReport(val zoom: Float, val applied: Boolean, val scale: Float, val match: Float, val coverage: Float)

/**
 * Same-lens burst merge and lens-zoom fusion.
 *
 * Burst: every frame is aligned to the first with sub-pixel tile motion, then averaged. A frame is
 * ignored wherever it disagrees with the first one, so moving things come from a single frame.
 *
 * Lens zoom: a telephoto frame covers only the middle of the picture but samples it more finely.
 * Its fine detail replaces the main lens's fine detail where the two clearly show the same thing;
 * brightness and colour always stay with the main lens, so no edge or colour step appears.
 */
object BurstMerge {
    private const val TILE = 64

    // ---------------------------------------------------------------- planes
    private class Plane(val w: Int, val h: Int, val d: ByteArray) {
        fun half(): Plane {
            val nw = w / 2; val nh = h / 2
            val o = ByteArray(nw * nh)
            rows(nh) { y ->
                var i = 2 * y * w; var k = y * nw
                repeat(nw) {
                    o[k++] = (((d[i].toInt() and 255) + (d[i + 1].toInt() and 255) + (d[i + w].toInt() and 255) + (d[i + w + 1].toInt() and 255) + 2) shr 2).toByte()
                    i += 2
                }
            }
            return Plane(nw, nh, o)
        }
    }

    private fun rows(n: Int, body: (Int) -> Unit) = IntStream.range(0, n).parallel().forEach(body)

    private fun pyramid(f: YuvFrame): List<Plane> {
        val d = ByteArray(f.w * f.h)
        f.luma.duplicate().apply { position(0) }.get(d)
        val l = mutableListOf(Plane(f.w, f.h, d))
        while (min(l.last().w, l.last().h) >= 96) l += l.last().half()
        return l
    }

    private fun ssd(a: Plane, b: Plane, x0: Int, y0: Int, size: Int, dx: Int, dy: Int, step: Int): Float {
        var s = 0L; var n = 0
        val xa = max(max(0, x0), -dx); val xb = min(min(a.w, x0 + size), b.w - dx)
        var y = max(max(0, y0), -dy); val yb = min(min(a.h, y0 + size), b.h - dy)
        while (y < yb) {
            var i = y * a.w + xa; var j = (y + dy) * b.w + xa + dx
            for (x in xa until xb) {
                val e = (a.d[i++].toInt() and 255) - (b.d[j++].toInt() and 255)
                s += e * e
            }
            n += max(0, xb - xa); y += step
        }
        return if (n < size * size / (4 * step)) Float.MAX_VALUE else s.toFloat() / n
    }

    /** Per-tile motion from the first frame to another. */
    private class Flow(val gw: Int, val gh: Int, val tile: Int, val dx: FloatArray, val dy: FloatArray) {
        fun at(v: FloatArray, x: Float, y: Float): Float {
            val gx = (x / tile - 0.5f).coerceIn(0f, gw - 1f); val gy = (y / tile - 0.5f).coerceIn(0f, gh - 1f)
            val x0 = min(gx.toInt(), max(0, gw - 2)); val y0 = min(gy.toInt(), max(0, gh - 2))
            val x1 = min(x0 + 1, gw - 1); val y1 = min(y0 + 1, gh - 1)
            val fx = gx - x0; val fy = gy - y0
            return (v[y0 * gw + x0] * (1 - fx) + v[y0 * gw + x1] * fx) * (1 - fy) + (v[y1 * gw + x0] * (1 - fx) + v[y1 * gw + x1] * fx) * fy
        }
    }

    private fun parabola(l: Float, m: Float, r: Float): Float {
        val c = l - 2 * m + r
        return if (l == Float.MAX_VALUE || r == Float.MAX_VALUE || c <= 1e-3f) 0f else (0.5f * (l - r) / c).coerceIn(-0.6f, 0.6f)
    }

    private fun align(a: List<Plane>, b: List<Plane>): Flow {
        val top = a.size - 1
        var gx = 0; var gy = 0
        for (l in top downTo 0) {
            val r = if (l == top) 8 else 1
            val size = max(a[l].w, a[l].h)
            var best = Float.MAX_VALUE; val cx = gx * if (l == top) 1 else 2; val cy = gy * if (l == top) 1 else 2
            for (dy in cy - r..cy + r) for (dx in cx - r..cx + r) {
                val s = ssd(a[l], b[l], 0, 0, size, dx, dy, if (l < 2) 8 else 1)
                if (s < best) { best = s; gx = dx; gy = dy }
            }
        }
        val w = a[0].w; val h = a[0].h
        val gw = (w + TILE - 1) / TILE; val gh = (h + TILE - 1) / TILE
        val dxs = FloatArray(gw * gh); val dys = FloatArray(gw * gh); val conf = FloatArray(gw * gh)
        val start = min(2, top)
        rows(gw * gh) { t ->
            val tx = t % gw; val ty = t / gw
            var x = Math.floorDiv(gx, 1 shl start); var y = Math.floorDiv(gy, 1 shl start)
            for (l in start downTo 0) {
                val r = if (l == start) 3 else 1
                val sz = (TILE shr l) * 3 / 2; val px = (tx * TILE + TILE / 2 shr l) - sz / 2; val py = (ty * TILE + TILE / 2 shr l) - sz / 2
                val cx = x * if (l == start) 1 else 2; val cy = y * if (l == start) 1 else 2
                var best = Float.MAX_VALUE
                for (dy in cy - r..cy + r) for (dx in cx - r..cx + r) {
                    val s = ssd(a[l], b[l], px, py, sz, dx, dy, if (l == 0) 2 else 1)
                    if (s < best) { best = s; x = dx; y = dy }
                }
            }
            val sz = TILE * 3 / 2; val px = tx * TILE + TILE / 2 - sz / 2; val py = ty * TILE + TILE / 2 - sz / 2
            val c = ssd(a[0], b[0], px, py, sz, x, y, 1)
            val l = ssd(a[0], b[0], px, py, sz, x - 1, y, 1); val r = ssd(a[0], b[0], px, py, sz, x + 1, y, 1)
            val u = ssd(a[0], b[0], px, py, sz, x, y - 1, 1); val d = ssd(a[0], b[0], px, py, sz, x, y + 1, 1)
            dxs[t] = x + parabola(l, c, r); dys[t] = y + parabola(u, c, d)
            // How sharply the error rises around the minimum tells how trustworthy the tile is.
            val rise = if (l == Float.MAX_VALUE || r == Float.MAX_VALUE || u == Float.MAX_VALUE || d == Float.MAX_VALUE) 0f else min(l + r, u + d) / 2 - c
            conf[t] = (rise / (0.25f * c + 1f)).coerceIn(0f, 1f)
        }
        // Whole-frame affine motion from trustworthy tiles: hand shake, small roll and rolling shutter.
        val wt = conf.copyOf()
        var mx = floatArrayOf(gx.toFloat(), 0f, 0f); var my = floatArrayOf(gy.toFloat(), 0f, 0f)
        repeat(4) { pass ->
            if (wt.count { it > 0.05f } >= 6) {
                mx = fit(gw, gh, dxs, wt); my = fit(gw, gh, dys, wt)
                for (t in wt.indices) {
                    val e = max(abs(dxs[t] - plane(mx, t, gw, gh)), abs(dys[t] - plane(my, t, gw, gh)))
                    wt[t] = if (e > (if (pass == 0) 3f else 1f)) 0f else conf[t]
                }
            }
        }
        for (t in dxs.indices) {
            val ax = plane(mx, t, gw, gh); val ay = plane(my, t, gw, gh)
            val e = max(abs(dxs[t] - ax), abs(dys[t] - ay))
            val own = if (e < 0.4f) 0f else conf[t]
            dxs[t] = ax + (dxs[t] - ax) * own; dys[t] = ay + (dys[t] - ay) * own
        }
        return Flow(gw, gh, TILE, dxs, dys)
    }

    private fun plane(m: FloatArray, t: Int, gw: Int, gh: Int) = m[0] + m[1] * (t % gw - gw / 2f) + m[2] * (t / gw - gh / 2f)

    private fun fit(gw: Int, gh: Int, v: FloatArray, wt: FloatArray): FloatArray {
        val a = Array(3) { DoubleArray(4) }
        for (t in v.indices) {
            val p = doubleArrayOf(1.0, (t % gw - gw / 2f).toDouble(), (t / gw - gh / 2f).toDouble())
            for (i in 0..2) { for (j in 0..2) a[i][j] += wt[t] * p[i] * p[j]; a[i][3] += wt[t] * p[i] * v[t] }
        }
        for (i in 0..2) a[i][i] += 1e-6
        for (i in 0..2) {
            val q = a[i][i]
            for (j in i..3) a[i][j] /= q
            for (k in 0..2) if (k != i) { val f = a[k][i]; for (j in i..3) a[k][j] -= f * a[i][j] }
        }
        return FloatArray(3) { a[it][3].toFloat() }
    }

    // ---------------------------------------------------------------- burst
    /** Catmull-Rom weights: keeps detail that plain linear sampling would soften. */
    private fun cubic(f: Float, o: FloatArray) {
        val f2 = f * f; val f3 = f2 * f
        o[0] = -0.5f * f + f2 - 0.5f * f3; o[1] = 1 - 2.5f * f2 + 1.5f * f3
        o[2] = 0.5f * f + 2 * f2 - 1.5f * f3; o[3] = -0.5f * f2 + 0.5f * f3
    }

    fun merge(frames: List<YuvFrame>, report: (MergeReport) -> Unit = {}): Merged {
        val ref = frames[0]; val w = ref.w; val h = ref.h
        require(frames.all { it.w == w && it.h == h }) { "burst frames differ in size" }
        val pr = pyramid(ref); val refD = pr[0].d
        val others = frames.drop(1)
        val flows = ArrayList<Flow>(); val gains = FloatArray(others.size); val sig = Array(others.size) { FloatArray(9) }
        others.forEachIndexed { k, f ->
            val p = pyramid(f)
            flows += align(pr, p)
            val top = pr.size - 1
            val ma = pr[top].d.sumOf { it.toInt() and 255 }.toFloat(); val mb = p[top].d.sumOf { it.toInt() and 255 }.toFloat()
            gains[k] = (ma / max(1f, mb)).coerceIn(0.8f, 1.25f)
            sig[k] = noise(pr[0], p[0], flows[k], gains[k])
        }
        val y = ShortArray(w * h); val cb = ShortArray(w * h / 4); val cr = ShortArray(w * h / 4)
        val band = 64; val used = DoubleArray((h + band - 1) / band)
        rows(used.size) { b ->
            val y0 = b * band; val y1 = min(h, y0 + band); val pad = 3
            val p0 = max(0, y0 - pad); val p1 = min(h, y1 + pad); val n = p1 - p0
            val acc = FloatArray(n * w); val wt = FloatArray(n * w) { 1f }
            for (i in acc.indices) acc[i] = (refD[p0 * w + i].toInt() and 255).toFloat()
            val cy0 = y0 / 2; val cn = (y1 - y0) / 2; val cw = w / 2
            val ca = FloatArray(cn * cw); val cc = FloatArray(cn * cw); val cwt = FloatArray(cn * cw) { 1f }
            val cbuf = ByteArray(cn * w)
            ref.chroma.duplicate().apply { position(cy0 * w) }.get(cbuf)
            for (i in ca.indices) { ca[i] = (cbuf[2 * i].toInt() and 255).toFloat(); cc[i] = (cbuf[2 * i + 1].toInt() and 255).toFloat() }
            val warp = FloatArray(n * w); val diff = FloatArray(n * w); val fw = FloatArray(n * w)
            val kx = FloatArray(4); val ky = FloatArray(4); val fx = FloatArray(w); val fy = FloatArray(w)
            others.forEachIndexed { k, f ->
                val flow = flows[k]; val gain = gains[k]
                var lo = Float.MAX_VALUE; var hi = -Float.MAX_VALUE
                for (gy in max(0, p0 / TILE - 1)..min(flow.gh - 1, p1 / TILE + 1)) for (gx in 0 until flow.gw) {
                    val v = flow.dy[gy * flow.gw + gx]; lo = min(lo, v); hi = max(hi, v)
                }
                val s0 = floor(p0 + lo).toInt().coerceIn(0, h - 1).let { max(0, it - 3) }
                val s1 = min(h, max(s0 + 1, ceil(p1 + hi).toInt() + 4))
                val src = ByteArray((s1 - s0) * w)
                f.luma.duplicate().apply { position(s0 * w) }.get(src)
                for (yy in 0 until n) {
                    // Motion is smooth, so it is evaluated every 8 pixels and interpolated between.
                    var x = 0
                    while (x < w) {
                        val e = min(w, x + 8)
                        val ax = flow.at(flow.dx, x.toFloat(), (p0 + yy).toFloat()); val bx = flow.at(flow.dx, (x + 8).toFloat(), (p0 + yy).toFloat())
                        val ay = flow.at(flow.dy, x.toFloat(), (p0 + yy).toFloat()); val by = flow.at(flow.dy, (x + 8).toFloat(), (p0 + yy).toFloat())
                        for (q in x until e) { val t = (q - x) / 8f; fx[q] = ax + (bx - ax) * t; fy[q] = ay + (by - ay) * t }
                        x = e
                    }
                    for (q in 0 until w) {
                        val sx = q + fx[q]; val sy = p0 + yy + fy[q]
                        val ix = floor(sx).toInt(); val iy = floor(sy).toInt()
                        val o = yy * w + q
                        if (ix < 0 || iy < 0 || ix >= w - 1 || iy >= h - 1) { warp[o] = -1f; continue }
                        cubic(sx - ix, kx); cubic(sy - iy, ky)
                        var v = 0f
                        for (j in 0..3) {
                            val r = ((iy + j - 1).coerceIn(s0, s1 - 1) - s0) * w
                            val row = if (ix in 1..w - 3) {
                                val i = r + ix
                                kx[0] * (src[i - 1].toInt() and 255) + kx[1] * (src[i].toInt() and 255) + kx[2] * (src[i + 1].toInt() and 255) + kx[3] * (src[i + 2].toInt() and 255)
                            } else {
                                var s = 0f
                                for (i in 0..3) s += kx[i] * (src[r + (ix + i - 1).coerceIn(0, w - 1)].toInt() and 255)
                                s
                            }
                            v += ky[j] * row
                        }
                        warp[o] = max(0f, v * gain)
                    }
                }
                for (i in diff.indices) diff[i] = if (warp[i] < 0) 60f else warp[i] - (refD[p0 * w + i].toInt() and 255)
                boxAbs(diff, w, n, fw)
                val sg = sig[k]
                for (i in fw.indices) {
                    val l = (refD[p0 * w + i].toInt() and 255) / 32
                    val t = max(1.4f, 0.5f * sg[l]); val m = fw[i]
                    val q = if (warp[i] < 0) 0f else (1.5f - m / (2f * t)).coerceIn(0f, 1f)
                    fw[i] = q; acc[i] += q * max(0f, warp[i]); wt[i] += q
                }
                // Colour planes follow the same motion and the same trust, at half size.
                val c0 = max(0, floor(cy0 + lo / 2).toInt() - 1).coerceAtMost(h / 2 - 1); val c1 = min(h / 2, max(c0 + 1, ceil(cy0 + cn + hi / 2).toInt() + 2))
                val cs = ByteArray((c1 - c0) * w)
                f.chroma.duplicate().apply { position(c0 * w) }.get(cs)
                for (yy in 0 until cn) for (q in 0 until cw) {
                    val full = (yy * 2 + y0 - p0) * w + q * 2
                    val m = min(min(fw[full], fw[full + 1]), min(fw[full + w], fw[full + w + 1]))
                    if (m <= 0f) continue
                    val px = (q * 2).toFloat(); val py = (y0 + yy * 2).toFloat()
                    val sx = (q + flow.at(flow.dx, px, py) / 2).coerceIn(0f, cw - 1.001f); val sy = (cy0 + yy + flow.at(flow.dy, px, py) / 2).coerceIn(c0.toFloat(), max(c0.toFloat(), c1 - 1.001f))
                    val ix = sx.toInt(); val iy = sy.toInt(); val ax = sx - ix; val ay = sy - iy
                    val i = ((iy - c0) * cw + ix) * 2; val j = if (iy + 1 < c1) i + w else i
                    fun s(o: Int) = ((cs[i + o].toInt() and 255) * (1 - ax) + (cs[i + 2 + o].toInt() and 255) * ax) * (1 - ay) + ((cs[j + o].toInt() and 255) * (1 - ax) + (cs[j + 2 + o].toInt() and 255) * ax) * ay
                    val z = yy * cw + q
                    ca[z] += m * s(0); cc[z] += m * s(1); cwt[z] += m
                }
            }
            var u = 0.0
            for (i in acc.indices) acc[i] /= wt[i]
            for (yy in y0 until y1) {
                val r = (yy - p0) * w; val up = if (yy > p0) r - w else r; val dn = if (yy < p1 - 1) r + w else r
                for (x in 0 until w) {
                    val l = max(0, x - 1); val g = min(w - 1, x + 1); val v = acc[r + x]
                    // Undo the slight softening of resampling, only as far as the noise has really dropped.
                    val lap = v - (4 * v + 2 * (acc[r + l] + acc[r + g] + acc[up + x] + acc[dn + x]) + acc[up + l] + acc[up + g] + acc[dn + l] + acc[dn + g]) / 16f
                    val e = wt[r + x]; u += e
                    y[yy * w + x] = ((v + SHARPEN * (1 - 1 / e) * lap).coerceIn(0f, 255f) * 256f).toInt().toShort()
                }
            }
            used[b] = u
            for (i in ca.indices) { cb[cy0 * cw + i] = (ca[i] / cwt[i] * 256f).toInt().toShort(); cr[cy0 * cw + i] = (cc[i] / cwt[i] * 256f).toInt().toShort() }
        }
        report(MergeReport(frames.size, (used.sum() / (w.toDouble() * h)).toFloat(), sig.map { it.average() }.average().toFloat()))
        return Merged(w, h, y, cb, cr)
    }

    private const val SHARPEN = 0.55f

    /** Typical disagreement between two aligned frames for each brightness level, robust to movement. */
    private fun noise(a: Plane, b: Plane, f: Flow, gain: Float): FloatArray {
        val hist = Array(8) { IntArray(256) }
        val step = max(1, min(a.w, a.h) / 700)
        for (y in 4 until a.h - 4 step step) for (x in 4 until a.w - 4 step step) {
            val sx = (x + f.at(f.dx, x.toFloat(), y.toFloat())).roundToInt(); val sy = (y + f.at(f.dy, x.toFloat(), y.toFloat())).roundToInt()
            if (sx < 0 || sy < 0 || sx >= b.w || sy >= b.h) continue
            val p = a.d[y * a.w + x].toInt() and 255
            hist[p / 32][min(255, abs(p - ((b.d[sy * b.w + sx].toInt() and 255) * gain).toInt()))]++
        }
        val s = FloatArray(9)
        for (i in 0..7) {
            val n = hist[i].sum(); var c = 0; var m = 0
            if (n < 50) { s[i] = if (i > 0) s[i - 1] else 3f; continue }
            while (m < 255 && c + hist[i][m] < n / 2) c += hist[i][m++]
            s[i] = ((m + 0.5f) / 0.6745f).coerceIn(1f, 20f)
        }
        s[8] = s[7]
        return s
    }

    /** |mean of a 5x5 neighbourhood|: noise cancels out, real change does not. */
    private fun boxAbs(d: FloatArray, w: Int, h: Int, out: FloatArray) {
        val col = FloatArray(w)
        for (y in 0 until h) {
            col.fill(0f); val a = max(0, y - 2); val b = min(h - 1, y + 2)
            for (yy in a..b) for (x in 0 until w) col[x] += d[yy * w + x]
            var s = 0f
            for (x in 0..min(1, w - 1)) s += col[x]
            for (x in 0 until w) {
                if (x + 2 < w) s += col[x + 2]
                if (x - 3 >= 0) s -= col[x - 3]
                out[y * w + x] = abs(s) / ((b - a + 1) * (min(w - 1, x + 2) - max(0, x - 2) + 1))
            }
        }
    }

    // ---------------------------------------------------------------- lens zoom
    /** Float image with clamped bilinear sampling. */
    private class F(val w: Int, val h: Int, val d: FloatArray = FloatArray(w * h)) {
        fun at(x: Float, y: Float): Float {
            val cx = x.coerceIn(0f, w - 1.001f); val cy = y.coerceIn(0f, h - 1.001f)
            val ix = cx.toInt(); val iy = cy.toInt(); val fx = cx - ix; val fy = cy - iy; val i = iy * w + ix
            return (d[i] * (1 - fx) + d[i + 1] * fx) * (1 - fy) + (d[i + w] * (1 - fx) + d[i + w + 1] * fx) * fy
        }
        fun half(): F {
            val o = F(w / 2, h / 2)
            for (y in 0 until o.h) for (x in 0 until o.w) { val i = 2 * y * w + 2 * x; o.d[y * o.w + x] = (d[i] + d[i + 1] + d[i + w] + d[i + w + 1]) / 4 }
            return o
        }
        fun blur(r: Int): F {   // two box passes, close to a Gaussian
            var s = this
            repeat(2) { s = s.boxH(r).boxV(r) }
            return s
        }
        fun boxH(r: Int): F {
            val o = F(w, h); val src = d
            rows(h) { y ->
                var s = 0f; val q = y * w
                for (x in -r..r) s += src[q + x.coerceIn(0, w - 1)]
                for (x in 0 until w) { o.d[q + x] = s / (2 * r + 1); s += src[q + min(w - 1, x + r + 1)] - src[q + max(0, x - r)] }
            }
            return o
        }
        fun boxV(r: Int): F {
            val o = F(w, h); val src = d; val n = 32
            rows((w + n - 1) / n) { c ->
                val a = c * n; val b = min(w, a + n); val s = FloatArray(b - a)
                for (y in -r..r) for (x in a until b) s[x - a] += src[y.coerceIn(0, h - 1) * w + x]
                for (y in 0 until h) for (x in a until b) {
                    o.d[y * w + x] = s[x - a] / (2 * r + 1)
                    s[x - a] += src[min(h - 1, y + r + 1) * w + x] - src[max(0, y - r) * w + x]
                }
            }
            return o
        }
    }

    /** Correlation of a (window) with b sampled at scale s and offset (dx, dy) about the centres. */
    private fun ncc(a: F, b: F, s: Float, dx: Float, dy: Float, x0: Int, y0: Int, x1: Int, y1: Int, step: Int = 1): Float {
        var n = 0; var sa = 0.0; var sb = 0.0; var aa = 0.0; var bb = 0.0; var ab = 0.0
        var y = y0
        while (y < y1) {
            var x = x0
            while (x < x1) {
                val p = a.d[y * a.w + x]; val q = b.at(b.w / 2f + (x - a.w / 2f) * s + dx, b.h / 2f + (y - a.h / 2f) * s + dy)
                n++; sa += p; sb += q; aa += p * p; bb += q * q; ab += p * q
                x += step
            }
            y += step
        }
        val va = aa - sa * sa / n; val vb = bb - sb * sb / n
        return if (va < 1e-3 * n || vb < 1e-3 * n) 0f else ((ab - sa * sb / n) / sqrt(va * vb)).toFloat()
    }

    /**
     * Adds the finer detail of zoomed frames to the middle of a merged picture. All frames in one call
     * must come from the same zoom; they are merged first, which also removes the telephoto's own noise.
     */
    fun fuseZoom(base: Merged, tele: List<YuvFrame>, zoom: Float): ZoomReport {
        val none = ZoomReport(zoom, false, 1f, 0f, 0f)
        if (tele.isEmpty() || zoom < 1.4f) return none
        val t = merge(tele)
        val tw = t.w; val th = t.h; val z = base.w.toFloat() / tw * zoom     // tele pixels per base pixel, both ways
        val per = zoom * tw / base.w
        val rw = (base.w / zoom).toInt() / 2 * 2; val rh = (base.h / zoom).toInt() / 2 * 2
        if (min(rw, rh) < 96 || z <= 0f) return none
        val ox = (base.w - rw) / 2; val oy = (base.h - rh) / 2
        val a = F(rw, rh)
        rows(rh) { y -> for (x in 0 until rw) a.d[y * rw + x] = (base.y[(oy + y) * base.w + ox + x].toInt() and 0xFFFF) / 256f }
        fun teleAt(cx: Float, cy: Float, k: Int): Float {      // average over one base pixel's footprint
            var s = 0f
            for (j in 0 until k) for (i in 0 until k) {
                val x = (cx + ((i + 0.5f) / k - 0.5f) * per).coerceIn(0f, tw - 1.001f); val y = (cy + ((j + 0.5f) / k - 0.5f) * per).coerceIn(0f, th - 1.001f)
                val ix = x.toInt(); val iy = y.toInt(); val fx = x - ix; val fy = y - iy; val q = iy * tw + ix
                fun v(o: Int) = (t.y[o].toInt() and 0xFFFF).toFloat()
                s += (v(q) * (1 - fx) + v(q + 1) * fx) * (1 - fy) + (v(q + tw) * (1 - fx) + v(q + tw + 1) * fx) * fy
            }
            return s / (k * k * 256f)
        }
        val taps = ceil(per).toInt().coerceIn(1, 8)
        val b = F(rw, rh)
        rows(rh) { y -> for (x in 0 until rw) b.d[y * rw + x] = teleAt(tw / 2f + (x + 0.5f - rw / 2f) * per - 0.5f, th / 2f + (y + 0.5f - rh / 2f) * per - 0.5f, taps) }

        // Lenses never line up exactly: find scale and offset, coarse to fine.
        val pa = mutableListOf(a); val pb = mutableListOf(b)
        while (min(pa.last().w, pa.last().h) >= 96) { pa += pa.last().half(); pb += pb.last().half() }
        var scale = 1f; var dx = 0f; var dy = 0f; var score = -1f
        val top = pa.size - 1
        run {
            val p = pa[top]; val q = pb[top]; val m = min(p.w, p.h) / 8; val r = max(3, min(p.w, p.h) / 9)
            val cand = (-8..8).toList().parallelStream().map { si ->
                val s = 1f + si * 0.01f; var bst = floatArrayOf(-1f, s, 0f, 0f)
                for (j in -r..r) for (i in -r..r) { val c = ncc(p, q, s, i.toFloat(), j.toFloat(), m, m, p.w - m, p.h - m); if (c > bst[0]) bst = floatArrayOf(c, s, i.toFloat(), j.toFloat()) }
                bst
            }.reduce { u, v -> if (v[0] > u[0]) v else u }.get()
            score = cand[0]; scale = cand[1]; dx = cand[2]; dy = cand[3]
        }
        for (l in top downTo 0) {
            if (l < top) { dx *= 2; dy *= 2 }
            val p = pa[l]; val q = pb[l]; val m = min(p.w, p.h) / 8; val st = max(1, min(p.w, p.h) / 160)
            var h = 1f; var hs = 0.01f / (1 shl (top - l))
            score = ncc(p, q, scale, dx, dy, m, m, p.w - m, p.h - m, st)
            repeat(8) {
                var moved = false
                for (c in arrayOf(floatArrayOf(h, 0f, 0f), floatArrayOf(-h, 0f, 0f), floatArrayOf(0f, h, 0f), floatArrayOf(0f, -h, 0f), floatArrayOf(0f, 0f, hs), floatArrayOf(0f, 0f, -hs))) {
                    val v = ncc(p, q, scale + c[2], dx + c[0], dy + c[1], m, m, p.w - m, p.h - m, st)
                    if (v > score) { score = v; dx += c[0]; dy += c[1]; scale += c[2]; moved = true }
                }
                if (!moved) { h /= 2; hs /= 2 }
            }
        }
        if (score < 0.85f) return ZoomReport(zoom, false, scale, score, 0f)

        // Parallax: nearby things shift differently, so each tile gets its own small correction.
        val tile = 48; val gw = (rw + tile - 1) / tile; val gh = (rh + tile - 1) / tile
        val fx = FloatArray(gw * gh); val fy = FloatArray(gw * gh)
        rows(gw * gh) { i ->
            val x0 = max(0, (i % gw) * tile - 8); val y0 = max(0, (i / gw) * tile - 8); val x1 = min(rw, x0 + tile + 16); val y1 = min(rh, y0 + tile + 16)
            var bx = 0f; var by = 0f; val zero = ncc(a, b, scale, dx, dy, x0, y0, x1, y1, 2); var bs = zero; var h = 2f
            while (h >= 0.12f) {
                var moved = false
                for (c in arrayOf(h to 0f, -h to 0f, 0f to h, 0f to -h)) {
                    if (abs(bx + c.first) > 6 || abs(by + c.second) > 6) continue
                    val v = ncc(a, b, scale, dx + bx + c.first, dy + by + c.second, x0, y0, x1, y1, 2)
                    if (v > bs + 0.0005f) { bs = v; bx += c.first; by += c.second; moved = true }
                }
                if (!moved) h /= 2
            }
            if (bs > zero + 0.004f) { fx[i] = bx; fy[i] = by }
        }
        val flow = Flow(gw, gh, tile, fx, fy)
        val c = F(rw, rh)
        rows(rh) { y -> for (x in 0 until rw) {
            val ux = rw / 2f + (x - rw / 2f) * scale + dx + flow.at(flow.dx, x.toFloat(), y.toFloat()); val uy = rh / 2f + (y - rh / 2f) * scale + dy + flow.at(flow.dy, x.toFloat(), y.toFloat())
            c.d[y * rw + x] = if (ux < 0 || uy < 0 || ux > rw - 1 || uy > rh - 1) -1f else teleAt(tw / 2f + (ux + 0.5f - rw / 2f) * per - 0.5f, th / 2f + (uy + 0.5f - rh / 2f) * per - 0.5f, taps)
        } }
        val valid = F(rw, rh)
        for (i in c.d.indices) if (c.d[i] < 0) c.d[i] = a.d[i] else valid.d[i] = 1f

        // Fine detail = picture minus its local average. Compare the two lenses window by window.
        val la = a.blur(2); val lc = c.blur(2)
        val ha = F(rw, rh); val hc = F(rw, rh)
        for (i in a.d.indices) { ha.d[i] = a.d[i] - la.d[i]; hc.d[i] = (c.d[i] - lc.d[i]) * ((la.d[i] + 2) / (lc.d[i] + 2)).coerceIn(0.4f, 2.5f) }      // lenses differ in brightness
        fun prod(p: F, q: F) = F(rw, rh).also { o -> for (i in o.d.indices) o.d[i] = p.d[i] * q.d[i] }.blur(4)
        val ab = prod(ha, hc); val aa = prod(ha, ha); val cc = prod(hc, hc); val vs = valid.blur(6)
        var on = 0.0
        val edge = min(rw, rh) * 0.06f
        for (y in 0 until rh) for (x in 0 until rw) {
            val i = y * rw + x
            val corr = ab.d[i] / sqrt(aa.d[i] * cc.d[i] + 1e-3f)
            val border = (min(min(x, rw - 1 - x), min(y, rh - 1 - y)) / edge).coerceIn(0f, 1f)
            // Agreement must beat noise, and the telephoto must really carry more detail than the main lens.
            val agree = ((corr - 0.55f) / 0.3f).coerceIn(0f, 1f)
            val finer = ((sqrt(cc.d[i] / (aa.d[i] + 0.05f)) - 0.95f) / 0.15f).coerceIn(0f, 1f)
            val g = agree * agree * (3 - 2 * agree) * finer * border * ((vs.d[i] - 0.9f) * 10).coerceIn(0f, 1f)
            on += g
            val limit = 2.2f * sqrt(aa.d[i]) + 1f      // no halo stronger than the scene supports
            val v = a.d[i] + g * (hc.d[i].coerceIn(-3f * limit, 3f * limit) - ha.d[i])
            base.y[(oy + y) * base.w + ox + x] = (v.coerceIn(0f, 255f) * 256f).toInt().toShort()
        }
        val cover = (on / (rw.toDouble() * rh)).toFloat()
        return ZoomReport(zoom, cover > 0.01f, scale, score, cover)
    }

    // ---------------------------------------------------------------- output
    /** Writes the merge upright as 16-bit RGB (full-range BT.601, the camera's own YUV definition). */
    fun writeUpright(m: Merged, exif: Int, create: (w: Int, h: Int) -> Rgb48File): Rgb48File {
        val swap = Orientation.swapsAxes(exif); val ow = if (swap) m.h else m.w; val oh = if (swap) m.w else m.h
        val out = create(ow, oh); val cw = m.w / 2; val ch = m.h / 2
        rows(oh) { y ->
            val row = ShortArray(ow * 3)
            for (x in 0 until ow) {
                val p = Orientation.toStored(exif, x, y, m.w, m.h); val sx = p.toInt(); val sy = (p shr 32).toInt()
                val l = (m.y[sy * m.w + sx].toInt() and 0xFFFF) / 256f
                val cx = ((sx - 0.5f) / 2).coerceIn(0f, cw - 1.001f); val cy = ((sy - 0.5f) / 2).coerceIn(0f, ch - 1.001f)
                val ix = cx.toInt(); val iy = cy.toInt(); val fx = cx - ix; val fy = cy - iy; val i = iy * cw + ix
                fun s(d: ShortArray) = (((d[i].toInt() and 0xFFFF) * (1 - fx) + (d[i + 1].toInt() and 0xFFFF) * fx) * (1 - fy) + ((d[i + cw].toInt() and 0xFFFF) * (1 - fx) + (d[i + cw + 1].toInt() and 0xFFFF) * fx) * fy) / 256f - 128f
                val u = s(m.cb); val v = s(m.cr)
                row[x * 3] = to16(l + 1.402f * v); row[x * 3 + 1] = to16(l - 0.344136f * u - 0.714136f * v); row[x * 3 + 2] = to16(l + 1.772f * u)
            }
            out.writeRow(y, row)
        }
        return out
    }

    private fun to16(v: Float): Short = (v.coerceIn(0f, 255f) * 257f + 0.5f).toInt().toShort()
}
