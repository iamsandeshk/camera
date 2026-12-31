package com.iamsandeshk.kesar.ui

import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.*
import com.iamsandeshk.kesar.data.Flash
import com.iamsandeshk.kesar.feel.Cue
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.*

/** Three-way slide switch: tap a side or drag the cap. */
@Composable
fun FlashSwitch(flash: Flash, u: Dp, onChange: (Flash) -> Unit) {
    val feel = LocalFeel.current; val change by rememberUpdatedState(onChange); val now by rememberUpdatedState(flash)
    val pos by animateFloatAsState(flash.ordinal / 2f, spring(.5f, 420f), label = "flash"); val shape = RoundedCornerShape(50)
    Box(Modifier.size(u * 128, u * 42).trim(u * 21, u * 1.4f).pit(shape)
        .semantics { contentDescription = "Flash"; stateDescription = listOf("Off", "Auto", "On")[flash.ordinal]; role = Role.Switch; onClick { change(Flash.entries[(now.ordinal + 1) % 3]); true } }
        .pointerInput(Unit) {
            awaitEachGesture {
                val d = awaitFirstDown(); d.consume()
                fun at(x: Float) { val f = Flash.entries[(x / size.width * 3).toInt().coerceIn(0, 2)]; if (f != now) { feel.play(Cue.SWITCH); change(f) } }
                at(d.position.x)
                while (true) { val e = awaitPointerEvent().changes.first(); if (!e.pressed) break; at(e.position.x); e.consume() }
            }
        }) {
        Canvas(Modifier.fillMaxSize().padding(u * 3)) {
            val w = size.height + (size.width - size.height) * pos.coerceIn(0f, 1f)
            if (pos > .02f) drawRoundRect(Brush.verticalGradient(listOf(Color(0xFFC97708), Amber, Color(0xFFFFC566))), size = Size(w, size.height), cornerRadius = CornerRadius(size.height / 2), alpha = (pos * 6).coerceIn(0f, 1f))
        }
        Row(Modifier.fillMaxSize().padding(horizontal = u * 9), Arrangement.SpaceBetween, Alignment.CenterVertically) {
            listOf("Off", "Auto", "On").forEachIndexed { i, s -> Label(s, Modifier.width(u * 32), (u.value * 13).sp, if (pos * 2 > i + .4f) Color(0xFF2A1B00) else Quiet, true, align = TextAlign.Center, lines = 1) }
        }
        Box(Modifier.graphicsLayer { translationX = (u * 3).toPx() + (u * 86).toPx() * pos; translationY = (u * 3).toPx() }.size(u * 36).roundKnob(), Alignment.Center) {
            Label(listOf("Off", "Auto", "On")[flash.ordinal], size = (u.value * 11.5f).sp, bold = true, color = if (flash == Flash.OFF) Ink else Amber, lines = 1)
        }
    }
}

/** Where the filter wheel stands while it rolls, for whoever shows the names. */
class Rolling { var at by mutableFloatStateOf(0f); var live by mutableStateOf(false) }

/** A gear seen from the side: one detent per filter, with inertia. A tap on either end moves one filter. */
@Composable
fun FilterWheel(index: Int, count: Int, name: String, modifier: Modifier, u: Dp, rolling: Rolling? = null, on: Boolean = true, onCentre: () -> Unit = {}, onIndex: (Int) -> Unit) {
    val light = LocalLight.current; val feel = LocalFeel.current; val scope = rememberCoroutineScope(); val change by rememberUpdatedState(onIndex); val centre by rememberUpdatedState(onCentre)
    val pos = remember { Animatable(index.toFloat()) }; var held by remember { mutableStateOf(false) }; var shown by remember { mutableIntStateOf(index) }
    LaunchedEffect(index) {
        if (Math.floorMod(shown, count) != index) {                                  // changed by a swipe or the drawer: roll there the short way
            val d = Math.floorMod(index - shown + count / 2, count) - count / 2; shown += d; pos.animateTo(shown.toFloat(), spring(.75f, 260f))
        }
    }
    fun follow(v: Float) { val n = v.roundToInt(); if (n != shown) { shown = n; feel.play(if (Math.floorMod(n, 10) == 0) Cue.FAMILY else Cue.WHEEL); change(Math.floorMod(n, count)) } }
    if (rolling != null) LaunchedEffect(Unit) { snapshotFlow { pos.value to (held || pos.isRunning) }.collect { (v, on) -> rolling.at = v; rolling.live = on } }
    val shape = RoundedCornerShape(u * 14)
    Box(modifier.size(u * 214, u * 58).trim(u * 14, u * 1.6f).pit(shape)
        .semantics { contentDescription = "Filter wheel"; stateDescription = name; progressBarRangeInfo = ProgressBarRangeInfo(index.toFloat(), 0f..(count - 1f), count - 2); setProgress { change(it.roundToInt().coerceIn(0, count - 1)); true } }
        .pointerInput(count) {
            val pitch = (u * 30).toPx()
            awaitEachGesture {
                val d = awaitFirstDown(); d.consume(); val coasting = pos.isRunning; var far = 0f; var end = d; held = true; scope.launch { pos.stop() }
                val v = VelocityTracker(); v.addPosition(d.uptimeMillis, d.position); var p = pos.value
                while (true) {
                    val e = awaitPointerEvent().changes.firstOrNull { it.id == d.id } ?: break
                    v.addPosition(e.uptimeMillis, e.position); p -= e.positionChange().x / pitch; far = max(far, abs(e.position.x - d.position.x)); end = e; val q = p; scope.launch { pos.snapTo(q) }; follow(p); e.consume()
                    if (!e.pressed) break
                }
                held = false; val speed = -v.calculateVelocity().x / pitch
                val tap = !coasting && far < 8.dp.toPx() && end.uptimeMillis - d.uptimeMillis < 300
                val goal = if (tap) p.roundToInt() + (if (d.position.x < size.width * .36f) -1f else if (d.position.x > size.width * .64f) 1f else 0f) else (p + speed * .14f).roundToInt().toFloat()
                if (tap && goal == p.roundToInt().toFloat()) { feel.play(Cue.SWITCH); centre() }
                scope.launch { pos.animateTo(goal, spring(.62f, if (abs(goal - p) > 2) 60f else 380f), if (tap) 0f else speed) { follow(value) } }
            }
        }) {
        val warm by animateFloatAsState(if (held) 1f else 0f, tween(180), label = "held")
        Canvas(Modifier.fillMaxSize().padding(u * 4).apart().clip(RoundedCornerShape(u * 10))) { drum(pos.value, (u * 30).toPx(), light.value, warm) }
        val glow by animateFloatAsState(if (held) 1f else if (on) .85f else .22f, label = "index")
        Box(Modifier.align(Alignment.TopCenter).size(u * 3, u * 10).background(Amber.copy(alpha = glow), RoundedCornerShape(bottomStart = 2.dp, bottomEnd = 2.dp)))
        Box(Modifier.align(Alignment.BottomCenter).size(u * 3, u * 6).background(Amber.copy(alpha = glow), RoundedCornerShape(topStart = 2.dp, topEnd = 2.dp)))
    }
}

/** Turns with the finger; one click is one step of the camera's exposure compensation. */
@Composable
fun ExposureDial(steps: Int, range: IntRange, stepEv: Float, modifier: Modifier, u: Dp, onChange: (Int) -> Unit) {
    val light = LocalLight.current; val feel = LocalFeel.current; val change by rememberUpdatedState(onChange); val now by rememberUpdatedState(steps); val lim by rememberUpdatedState(range)
    val deg = min(15f, 270f / max(1, range.last - range.first))
    var free by remember { mutableStateOf<Float?>(null) }
    val angle by animateFloatAsState(free ?: (steps * deg), if (free != null) snap() else spring(.45f, 600f), label = "dial")
    val measurer = rememberTextMeasurer(); val whole = (1 / stepEv).roundToInt().coerceAtLeast(1)
    Box(modifier.size(u * 98)
        .semantics { contentDescription = "Exposure"; stateDescription = "%+.1f stops".format(Locale.US, steps * stepEv); progressBarRangeInfo = ProgressBarRangeInfo(steps.toFloat(), lim.first.toFloat()..lim.last.toFloat()); setProgress { change(it.roundToInt()); true } }
        .pointerInput(deg) {
            var lastTap = 0L
            awaitEachGesture {
                val d = awaitFirstDown(); d.consume(); val c = Offset(size.width / 2f, size.height / 2f)
                fun a(o: Offset) = Math.toDegrees(atan2(o.y - c.y, o.x - c.x).toDouble()).toFloat()
                var stopped = false; var last = a(d.position); var t = now * deg; var moved = 0f; var shown = now
                while (true) {
                    val e = awaitPointerEvent().changes.firstOrNull { it.id == d.id } ?: break
                    if (!e.pressed) break
                    var s = a(e.position) - last; if (s > 180) s -= 360; if (s < -180) s += 360
                    last = a(e.position); moved += abs(s); t = (t + s).coerceIn(lim.first * deg - 6, lim.last * deg + 6); free = t; e.consume()
                    val hit = t <= lim.first * deg - 5 || t >= lim.last * deg + 5; if (hit && !stopped) feel.play(Cue.END); stopped = hit
                    val n = (t / deg).roundToInt().coerceIn(lim.first, lim.last); if (n != shown) { shown = n; feel.play(Cue.DIAL); change(n) }
                }
                free = null
                if (moved < 4) { if (d.uptimeMillis - lastTap < 350 && now != 0) { feel.play(Cue.LOCK); change(0) }; lastTap = d.uptimeMillis }
            }
        }) {
        Canvas(Modifier.fillMaxSize()) {
            for (i in range) {
                val main = i % whole == 0; val lit = steps != 0 && i in min(0, steps)..max(0, steps)
                rotate(i * deg) { drawLine(if (lit) Amber else Color(0xFF9A978F), Offset(center.x, (u * (if (main) 1 else 3)).toPx()), Offset(center.x, (u * 7).toPx()), (u * (if (main) 1.8f else 1f)).toPx(), StrokeCap.Round) }
            }
        }
        Box(Modifier.padding(u * 11).fillMaxSize().gearKnob(36, light) { angle }) {
            Canvas(Modifier.fillMaxSize()) {
                val ev = steps * stepEv; val zero = steps == 0
                val t = measurer.measure(if (zero) "EV" else "%+.1f".format(Locale.US, ev), TextStyle(color = if (zero) Soft else Amber, fontSize = (u.value * if (zero) 12f else 14f).sp / fontScale, fontFamily = Condensed)); drawText(t, topLeft = Offset(center.x - t.size.width / 2, center.y - t.size.height * .22f))
            }
        }
    }
}

fun zoomText(z: Float) = if (z < .995f) "%.1f".format(Locale.US, z) else if (abs(z - z.roundToInt()) < .05f) "${z.roundToInt()}" else "%.1f".format(Locale.US, z)

/** Real lenses are stops on the slot; the space after the last one is digital zoom. */
@Composable
fun LensSlider(zoom: Float, lenses: List<Float>, max: Float, modifier: Modifier, u: Dp, onZoom: (Float) -> Unit) {
    val feel = LocalFeel.current; val change by rememberUpdatedState(onZoom); val now by rememberUpdatedState(zoom)
    val nodes = remember(lenses, max) { lenses.ifEmpty { listOf(1f) }.let { if (max > it.last() * 1.15f) it + max else it } }
    fun place(z: Float): Float { val i = nodes.indexOfLast { it <= z * 1.0001f }.coerceIn(0, max(0, nodes.size - 2)); return if (nodes.size < 2) .5f else ((i + ln(z / nodes[i]) / ln(nodes[i + 1] / nodes[i])) / (nodes.size - 1)).coerceIn(0f, 1f) }
    fun value(p: Float): Float { if (nodes.size < 2) return nodes[0]; val q = p.coerceIn(0f, 1f) * (nodes.size - 1); val i = q.toInt().coerceAtMost(nodes.size - 2); return nodes[i] * (nodes[i + 1] / nodes[i]).pow(q - i) }
    var drag by remember { mutableStateOf(false) }
    val at by animateFloatAsState(place(zoom), if (drag) snap() else spring(.55f, 380f), label = "lens"); val shape = RoundedCornerShape(50)
    Box(modifier.size(u * 144, u * 58).trim(u * 29, u * 1.6f).pit(shape)
        .semantics { contentDescription = "Lens and zoom"; stateDescription = zoomText(zoom) + " times"; progressBarRangeInfo = ProgressBarRangeInfo(place(zoom), 0f..1f); setProgress { change(value(it)); true } }
        .pointerInput(nodes) {
            val pad = (u * 29).toPx()
            awaitEachGesture {
                val d = awaitFirstDown(); d.consume(); val span = size.width - 2 * pad; var moved = false; var stop = nodes.indexOfFirst { abs(it / now - 1) < .01f }
                fun near(p: Float) = (p * (nodes.size - 1)).roundToInt()
                while (true) {
                    val e = awaitPointerEvent().changes.firstOrNull { it.id == d.id } ?: break
                    if (!e.pressed) break
                    if (abs(e.position.x - d.position.x) > 8.dp.toPx()) moved = true
                    if (moved) {
                        drag = true; val p = (e.position.x - pad) / span; val n = near(p); val snap = nodes.size > 1 && abs(p * (nodes.size - 1) - n) < .13f && n in nodes.indices
                        if (snap && n != stop) feel.play(Cue.LENS)
                        stop = if (snap) n else -1; change(if (snap) nodes[n] else value(p))
                    }
                    e.consume()
                }
                drag = false
                if (!moved) { val n = near((d.position.x - pad) / span).coerceIn(nodes.indices).let { if (it >= lenses.size && lenses.isNotEmpty()) lenses.size - 1 else it }; feel.play(Cue.LENS); change(nodes[n]) }
            }
        }) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val span = maxWidth - u * 58
            nodes.forEachIndexed { i, z ->
                val x = u * 29 + span * (if (nodes.size < 2) .5f else i / (nodes.size - 1f)); val real = i < lenses.size
                if (real) Label(zoomText(z).removePrefix("0"), Modifier.offset(x - u * 18, u * 18).width(u * 36).graphicsLayer { alpha = ((abs(x.toPx() - ((u * 29) + span * at).toPx()) / u.toPx() - 24) / 5).coerceIn(0f, 1f) },          // never half hidden by the cap
                    (u.value * 14).sp, Quiet, true, align = TextAlign.Center, lines = 1)
                else Box(Modifier.offset(x - u * 2, u * 27).size(u * 4).background(Color(0xFF5E5C58), CircleShape))
            }
            val turn = LocalTurn.current
            Box(Modifier.graphicsLayer { translationX = ((u * 29) + span * at - u * 21).toPx(); translationY = (u * 8).toPx() }.size(u * 42).roundKnob(), Alignment.Center) {
                Label(zoomText(zoom) + "×", Modifier.graphicsLayer { rotationZ = turn }, (u.value * 14.5f).sp, if (lenses.any { abs(it / zoom - 1) < .01f }) Ink else Amber, true, lines = 1)
            }
        }
    }
}

/** The big one. It travels on a spring and only fires when released on the button. */
@Composable
fun Shutter(modifier: Modifier, u: Dp, busy: Boolean, counting: Boolean, onFire: () -> Unit) {
    val feel = LocalFeel.current; val fire by rememberUpdatedState(onFire); var goal by remember { mutableFloatStateOf(0f) }
    val down by animateFloatAsState(goal, if (goal > 0) spring(1f, 2600f) else spring(.32f, 520f), label = "shutter")
    val ring by animateFloatAsState(if (busy) 1f else 0f, label = "busy")
    Box(modifier.size(u * 110)
        .semantics { contentDescription = if (counting) "Cancel timer" else "Shutter"; role = Role.Button; onClick { fire(); true } }
        .pointerInput(Unit) {
            awaitEachGesture { awaitFirstDown().consume(); goal = 1f; feel.play(Cue.HALF_PRESS); val up = waitForUpOrCancellation(); goal = 0f; if (up != null) { up.consume(); fire() } }
        }, Alignment.Center) {
        val light = LocalLight.current; val hot by animateFloatAsState(if (counting) 1f else 0f, tween(160), label = "counting")
        Canvas(Modifier.fillMaxSize().apart()) { shutterKey(light.value, down, hot) }
        if (busy || ring > .01f) {
            val spin = rememberInfiniteTransition(label = "spin").animateFloat(0f, 360f, infiniteRepeatable(tween(1100, easing = LinearEasing)), label = "spin")
            Canvas(Modifier.fillMaxSize().padding(u * 9).apart()) { drawArc(Amber, spin.value, 80f, false, style = androidx.compose.ui.graphics.drawscope.Stroke((u * 2.6f).toPx(), cap = StrokeCap.Round), alpha = ring) }
        }
    }
}

/** The latest photo, shown as a frame of film. */
@Composable
fun FilmFrame(photo: ImageBitmap?, id: String?, working: Boolean, modifier: Modifier, u: Dp, onClick: () -> Unit) {
    var goal by remember { mutableFloatStateOf(0f) }; val down by animateFloatAsState(goal, spring(.5f, 700f), label = "film"); val shape = RoundedCornerShape(u * 7); val turn = LocalTurn.current
    val wind = remember { Animatable(0f) }; var last by remember { mutableStateOf(id) }            // a new photo winds the film on by one frame
    LaunchedEffect(id) { if (id != last) { val first = last == null; last = id; if (!first || id != null) { wind.snapTo(-1f); wind.animateTo(0f, spring(.7f, 90f)) } } }
    Box(modifier.size(u * 64, u * 78).graphicsLayer { translationY = down * (u * 2).toPx(); scaleX = 1 - down * .04f; scaleY = scaleX }
        .dropShadow(shape, Shadow(radius = u * 8, color = Color(0xB3000000), offset = DpOffset(0.dp, u * 5))).background(Color(0xFF0A0A0A), shape).pressable("Gallery", onDown = { goal = it }, onClick = onClick)) {
        Canvas(Modifier.fillMaxSize()) {
            val w = (u * 6).toPx(); val h = (u * 6).toPx(); val gap = (size.height - 2 * (u * 5).toPx() - h) / 5
            val run = ((wind.value * 6) % 1f) * gap
            clipRect(0f, (u * 3).toPx(), size.width, size.height - (u * 3).toPx()) { for (i in -1..6) for (x in listOf((u * 4).toPx(), size.width - (u * 4).toPx() - w)) drawRoundRect(Color(0xFFCFCAC0), Offset(x, (u * 5).toPx() + i * gap + run), Size(w, h), CornerRadius((u * 1.5f).toPx())) }
            drawRoundRect(Brush.linearGradient(listOf(Color(0x33FFFFFF), Color.Transparent, Color(0x14FFFFFF))), cornerRadius = CornerRadius((u * 7).toPx()), style = androidx.compose.ui.graphics.drawscope.Stroke((u * 1.2f).toPx()))
        }
        Box(Modifier.align(Alignment.Center).size(u * 38, u * 68).clip(RoundedCornerShape(u * 3)).background(Color(0xFF1D1E20)), Alignment.Center) {
            photo?.let { Image(it, null, Modifier.graphicsLayer { translationY = wind.value * (u * 72).toPx() }.requiredSize(if (turn % 180f != 0f) u * 68 else u * 38, if (turn % 180f != 0f) u * 38 else u * 68).graphicsLayer { rotationZ = turn }, contentScale = ContentScale.Crop) }
            if (working) { val a by rememberInfiniteTransition(label = "work").animateFloat(.3f, 1f, infiniteRepeatable(tween(700), RepeatMode.Reverse), label = "work"); Box(Modifier.size(u * 10).background(Amber.copy(alpha = a), CircleShape)) }
        }
    }
}
