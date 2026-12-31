package com.iamsandeshk.kesar.ui

import android.graphics.Bitmap
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.unit.Dp
import kotlin.math.*

/** Where the room light comes from, seen on the screen (y points down). Every metal part shares it. */
val RestLight = Offset(-.4f, -.85f)
/** Follows the tilt of the phone. Read it only while drawing, so that a tilt never rebuilds the screen. */
val LocalLight = staticCompositionLocalOf<State<Offset>> { mutableStateOf(RestLight) }

/** Gravity (as the sensor gives it) to light: the light stays above the world while the phone turns under it. */
fun lightFrom(x: Float, y: Float): Offset {
    val gx = (x / 9.81f).coerceIn(-1f, 1f); val gy = (y / 9.81f).coerceIn(-1f, 1f); val flat = 1 - hypot(gx, gy).coerceAtMost(1f)
    val l = Offset(gx * 1.15f + RestLight.x * (.45f + .55f * flat), -gy * .8f + RestLight.y * (.15f + .85f * flat)); val n = l.getDistance()
    return if (n > 1f) l / n else l
}

private fun Offset.unit(): Offset { val n = getDistance(); return if (n < .05f) Offset(0f, -1f) else this / n }
private fun Offset.turned(deg: Float): Offset {
    val a = Math.toRadians(deg.toDouble()); val c = cos(a).toFloat(); val s = sin(a).toFloat()
    return Offset(x * c - y * s, x * s + y * c)
}

private fun along(l: Offset, c: Offset, r: Float, vararg stops: Pair<Float, Color>) = Brush.linearGradient(*stops, start = c + l.unit() * r, end = c - l.unit() * r)
private fun DrawScope.sweep(l: Offset, r: Float, c: Offset, strength: Float) {
    val u = l.unit(); fun w(a: Float) = Color.White.copy(alpha = a * strength)
    fun k(a: Float) = Color.Black.copy(alpha = a * strength)
    rotate(Math.toDegrees(atan2(u.y, u.x).toDouble()).toFloat(), c) {
        drawCircle(Brush.sweepGradient(0f to w(.42f), .05f to w(.2f), .13f to w(.03f), .25f to k(.22f), .4f to w(.02f), .46f to w(.12f), .5f to w(.24f), .54f to w(.12f), .6f to w(.02f), .75f to k(.22f), .87f to w(.03f), .95f to w(.2f), 1f to w(.42f), center = c), r, c)
    }
}
private fun DrawScope.shadow(l: Offset, c: Offset, r: Float, lift: Float, alpha: Float = .8f) {
    val o = c + Offset(-l.x * lift * .8f, lift * .75f); val big = r + lift * 1.5f
    drawCircle(Brush.radialGradient(r * .82f / big to Color.Black.copy(alpha = alpha), ((r + lift * .5f) / big).coerceAtMost(.97f) to Color.Black.copy(alpha = alpha * .4f), 1f to Color.Transparent, center = o, radius = big), big, o)
}

/** A knob turned on a lathe: shadow, side wall, polished chamfer, groove and brushed face. */
fun DrawScope.lathed(l: Offset, down: Float, c: Offset = center, r: Float = size.minDimension / 2, light: Color = Color(0xFF5E636A), dark: Color = Color(0xFF232528)) {
    val h = r * .13f * (1 - down * .8f)
    shadow(l, c, r, r * .34f * (1 - down * .7f))
    for (i in 4 downTo 1) drawCircle(lerp(Color(0xFF26282B), Color(0xFF08090A), i / 4f), r, c + Offset(0f, h * i / 4))
    drawCircle(along(l, c, r, 0f to Color(0xFFC9CED4), .22f to Color(0xFF7C8289), .55f to Color(0xFF33363A), .85f to Color(0xFF17191B), 1f to Color(0xFF3A3D41)), r, c)
    drawCircle(along(l, c, r, 0f to Color(0xFF111214), 1f to Color(0xFF63686E)), r * .895f, c)
    drawCircle(along(l, c, r, 0f to light, .5f to lerp(light, dark, .62f), 1f to dark), r * .86f, c)
    sweep(l, r * .86f, c, .62f)
    for (k in 1..3) drawCircle(Color(0x12000000), r * (.86f - k * .17f), c, style = Stroke(1f))
}

@Composable
fun Modifier.roundKnob(light: Color = Color(0xFF5E636A), down: () -> Float = { 0f }): Modifier { val l = LocalLight.current; return apart().drawBehind { lathed(l.value, down().coerceIn(0f, 1f), light = light) } }

/** Its own drawing layer: a part that moves does not redraw its neighbours. */
fun Modifier.apart() = graphicsLayer { }

/** A polished frame around something set into the body. */
@Composable
fun Modifier.trim(corner: Dp, width: Dp): Modifier {
    val light = LocalLight.current
    return apart().drawBehind {
        val w = width.toPx(); val l = light.value; val c = corner.toPx()
        drawRoundRect(along(l, center, size.maxDimension / 2, 0f to Color(0xFFA9AFB6), .3f to Color(0xFF54585E), .6f to Color(0xFF1D1F21), 1f to Color(0xFF6A6F75)), Offset(-w, -w), Size(size.width + 2 * w, size.height + 2 * w), CornerRadius(c + w))
        drawRoundRect(Color(0xFF0A0B0C), Offset(-w * .3f, -w * .3f), Size(size.width + w * .6f, size.height + w * .6f), CornerRadius(c + w * .3f))
    }
}

private val grain by lazy {
    val n = 128; val r = java.util.Random(7)
    ShaderBrush(ImageShader(Bitmap.createBitmap(IntArray(n * n) { val v = r.nextGaussian(); val a = (abs(v) * 7).toInt().coerceAtMost(24); (a shl 24) or if (v > 0) 0xFFFFFF else 0 }, n, n, Bitmap.Config.ARGB_8888).asImageBitmap(), TileMode.Repeated, TileMode.Repeated))
}

/** Bead-blasted graphite: fine grain and one soft pool of light. */
@Composable
fun Modifier.body(alone: Boolean = false): Modifier {
    val light = LocalLight.current
    // Alone (nothing inside it), it is kept as a finished picture until the light moves.
    return (if (alone) this.graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen } else this).drawBehind {
        val l = light.value
        drawRect(Brush.verticalGradient(0f to Color(0xFF36393D), .5f to Color(0xFF292B2E), 1f to Color(0xFF1D1E20)))
        val at = Offset(size.width * (.5f + l.x * .75f), size.height * (.5f + l.y * .62f))
        drawRect(Brush.radialGradient(0f to Color(0x30FFFFFF), .45f to Color(0x12FFFFFF), 1f to Color.Transparent, center = at, radius = size.maxDimension * .62f))
        drawRect(grain)
    }
}

// ------------------------------------------------------------------ gears
private const val ROOT = .26f; private const val RISE = .40f; private const val FALL = .86f        // parts of one tooth pitch

private fun gear(c: Offset, tip: Float, root: Float, teeth: Int) = Path().apply {
    val p = 2 * PI.toFloat() / teeth; fun at(a: Float, r: Float) = Offset(c.x + r * sin(a), c.y - r * cos(a))
    for (i in 0 until teeth) {
        val s = (i - (RISE + FALL) / 2) * p
        for ((k, f) in listOf(0f, ROOT, RISE, FALL).withIndex()) { val o = at(s + f * p, if (k < 2) root else tip); if (i == 0 && k == 0) moveTo(o.x, o.y) else lineTo(o.x, o.y) }
    }
    close()
}

/** A cut gear with a brushed cap; [turn] in degrees. Only the teeth and the pointer turn, the reflections stay with the light. */
@Composable
fun Modifier.gearKnob(teeth: Int, light: State<Offset>, turn: () -> Float): Modifier = apart().drawWithCache {
    val c = Offset(size.width / 2, size.height / 2); val r = size.minDimension / 2; val root = r * .885f; val path = gear(c, r, root, teeth); val high = r * .15f
    onDrawBehind {
        val l = light.value; val t = turn(); val inner = l.turned(-t)
        shadow(l, c, r * .97f, r * .3f, .85f)
        for (i in 5 downTo 0) translate(0f, high * i / 5) { rotate(t, c) { drawPath(path, if (i == 0) along(inner, c, r, 0f to Color(0xFF999FA6), .4f to Color(0xFF565B61), 1f to Color(0xFF26282B)) else SolidColor(lerp(Color(0xFF2E3134), Color(0xFF070808), i / 5f))) } }
        val p = 360f / teeth; val u = l.unit()
        for (i in 0 until teeth) for (side in 0..1) {                                   // the two flanks of each tooth catch the light in turn
            val f = if (side == 0) (ROOT + RISE) / 2 else (FALL + 1) / 2; val a = Math.toRadians((t + (i - (RISE + FALL) / 2 + f) * p).toDouble()); val n = a + if (side == 0) -1.1 else 1.1
            val lit = (sin(n) * u.x - cos(n) * u.y).toFloat(); val d = Offset(sin(a).toFloat(), -cos(a).toFloat())
            drawLine(if (lit > 0) Color.White.copy(alpha = lit * .62f) else Color.Black.copy(alpha = -lit * .6f), c + d * (root * 1.005f), c + d * (r * .985f), r * .022f)
        }
        // Stepped cap
        drawCircle(Color(0x73000000), r * .845f, c)
        drawCircle(along(l, c, r * .82f, 0f to Color(0xFFD5D9DE), .25f to Color(0xFF7B8087), .6f to Color(0xFF2E3134), 1f to Color(0xFF4A4E53)), r * .82f, c)
        drawCircle(along(l, c, r * .76f, 0f to Color(0xFF0C0D0E), 1f to Color(0xFF5C6167)), r * .765f, c)
        drawCircle(along(l, c, r * .74f, 0f to Color(0xFF62676E), .5f to Color(0xFF3A3D41), 1f to Color(0xFF26282B)), r * .735f, c)
        sweep(l, r * .735f, c, .8f)
        for (k in 1..6) drawCircle(Color(0x14000000), r * (.735f - k * .1f), c, style = Stroke(1f))
        rotate(t, c) {
            val a = Offset(c.x, c.y - r * .62f); val b = Offset(c.x, c.y - r * .4f)
            drawCircle(Brush.radialGradient(listOf(Amber.copy(alpha = .38f), Color.Transparent), (a + b) / 2f, r * .3f), r * .3f, (a + b) / 2f)
            drawLine(Color(0xFF0A0A0A), a, b, r * .15f, StrokeCap.Round); drawLine(Amber, a, b, r * .085f, StrokeCap.Round); drawLine(Color(0xFFFFE0A8), a, a + Offset(0f, r * .06f), r * .035f, StrokeCap.Round)
        }
    }
}

/** A spur gear lying on its side, seen through a slot. [at] counts detents; two teeth pass per detent, and every tenth detent carries a paint dot. */
fun DrawScope.drum(at: Float, pitch: Float, l: Offset, held: Float) {
    val w = size.width; val h = size.height; val mid = w / 2; val r = w / 2 * 1.03f; val step = pitch / r / 2; val turn = at * pitch / r
    val sun = asin((l.x * .85f).coerceIn(-.9f, .9f)); val low = .95f; val swell = h * .15f
    fun x(a: Float, rr: Float = 1f) = mid + r * rr * sin(a)
    fun shade(n: Float, gain: Float = 1f): Color {
        val d = cos(n - sun).coerceAtLeast(0f); val v = (.09f + .5f * d + .5f * d.pow(10)) * gain
        return if (v < .75f) lerp(Color(0xFF060708), Color(0xFF969CA4), v / .75f) else lerp(Color(0xFF969CA4), Color(0xFFDDE1E5), ((v - .75f) / .3f).coerceIn(0f, 1f))
    }
    drawRect(Color(0xFF030303))
    val first = floor((turn - PI.toFloat() / 2) / step).toInt(); val last = ceil((turn + PI.toFloat() / 2) / step).toInt()
    val face = Path()
    for (k in (first..last).sortedByDescending { abs(it * step - turn) }) {
        val a = k * step - turn; if (cos(a) < .06f) continue
        val edge = cos(a).coerceIn(0f, 1f).pow(.5f); val top = h * .05f + swell * (1 - cos(a)); val bottom = h - top                    // nearer teeth look taller
        val x0 = x(a - step * .29f); val x1 = x(a + step * .29f); val f0 = x(a - step * .42f, low); val f1 = x(a + step * .42f, low); val cut = h * .075f; val inn = h * .035f
        fun side(xa: Float, xb: Float, c: Color) {                                                                                     // sloping flank from the tooth down into the gap
            if (abs(xb - xa) < .4f) return
            face.rewind(); face.moveTo(xa, top + cut); face.lineTo(xb, top + cut + inn * 1.6f); face.lineTo(xb, bottom - cut - inn * 1.6f); face.lineTo(xa, bottom - cut); face.close(); drawPath(face, c)
        }
        if (f0 < x0) side(x0, f0, shade(a - .8f, .42f * edge)); if (f1 > x1) side(x1, f1, shade(a + .8f, .3f * edge))
        val w1 = x1 - x0; val c = shade(a, edge); val round = CornerRadius(min(w1 * .42f, h * .09f))
        // Plain colours only: a gradient per tooth would mean dozens of new shaders in every frame.
        val tall = bottom - top; val rim = max(1f, w1 * .1f)
        drawRoundRect(lerp(c, Color.Black, .55f), Offset(x0, top), Size(w1, tall), round)                                                    // far edge
        if (w1 > 3f) {
            drawRoundRect(lerp(c, Color.White, .36f * edge), Offset(x0, top), Size(w1 - rim, tall), round)                                  // near edge
            drawRoundRect(lerp(c, Color.Black, .1f), Offset(x0 + rim, top + h * .012f), Size(w1 - rim * 2.6f, tall - h * .012f), round)
            drawRoundRect(c, Offset(x0 + rim, top + h * .012f), Size((w1 - rim * 2.6f) * .62f, tall - h * .012f), round)
        }
        if (Math.floorMod(k, 20) == 0) { val o = Offset(x0 + w1 * .2f, h * .43f); val z = Size(w1 * .6f, h * .14f); drawOval(Color(0x99000000), o - Offset(0f, h * .012f), z); drawOval(Amber.copy(alpha = edge), o, z) }
    }
    drawRect(Brush.horizontalGradient(0f to Color(0xD9000000), .14f to Color(0x40000000), .3f to Color.Transparent, .7f to Color.Transparent, .86f to Color(0x40000000), 1f to Color(0xD9000000)))
    drawRect(Brush.verticalGradient(0f to Color(0x99000000), .05f to Color(0x40FFFFFF), .1f to Color(0x1FFFFFFF), .2f to Color.Transparent, .78f to Color.Transparent, .9f to Color(0x73000000), 1f to Color(0xD9000000)))
    if (held > 0f) drawRect(Brush.radialGradient(listOf(Amber.copy(alpha = .2f * held), Color.Transparent), Offset(mid, h / 2), h * 1.2f))
}

/** The shutter: a polished collar and a dished ceramic key on a visible stem. */
fun DrawScope.shutterKey(l: Offset, down: Float, hot: Float) {
    val c = center; val r = size.minDimension / 2; val p = down.coerceIn(0f, 1.1f)
    drawCircle(along(l, c, r, 0f to Color(0xFFD9DDE2), .25f to Color(0xFF7A8087), .6f to Color(0xFF25272A), 1f to Color(0xFF6D7279)), r, c); sweep(l, r, c, .7f)
    drawCircle(along(l, c, r, 0f to Color(0xFF030303), 1f to Color(0xFF3C4045)), r * .9f, c); drawCircle(Color(0xFF080909), r * .875f, c)
    val k = r * .765f * (1 - p * .03f); val lift = r * .1f * (1 - p)
    val top = c - Offset(0f, lift * .55f); shadow(l, top, k, r * .16f * (1 - p * .6f), .9f)
    val white = lerp(Color(0xFFF7F2E8), Color(0xFFFF9C8B), hot); val mid = lerp(Color(0xFFC9C4BA), Coral, hot); val deep = lerp(Color(0xFF79756D), Color(0xFF9A3222), hot)
    for (i in 12 downTo 1) drawCircle(lerp(deep, Color(0xFF1D1B18), i / 13f), k, top + Offset(0f, lift * 1.5f * i / 12))
    drawCircle(along(l, top, k, 0f to white, .5f to mid, 1f to deep), k, top)
    drawCircle(along(l, top, k * .86f, 0f to lerp(mid, deep, .55f), .5f to mid, 1f to white), k * .86f, top)                  // the dish is lit from the other side
    drawCircle(Brush.radialGradient(listOf(Color.Black.copy(alpha = .1f + .12f * p.coerceAtMost(1f)), Color.Transparent), top + l * (k * .22f), k * .8f), k * .84f, top)
    val u = Math.toDegrees(atan2(l.y, l.x).toDouble()).toFloat()
    drawArc(Color.White.copy(alpha = .75f), u - 34, 68f, false, top - Offset(k * .93f, k * .93f), Size(k * 1.86f, k * 1.86f), style = Stroke(k * .035f, cap = StrokeCap.Round))
}
