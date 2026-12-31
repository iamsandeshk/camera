package com.iamsandeshk.kesar.ui

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.draw.innerShadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import com.iamsandeshk.kesar.R
import com.iamsandeshk.kesar.feel.Cue
import com.iamsandeshk.kesar.feel.Feel

val Amber = Color(0xFFFFAB2E); val Coral = Color(0xFFFF6A55); val Lcd = Color(0xFFFFC163); val LcdDim = Color(0xFFB98E4D)
val Ink = Color(0xFFE9E6DF); val Soft = Color(0xFFB4B1AA); val Quiet = Color(0xFF9A978F)
val Barlow = FontFamily(Font(R.font.barlow_medium, FontWeight.Medium), Font(R.font.barlow_semibold, FontWeight.SemiBold))
val Condensed = FontFamily(Font(R.font.barlow_condensed_semibold, FontWeight.SemiBold))
val LocalFeel = staticCompositionLocalOf<Feel> { error("no feel") }

/** How far the phone is turned; icons follow so they stay upright. */
val LocalTurn = compositionLocalOf { 0f }

@Composable
fun Label(text: String, modifier: Modifier = Modifier, size: TextUnit = 15.sp, color: Color = Ink, bold: Boolean = false, family: FontFamily = Barlow, align: TextAlign = TextAlign.Start, lines: Int = Int.MAX_VALUE) =
    BasicText(text, modifier, TextStyle(color = color, fontSize = size, fontFamily = family, fontWeight = if (bold) FontWeight.SemiBold else FontWeight.Medium, textAlign = align), maxLines = lines, overflow = TextOverflow.Ellipsis)

private val KnobBrush = Brush.linearGradient(0f to Color(0xFF50545A), 0.55f to Color(0xFF2B2D30), 1f to Color(0xFF1E2022))

/** A recess milled into the body. */
fun Modifier.pit(shape: Shape, color: Color = Color(0xFF0B0C0D)) = this
    .dropShadow(shape, Shadow(radius = 0.dp, color = Color(0x26FFFFFF), offset = DpOffset(0.dp, 1.dp)))
    .background(color, shape)
    .innerShadow(shape, Shadow(radius = 5.dp, color = Color.Black, offset = DpOffset(0.dp, 3.dp)))

/** A raised metal part; [down] 0..1 presses it into the body. */
fun Modifier.knob(shape: Shape, down: Float = 0f, brush: Brush = KnobBrush) = this
    .dropShadow(shape, Shadow(radius = lerp(8.dp, 2.dp, down), color = Color(0xCC000000), offset = DpOffset(0.dp, lerp(5.dp, 1.dp, down))))
    .background(brush, shape)
    .innerShadow(shape, Shadow(radius = 1.dp, color = Color(0x4DFFFFFF), offset = DpOffset(0.dp, 1.5.dp)))
    .innerShadow(shape, Shadow(radius = 3.dp, color = Color(0x99000000), offset = DpOffset(0.dp, (-2).dp)))

/** Press with spring and touch feedback, shared by all buttons. */
@Composable
fun Modifier.pressable(name: String, cue: Cue = Cue.BUTTON, state: String? = null, enabled: Boolean = true, onDown: (Float) -> Unit = {}, onClick: () -> Unit): Modifier {
    val feel = LocalFeel.current; val click by rememberUpdatedState(onClick); val on by rememberUpdatedState(enabled)
    return this.semantics(mergeDescendants = true) { contentDescription = name; role = Role.Button; state?.let { stateDescription = it }; onClick { if (on) click(); on } }
        .pointerInput(Unit) {
            awaitEachGesture {
                awaitFirstDown().consume(); if (!on) return@awaitEachGesture
                onDown(1f); val up = waitForUpOrCancellation(); onDown(0f)
                if (up != null) {
                    up.consume()
                    // A busy phone may report a fast swipe only as down and up: far away is not a press.
                    val p = up.position; val m = 24.dp.toPx(); if (p.x > -m && p.y > -m && p.x < size.width + m && p.y < size.height + m) { feel.play(cue); click() }
                }
            }
        }
}

@Composable
fun Icon(path: String, color: Color, modifier: Modifier = Modifier, width: Float = 1.7f, fill: Boolean = false) {
    val p = remember(path) { PathParser().parsePathString(path).toPath() }
    Canvas(modifier) { scale(size.width / 24f, size.height / 24f, Offset.Zero) { if (fill) drawPath(p, color) else drawPath(p, color, style = Stroke(width, cap = StrokeCap.Round, join = StrokeJoin.Round)) } }
}

object Icons {
    const val GRID = "M4 4h16v16H4zM9.3 4v16M14.7 4v16M4 9.3h16M4 14.7h16"
    const val TIMER = "M12 6a7.5 7.5 0 1 0 0 15a7.5 7.5 0 1 0 0 -15M12 13.5V9M9.5 2.5h5M18.5 6.5L20 5"
    const val SETTINGS = "M4 8h9M19 8h1M4 16h1M11 16h9M16 5.3a2.7 2.7 0 1 0 0 5.4a2.7 2.7 0 1 0 0 -5.4M8 13.3a2.7 2.7 0 1 0 0 5.4a2.7 2.7 0 1 0 0 -5.4"
    const val FLIP = "M5 10a7.5 7.5 0 0 1 13.5 -2.5M19 14a7.5 7.5 0 0 1 -13.5 2.5M19 3.5v4.3h-4.3M5 20.5v-4.3h4.3"
    const val LOCK = "M6 11h12v9H6zM8.5 11V8a3.5 3.5 0 0 1 7 0v3"
    const val UNLOCK = "M6 11h12v9H6zM8.5 11V8a3.5 3.5 0 0 1 6.6 -1.6"
    const val STAR = "M12 3.5l2.6 5.4l5.9 .8l-4.300 4.100l1.050 5.900L12 16.900l-5.250 2.800l1.050 -5.900L3.500 9.700l5.900 -.8z"
    const val BACK = "M14.5 5L7.5 12l7 7"
}

@Composable
fun RoundButton(icon: String, name: String, diameter: Dp, modifier: Modifier = Modifier, lit: Boolean = false, state: String? = null, badge: String? = null, cue: Cue = Cue.BUTTON, spin: Float = 0f, enabled: Boolean = true, onClick: () -> Unit) {
    var goal by remember { mutableFloatStateOf(0f) }
    val down by animateFloatAsState(goal, spring(if (goal > 0) Spring.DampingRatioNoBouncy else 0.4f, 900f), label = "press")
    Box(modifier.size(diameter).graphicsLayer { translationY = down * 2.dp.toPx(); scaleX = 1 - down * .04f; scaleY = scaleX }.drawBehind { drawCircle(Color(0xFF08090A), size.minDimension / 2) }.padding(diameter * .045f).roundKnob(down = { down }).pressable(name, cue, state, enabled, { goal = it }, onClick), Alignment.Center) {
        val turn = LocalTurn.current
        if (lit || badge != null) Box(Modifier.fillMaxSize().drawBehind { drawCircle(Brush.radialGradient(listOf(Amber.copy(alpha = .26f), Color.Transparent)), size.minDimension * .5f) })
        if (badge != null) Label(badge, Modifier.graphicsLayer { rotationZ = turn }, (diameter.value * .36f).sp, Amber, true)
        else Icon(icon, if (lit) Amber else Color(0xFFD8D5CE), Modifier.size(diameter * .48f).graphicsLayer { rotationZ = turn + spin })
    }
}

@Composable
fun Pill(text: String, modifier: Modifier = Modifier, color: Color = Ink, name: String = text, enabled: Boolean = true, onClick: () -> Unit) {
    var goal by remember { mutableFloatStateOf(0f) }
    val down by animateFloatAsState(goal, spring(0.5f, 900f), label = "press"); val shape = RoundedCornerShape(12.dp)
    Box(modifier.graphicsLayer { translationY = down * 2.dp.toPx() }.knob(shape, down.coerceIn(0f, 1f)).pressable(name, enabled = enabled, onDown = { goal = it }, onClick = onClick), Alignment.Center) {
        Label(text, color = if (enabled) color else color.copy(alpha = .4f), bold = true, lines = 1)
    }
}

/** Slider in the style of the body: a milled slot and a ribbed cap. */
@Composable
fun SlotSlider(value: Float, name: String, modifier: Modifier = Modifier, steps: Int = 20, state: String? = null, onChange: (Float) -> Unit) {
    val feel = LocalFeel.current; val change by rememberUpdatedState(onChange); val now by rememberUpdatedState(value); val light = LocalLight.current
    Canvas(modifier.semantics {
        contentDescription = name; state?.let { stateDescription = it }
        progressBarRangeInfo(value) ; setProgressAction { change(it.coerceIn(0f, 1f)) }
    }.pointerInput(steps) {
        val pad = 16.dp.toPx()
        awaitEachGesture {
            val d = awaitFirstDown(); d.consume(); var last = (now * steps).toInt()
            fun at(x: Float) { val v = ((x - pad) / (size.width - 2 * pad)).coerceIn(0f, 1f); val s = (v * steps + .5f).toInt(); if (s != last) { last = s; feel.play(Cue.DIAL) }; change(v) }
            at(d.position.x)
            while (true) { val e = awaitPointerEvent().changes.firstOrNull { it.id == d.id } ?: break; if (!e.pressed) break; at(e.position.x); e.consume() }
        }
    }) {
        val pad = 16.dp.toPx(); val cy = size.height / 2; val x = pad + (size.width - 2 * pad) * value; val r = 4.dp.toPx()
        drawRoundRect(Color(0xFF08090A), Offset(pad - r, cy - r), androidx.compose.ui.geometry.Size(size.width - 2 * pad + 2 * r, 2 * r), androidx.compose.ui.geometry.CornerRadius(r))
        drawRoundRect(Amber.copy(alpha = .75f), Offset(pad, cy - r / 3), androidx.compose.ui.geometry.Size(x - pad, r * .66f), androidx.compose.ui.geometry.CornerRadius(r))
        val w = 15.dp.toPx(); val h = 13.dp.toPx(); val c = androidx.compose.ui.geometry.CornerRadius(6.dp.toPx())
        drawRoundRect(Color(0x99000000), Offset(x - w, cy - h + 4.dp.toPx()), androidx.compose.ui.geometry.Size(2 * w, 2 * h), c)
        val l = light.value.x
        drawRoundRect(Brush.verticalGradient(listOf(Color(0xFFB4B9BF), Color(0xFF3A3D41), Color(0xFF17181A)), cy - h, cy + h), Offset(x - w, cy - h), androidx.compose.ui.geometry.Size(2 * w, 2 * h), c)
        val e = 1.2.dp.toPx(); drawRoundRect(Brush.horizontalGradient(listOf(lerp(Color(0xFF33363A), Color(0xFF7B8188), (.5f - l * .6f).coerceIn(0f, 1f)), Color(0xFF3D4044), lerp(Color(0xFF33363A), Color(0xFF7B8188), (.5f + l * .6f).coerceIn(0f, 1f))), x - w, x + w), Offset(x - w + e, cy - h + e), androidx.compose.ui.geometry.Size(2 * (w - e), 2 * (h - e)), c)
        for (i in -3..3) if (i != 0) { val gx = x + i * w * .24f; drawLine(Color(0xB3000000), Offset(gx, cy - h * .62f), Offset(gx, cy + h * .62f), 1.5.dp.toPx()); drawLine(Color(0x40FFFFFF), Offset(gx + 1.2.dp.toPx(), cy - h * .62f), Offset(gx + 1.2.dp.toPx(), cy + h * .62f), .8.dp.toPx()) }
        drawLine(Amber, Offset(x, cy - h * .7f), Offset(x, cy + h * .7f), 2.5.dp.toPx(), StrokeCap.Round)
    }
}

private fun androidx.compose.ui.semantics.SemanticsPropertyReceiver.progressBarRangeInfo(v: Float) { this[androidx.compose.ui.semantics.SemanticsProperties.ProgressBarRangeInfo] = androidx.compose.ui.semantics.ProgressBarRangeInfo(v, 0f..1f) }
private fun androidx.compose.ui.semantics.SemanticsPropertyReceiver.setProgressAction(set: (Float) -> Unit) { this[androidx.compose.ui.semantics.SemanticsActions.SetProgress] = androidx.compose.ui.semantics.AccessibilityAction(null) { set(it); true } }

@Composable
fun Toggle(on: Boolean, name: String, onChange: (Boolean) -> Unit) {
    val x by animateFloatAsState(if (on) 1f else 0f, spring(.55f, 500f), label = "toggle"); val shape = RoundedCornerShape(16.dp)
    Box(Modifier.size(56.dp, 32.dp).pit(shape, androidx.compose.ui.graphics.lerp(Color(0xFF0B0C0D), Color(0xFFB87010), x.coerceIn(0f, 1f))).pressable(name, Cue.SWITCH, if (on) "On" else "Off") { onChange(!on) }) {
        Box(Modifier.graphicsLayer { translationX = (3 + 24 * x).dp.toPx(); translationY = 3.dp.toPx() }.size(26.dp).roundKnob())
    }
}
fun Modifier.clipRound(r: Dp) = clip(RoundedCornerShape(r))
