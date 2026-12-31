package com.iamsandeshk.kesar.ui

import android.graphics.SurfaceTexture
import android.view.Surface
import android.view.TextureView
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.*
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.*
import androidx.compose.ui.viewinterop.AndroidView
import com.iamsandeshk.kesar.camera.CameraState
import com.iamsandeshk.kesar.camera.Method
import com.iamsandeshk.kesar.data.*
import com.iamsandeshk.kesar.feel.Cue
import com.iamsandeshk.kesar.imaging.Ratio
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.*

fun shutterText(ns: Long?): String = when {
    ns == null -> "–"
    ns >= 300_000_000 -> "%.1fs".format(Locale.US, ns / 1e9)
    else -> "1/${(1e9 / ns).roundToInt()}"
}

@Composable
fun CameraScreen(shell: Shell, roll: State<Float?>) {
    val cam by shell.engine.state.collectAsState(); val photos by shell.library.photos.collectAsState()
    BackHandler(shell.sheet != Sheet.NONE) { shell.sheet = Sheet.NONE }
    Box(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize().body(alone = true))
        CameraDeck(shell, cam, photos, roll)
    }
}

@Composable
private fun CameraDeck(shell: Shell, cam: CameraState, photos: List<Photo>, roll: State<Float?>) {
    val s = shell.settings
    BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding()) {
        val u = min(maxWidth.value / 392f, maxHeight.value / 812f).dp
        val spare = (maxHeight - u * 812).coerceAtLeast(0.dp); val left = (maxWidth - u * 392) / 2
        Box(Modifier.offset(left).width(u * 392).fillMaxHeight()) {
            val y1 = spare * .25f; val y2 = spare * .6f
            Row(Modifier.offset(u * 18, y1 + u * 6).width(u * 356).height(u * 54), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                if (cam.hasFlash) FlashSwitch(s.flash, u) { f -> shell.change { it.copy(flash = f) } } else Spacer(Modifier.width(1.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(u * 10)) {
                    RoundButton(Icons.GRID, "Grid", u * 46, lit = s.grid, state = if (s.grid) "On" else "Off") { shell.change { it.copy(grid = !it.grid) } }
                    RoundButton(Icons.TIMER, "Timer", u * 46, state = if (s.timer == 0) "Off" else "${s.timer} seconds", badge = if (s.timer > 0) "${s.timer}s" else null) { shell.timer() }
                    RoundButton(Icons.SETTINGS, "Settings", u * 46) { shell.sheet = Sheet.SETTINGS }
                }
            }
            val rolling = remember { Rolling() }
            Finder(shell, cam, roll, rolling, Modifier.offset(u * 12, y1 + u * 66), u)
            LcdStrip(shell, cam, Modifier.offset(u * 12, y1 + u * 556), u)
            FilterWheel(shell.catalog.index(s.look.filter), shell.catalog.all.size, shell.lookName, Modifier.offset(u * 12, y2 + u * 614), u, rolling, s.filterOn, { shell.natural() }) { shell.select(shell.catalog.all[it].id) }
            LensSlider(cam.zoom, cam.lenses.map { it.zoom }, cam.zoomRange.upper, Modifier.offset(u * 236, y2 + u * 614), u) { shell.engine.zoom(it) }
            val latest = photos.firstOrNull(); val thumb = latest?.let { rememberImage(shell.library.thumb(it.id), it.exports.size) }
            FilmFrame(thumb, latest?.id, photos.any { it.stage == Stage.WAITING || it.stage == Stage.WORKING }, Modifier.offset(u * 14, y2 + u * 700), u) { shell.screen = Screen.Gallery }
            ExposureDial(cam.ev, cam.evRange.lower..cam.evRange.upper, cam.evStep, Modifier.offset(u * 90, y2 + u * 690), u) { shell.engine.ev(it) }
            Shutter(Modifier.offset(u * 203, y2 + u * 684), u, cam.busy, shell.countdown > 0) { shell.fire() }
            if (cam.hasFront) {
                val flip by animateFloatAsState(if (cam.front) 180f else 0f, spring(.55f, 160f), label = "flip")
                RoundButton(Icons.FLIP, "Switch camera", u * 52, Modifier.offset(u * 326, y2 + u * 713), cue = Cue.FLIP, spin = flip, enabled = !cam.busy) { shell.flip() }
            }
        }
        AnimatedVisibility(shell.sheet != Sheet.NONE, Modifier.fillMaxSize(), enter = fadeIn(), exit = fadeOut()) { Box(Modifier.fillMaxSize().pointerInput(Unit) { awaitEachGesture { awaitFirstDown(); shell.sheet = Sheet.NONE } }) }
        SheetHost(shell.sheet == Sheet.FILTERS) {
            FilterPanel(shell.catalog, s.shown, s.favourites, shell.thumbs, shell::live, shell::favourite, { feelTap(shell); shell.select(it) }, shell::tweak, onNatural = { shell.natural(true) }) { shell.sheet = Sheet.NONE }
        }
        SheetHost(shell.sheet == Sheet.SETTINGS) { SettingsPanel(shell, cam) }
        SheetHost(shell.sheet == Sheet.MANUAL) { ManualPanel(shell, cam) }
        if (shell.flashing) Box(Modifier.fillMaxSize().background(Color.White))
    }
}
private fun feelTap(s: Shell) = s.feel.play(Cue.BUTTON)

@Composable
private fun BoxWithConstraintsScope.SheetHost(open: Boolean, content: @Composable ColumnScope.() -> Unit) {
    AnimatedVisibility(open, Modifier.align(Alignment.BottomCenter), enter = slideInVertically(spring(.82f, 420f)) { it }, exit = slideOutVertically(spring(1f, 700f)) { it }) {
        val shape = RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp)
        Column(Modifier.widthIn(max = 560.dp).fillMaxWidth().heightIn(max = this@SheetHost.maxHeight * .8f).knob(shape, brush = Brush.verticalGradient(listOf(Color(0xFF303236), Color(0xFF1C1D1F)))).pointerInput(Unit) { awaitEachGesture { awaitFirstDown() } }.padding(horizontal = 16.dp).padding(top = 10.dp, bottom = 14.dp), content = content)
    }
}

// ------------------------------------------------------------------ viewfinder
@Composable
private fun Finder(shell: Shell, cam: CameraState, roll: State<Float?>, rolling: Rolling, modifier: Modifier, u: Dp) {
    val s = shell.settings; val scope = rememberCoroutineScope()
    val doors by animateFloatAsState(if (s.ratio == Ratio.SQUARE) 1f else 0f, spring(.72f, 190f), label = "doors")
    var spot by remember { mutableStateOf<Offset?>(null) }; var good by remember { mutableStateOf<Boolean?>(null) }; val pulse = remember { Animatable(1f) }
    val dark = remember { Animatable(0f) }
    LaunchedEffect(shell.blink) { if (shell.blink > 0) { dark.snapTo(1f); delay(55); dark.animateTo(0f, tween(190)) } }
    LaunchedEffect(spot, cam.locked) { if (spot != null && !cam.locked) { delay(4500); spot = null } }
    LaunchedEffect(cam.front) { spot = null }
    val zoomNow by rememberUpdatedState(cam.zoom); val square by rememberUpdatedState(s.ratio == Ratio.SQUARE)
    fun focus(o: Offset, w: Float, h: Float, lock: Boolean) {
        spot = o; good = null; scope.launch { pulse.snapTo(1.35f); pulse.animateTo(1f, spring(.45f, 500f)) }
        shell.engine.focus(o.x / w, o.y / h, lock) { good = it; if (it && !lock) shell.feel.play(Cue.FOCUS) }
    }
    Box(modifier.size(u * 368, u * 482).trim(u * 30, u * 2).pit(RoundedCornerShape(u * 30), Color(0xFF060606)), Alignment.Center) {
        Box(Modifier.size(u * 352, u * 352 * 4 / 3).clip(RoundedCornerShape(u * 23)).background(Color.Black)
            .semantics { contentDescription = "Viewfinder"; stateDescription = shell.lookName }
            .pointerInput(Unit) {
                awaitEachGesture {
                    val d = awaitFirstDown(); val slop = 10.dp.toPx(); var moved = Offset.Zero; var pinched = false; var swiped = false; var held = false
                    while (true) {
                        val e = if (!pinched && !swiped && !held && moved.getDistance() < slop) withTimeoutOrNull(380) { awaitPointerEvent() } else awaitPointerEvent()
                        if (e == null) { held = true; shell.compare(true); continue }
                        if (e.changes.count { it.pressed } > 1) { if (held) { held = false; shell.compare(false) }; pinched = true; val z = e.calculateZoom(); if (z != 1f) shell.engine.zoom(zoomNow * z) }
                        else if (!pinched && !held) {
                            moved += e.changes[0].positionChange()
                            if (!swiped && abs(moved.x) > 46.dp.toPx() && abs(moved.x) > 1.6f * abs(moved.y)) { swiped = true; shell.step(if (moved.x < 0) 1 else -1) }
                        }
                        e.changes.forEach { it.consume() }
                        if (e.changes.none { it.pressed }) break
                    }
                    if (held) shell.compare(false)
                    else if (!pinched && !swiped && moved.getDistance() < slop) {
                        val w = size.width.toFloat(); val h = size.height.toFloat(); val edge = if (square) (h - w) / 2 else 0f
                        if (d.position.y in edge..h - edge) { shell.feel.play(Cue.HALF_PRESS); focus(d.position, w, h, false) }
                    }
                }
            }) {
            AndroidView({ c ->
                TextureView(c).apply {
                    isOpaque = true
                    surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                        override fun onSurfaceTextureAvailable(t: SurfaceTexture, w: Int, h: Int) = shell.view.openWindow(Surface(t), w, h).let { }
                        override fun onSurfaceTextureSizeChanged(t: SurfaceTexture, w: Int, h: Int) = shell.view.openWindow(Surface(t), w, h).let { }
                        override fun onSurfaceTextureDestroyed(t: SurfaceTexture): Boolean { shell.view.closeWindow { t.release() }; return false }
                        override fun onSurfaceTextureUpdated(t: SurfaceTexture) = Unit
                    }
                }
            }, Modifier.fillMaxSize())
            Canvas(Modifier.fillMaxSize()) {
                val edge = (size.height - size.width) / 2 * doors.coerceIn(0f, 1.05f); val area = Rect(0f, edge, size.width, size.height - edge)
                if (s.grid) for (i in 1..2) {
                    val x = size.width * i / 3; val y = area.top + area.height * i / 3
                    drawLine(Color(0x73FFFFFF), Offset(x, area.top), Offset(x, area.bottom), 1.dp.toPx() * .8f); drawLine(Color(0x73FFFFFF), Offset(0f, y), Offset(size.width, y), 1.dp.toPx() * .8f)
                }
                val r = roll.value
                if (s.level && r != null) {
                    val on = abs(r) < 1f; val w = 48.dp.toPx(); val c = area.center; val col = if (on) Amber else Color(0xCCFFFFFF)
                    val base = shell.turn.toFloat()
                    rotate(-base, c) {
                        drawLine(col, c + Offset(-w, 0f), c + Offset(-w * .72f, 0f), 2.dp.toPx(), StrokeCap.Round); drawLine(col, c + Offset(w * .72f, 0f), c + Offset(w, 0f), 2.dp.toPx(), StrokeCap.Round)
                        rotate(-r, c) { drawLine(col, c + Offset(-w * .6f, 0f), c + Offset(w * .6f, 0f), 2.dp.toPx(), StrokeCap.Round) }
                    }
                }
                if (doors > .001f) drawPath(Path().apply { fillType = PathFillType.EvenOdd; addRect(Rect(Offset.Zero, size)); addRoundRect(RoundRect(area, CornerRadius((u * 23).toPx()))) }, Color(0xFF060606))
                if (dark.value > 0) drawRect(Color.Black, alpha = dark.value)
            }
            spot?.let { o ->
                val c = when { cam.locked -> Amber; good == false -> Coral; else -> Ink }
                val half = 35.dp; val px = with(androidx.compose.ui.platform.LocalDensity.current) { half.toPx() }
                Canvas(Modifier.graphicsLayer { translationX = o.x - px; translationY = o.y - px; scaleX = pulse.value; scaleY = pulse.value }.size(half * 2)) {
                    val l = size.width * .26f; val k = 1.8.dp.toPx(); val rr = 9.dp.toPx()
                    for (a in 0..3) rotate(a * 90f) { drawPath(Path().apply { moveTo(k, l); lineTo(k, rr); quadraticTo(k, k, rr, k); lineTo(l, k) }, c, style = Stroke(k, cap = StrokeCap.Round)) }
                    drawCircle(c, 2.dp.toPx())
                }
                BoxWithConstraints(Modifier.fillMaxSize()) {
                    val w = with(androidx.compose.ui.platform.LocalDensity.current) { maxWidth.toPx() }; val b = 44.dp; val bp = with(androidx.compose.ui.platform.LocalDensity.current) { b.toPx() }
                    val x = if (o.x + px + bp + 8 < w) o.x + px + 4 else o.x - px - bp - 4
                    RoundButton(if (cam.locked) Icons.LOCK else Icons.UNLOCK, if (cam.locked) "Unlock focus and exposure" else "Lock focus and exposure", b, Modifier.graphicsLayer { translationX = x; translationY = o.y - bp / 2 }, lit = cam.locked, cue = Cue.LOCK) {
                        if (cam.locked) { shell.engine.unlock(); spot = null; shell.say("Unlocked") } else { val h = w * 4 / 3; focus(o, w, h, true); shell.say("Focus and exposure locked") }
                    }
                }
            }
            NameRibbon(shell.catalog, rolling, Modifier.align(Alignment.BottomCenter).offset(y = -u * 58.6f * doors), u)
            if (shell.countdown > 0) Label("${shell.countdown}", Modifier.align(Alignment.Center).graphicsLayer { rotationZ = -shell.turn.toFloat() }, (u.value * 120).sp, Color(0xE6FFFFFF), true, Condensed)
            val err = shell.problem ?: cam.error
            if (err != null) Column(Modifier.align(Alignment.Center).padding(28.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Label(err, size = 16.sp, color = Coral, align = TextAlign.Center); Spacer(Modifier.height(14.dp))
                if (shell.problem == null) Pill("Try again", Modifier.size(150.dp, 48.dp)) { scope.launch { shell.engine.start(shell.settings, cam.front) } }
            } else shell.message?.takeIf { it != shell.lookName || !rolling.live }?.let { m ->
                Box(Modifier.align(Alignment.TopCenter).offset(y = u * (12 + 58 * doors)).background(Color(0xB8000000), RoundedCornerShape(16.dp)).padding(horizontal = 14.dp, vertical = 5.dp)) { Label(m, size = 15.sp, bold = true) }
            }
        }
    }
}

/** Neighbouring filter names slide past while the wheel turns. Drawn, not composed: a click of the wheel must cost next to nothing. */
@Composable
private fun NameRibbon(catalog: FilterCatalog, rolling: Rolling, modifier: Modifier, u: Dp) {
    var show by remember { mutableStateOf(false) }
    LaunchedEffect(rolling.live) { if (rolling.live) show = true else { delay(500); show = false } }
    val seen = animateFloatAsState(if (show) 1f else 0f, tween(if (show) 90 else 260), label = "names")
    val measurer = rememberTextMeasurer(0); val names = remember(catalog, u) { HashMap<String, TextLayoutResult>() }
    Canvas(modifier.fillMaxWidth().height(u * 92).graphicsLayer { alpha = seen.value }) {
        if (seen.value == 0f) return@Canvas
        val n = catalog.all.size; val at = rolling.at; val near = at.roundToInt()
        fun text(s: String, size: Float, color: Color, family: FontFamily) = names.getOrPut(s + size) { measurer.measure(s, TextStyle(color = color, fontSize = (u.value * size).sp / fontScale, fontFamily = family, fontWeight = FontWeight.SemiBold), maxLines = 1) }
        drawRect(Brush.verticalGradient(listOf(Color.Transparent, Color(0xB8000000))))
        val f = text(catalog.all[Math.floorMod(near, n)].family, 13f, Lcd, Condensed); drawText(f, topLeft = Offset(center.x - f.size.width / 2, size.height - (u * 44).toPx() - f.size.height))
        for (i in near - 2..near + 2) {
            val d = i - at; val a = 1 - abs(d) * .55f; if (a <= .02f) continue
            val t = text(catalog.all[Math.floorMod(i, n)].name, 21f, Color.White, Barlow); val c = Offset(center.x + d * (u * 118).toPx(), size.height - (u * 13).toPx() - t.size.height / 2f)
            scale(1 - abs(d).coerceAtMost(2f) * .2f, c) { drawText(t, alpha = a.coerceAtMost(1f), topLeft = c - Offset(t.size.width / 2f, t.size.height / 2f)) }
        }
    }
}

// ------------------------------------------------------------------ LCD
@Composable
private fun LcdStrip(shell: Shell, cam: CameraState, modifier: Modifier, u: Dp) {
    val s = shell.settings; val shape = RoundedCornerShape(u * 13); val small = (u.value * 13).sp; val big = (u.value * 17.5f).sp
    @Composable fun Cell(t: String, v: String, w: Dp?, name: String, hot: Boolean = false, slides: Boolean = false, click: () -> Unit) {
        Column((if (w == null) Modifier else Modifier.width(w)).fillMaxHeight().pressable("$name $v", onClick = click), Arrangement.Center) { Label(t, size = small, color = LcdDim, family = Condensed, bold = true, lines = 1); if (slides) Slide(v, big)
            else Label(v, size = big, color = if (hot) Color(0xFFFFE2B0) else Lcd, family = Condensed, bold = true, lines = 1) }
    }
    Row(modifier.size(u * 368, u * 50).trim(u * 13, u * 1.6f).pit(shape, Color(0xFF1B150B)).glass(shape).padding(horizontal = u * 13), Arrangement.spacedBy(u * 6), Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) { Cell(if (s.filterOn) shell.filter.family else "No filter", shell.lookName, null, "Filter", slides = true) { shell.sheet = Sheet.FILTERS } }
        Cell("Ratio", s.ratio.label, u * 34, "Ratio", slides = true) { shell.ratio() }
        val m = cam.manual
        Cell("ISO", "${m.iso ?: cam.iso ?: "–"}", u * 40, "ISO", m.iso != null) { shell.sheet = Sheet.MANUAL }
        Cell("Shutter", shutterText(m.shutterNs ?: cam.shutterNs), u * 50, "Shutter speed", m.shutterNs != null) { shell.sheet = Sheet.MANUAL }
        val ev = cam.ev * cam.evStep
        Cell("EV", if (abs(ev) < .05f) "0.0" else "%+.1f".format(Locale.US, ev), u * 36, "Exposure compensation") { shell.engine.ev(0) }
        Canvas(Modifier.size(u * 60, u * 30).apart().semantics { contentDescription = "Histogram" }) {
            val h = shell.histogram; val w = size.width / h.size
            for (i in h.indices) { val y = max(size.height * h[i].coerceIn(0f, 1f), 1.dp.toPx()); drawRect(Lcd, Offset(i * w, size.height - y), Size(w * .72f, y), alpha = .9f) }
        }
    }
}
/** A new value drops into place. */
@Composable
private fun Slide(v: String, size: TextUnit) {
    val y = remember { Animatable(0f) }; var last by remember { mutableStateOf(v) }
    LaunchedEffect(v) { if (v != last) { last = v; y.snapTo(1f); y.animateTo(0f, spring(.7f, 600f)) } }
    Label(v, Modifier.graphicsLayer { translationY = y.value * this.size.height * .5f; alpha = 1 - y.value.coerceIn(0f, 1f) * .7f }, size, Lcd, true, Condensed, lines = 1)
}

/** Warm backlight, fine display lines, and a window reflection that slides with the light. */
@Composable
private fun Modifier.glass(shape: Shape): Modifier {
    val light = LocalLight.current
    return clip(shape).drawWithContent {
        drawRect(Brush.radialGradient(listOf(Color(0x2EFFAB2E), Color.Transparent), center, size.width * .55f))
        drawContent()
        val gap = 3.dp.toPx(); var y = 0f; while (y < size.height) { drawRect(Color(0x1F000000), Offset(0f, y), Size(size.width, gap / 3)); y += gap }
        val x = size.width * (.5f - light.value.x * .7f); val w = size.width * .13f; val k = size.height * .7f
        for ((o, a) in listOf(0f to .06f, w * 1.35f to .03f)) drawPath(Path().apply { moveTo(x + o + k, 0f); lineTo(x + o + w + k, 0f); lineTo(x + o + w, size.height); lineTo(x + o, size.height); close() }, Color.White, alpha = a)
    }
}

// ------------------------------------------------------------------ filters
@Composable
fun ColumnScope.PanelHead(title: String, action: String, onAction: () -> Unit) = Row(Modifier.fillMaxWidth().height(48.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
    Label(title, size = 19.sp, bold = true)
    Box(Modifier.defaultMinSize(56.dp, 48.dp).pressable(action, onClick = onAction), Alignment.CenterEnd) { Label(action, size = 16.sp, bold = true, color = Amber) }
}

@Composable
fun ColumnScope.FilterPanel(catalog: FilterCatalog, look: Look, favourites: Set<String>, thumbs: Map<String, ImageBitmap>, live: (List<String>) -> Unit, onFavourite: (String) -> Unit, onSelect: (String) -> Unit, onTweak: (Look) -> Unit, action: String = "Done", onNatural: () -> Unit = { onTweak(look.copy(strength = 0)) }, onDone: () -> Unit) {
    var group by remember { mutableStateOf(catalog[look.filter].family) }
    LaunchedEffect(look.filter) { if (group != FAVOURITES && catalog[look.filter].family != group) group = catalog[look.filter].family }
    val list = if (group == FAVOURITES) catalog.all.filter { it.id in favourites } else catalog.all.filter { it.family == group }
    LaunchedEffect(list) { live(list.map { it.id }) }
    DisposableEffect(Unit) { onDispose { live(emptyList()) } }
    PanelHead("Filters", action, onDone)
    val none = look.natural
    Row(Modifier.fillMaxWidth().height(50.dp).pressable("Natural, no filter", Cue.SWITCH, if (none) "Selected" else null) { onNatural() }, verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(22.dp).border(2.dp, if (none) Amber else Quiet, CircleShape).padding(5.dp).background(if (none) Amber else Color.Transparent, CircleShape))
        Label("Natural", Modifier.padding(start = 12.dp), 16.sp, if (none) Amber else Ink, true); Label("No filter", Modifier.padding(start = 8.dp), 15.sp, Quiet)
    }
    Spacer(Modifier.height(6.dp))
    val tabs = rememberLazyListState((catalog.families.indexOf(group)).coerceAtLeast(0)); val row = rememberLazyListState((list.indexOfFirst { it.id == look.filter } - 1).coerceAtLeast(0))
    LaunchedEffect(group) { tabs.animateScrollToItem(catalog.families.indexOf(group).coerceAtLeast(0)) }      // one tab before it stays visible
    LaunchedEffect(group, look.filter) { val i = list.indexOfFirst { it.id == look.filter }; if (row.layoutInfo.visibleItemsInfo.none { it.index == i && it.offset >= 0 && it.offset + it.size <= row.layoutInfo.viewportEndOffset }) row.animateScrollToItem((i - 1).coerceAtLeast(0)) }
    LazyRow(state = tabs, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
        items(listOf(FAVOURITES) + catalog.families) { f ->
            val on = f == group; val shape = RoundedCornerShape(22.dp)
            Box(Modifier.height(44.dp).clip(shape).background(if (on) Amber else Color(0xFF17181A)).pressable(f, state = if (on) "Selected" else null) { group = f }.padding(horizontal = 15.dp), Alignment.Center) { Label(f, color = if (on) Color(0xFF1B1200) else Soft, bold = on) }
        }
    }
    Spacer(Modifier.height(12.dp))
    if (list.isEmpty()) Box(Modifier.height(142.dp).fillMaxWidth(), Alignment.Center) { Label("Tap the star on a filter to keep it here.", color = Soft) }
    else LazyRow(Modifier.height(142.dp), row, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
        items(list, { it.id }) { f ->
            val on = f.id == look.filter && !none
            Column(Modifier.width(96.dp).pressable(f.name, state = if (on) "Selected" else null) { onSelect(f.id) }) {
                Box(Modifier.size(96.dp, 116.dp).clipRound(11.dp).background(Color(0xFF111213)).then(if (on) Modifier.border(2.5.dp, Amber, RoundedCornerShape(11.dp)) else Modifier)) {
                    thumbs[f.id]?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
                    val star = f.id in favourites
                    Box(Modifier.align(Alignment.TopEnd).size(44.dp).pressable(if (star) "Remove ${f.name} from favourites" else "Add ${f.name} to favourites") { onFavourite(f.id) }.padding(12.dp)) { Icon(Icons.STAR, Color(0x99000000), Modifier.fillMaxSize(), 4f); Icon(Icons.STAR, if (star) Amber else Color.White, Modifier.fillMaxSize(), 1.8f, star) }
                }
                Label(f.name, Modifier.padding(top = 4.dp), 14.sp, if (on) Amber else Ink, lines = 1)
            }
        }
    }
    Spacer(Modifier.height(6.dp))
    val e = catalog[look.filter].effects
    @Composable fun Line(name: String, v: Int, enabled: Boolean, set: (Int) -> Unit) = Row(Modifier.fillMaxWidth().height(46.dp).graphicsLayer { alpha = if (enabled) 1f else .35f }, verticalAlignment = Alignment.CenterVertically) {
        Label(name, Modifier.width(74.dp), 15.sp); SlotSlider(v / 100f, name, Modifier.weight(1f).height(44.dp), state = "$v") { if (enabled) set((it * 100).roundToInt()) }; Label("$v", Modifier.width(34.dp), 15.sp, Soft, align = TextAlign.End)
    }
    Line("Strength", look.strength, true) { onTweak(look.copy(strength = it)) }
    Line("Grain", look.grain, e.grain > 0 && !none) { onTweak(look.copy(grain = it)) }
    Line("Glow", look.glow, e.halation + e.bloom + e.diffusion > 0 && !none) { onTweak(look.copy(glow = it)) }
    Line("Blur", look.blur, e.blur > 0 && !none) { onTweak(look.copy(blur = it)) }
}
const val FAVOURITES = "Favourites"

// ------------------------------------------------------------------ settings
@Composable
private fun ColumnScope.SettingsPanel(shell: Shell, cam: CameraState) {
    val s = shell.settings
    PanelHead("Settings", "Done") { shell.sheet = Sheet.NONE }
    Column(Modifier.verticalScroll(rememberScrollState())) {
        @Composable fun Row1(t: String, note: String?, end: @Composable () -> Unit) {
            Row(Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(vertical = 8.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                Column(Modifier.weight(1f).padding(end = 14.dp)) { Label(t, size = 16.sp); if (note != null) Label(note, size = 14.sp, color = Quiet) }; end()
            }
            Box(Modifier.fillMaxWidth().height(1.dp).background(Color(0x14FFFFFF)))
        }
        @Composable fun Switch(t: String, note: String?, on: Boolean, set: (Boolean) -> Unit) = Row1(t, note) { Toggle(on, t, set) }
        Row1("Save format", if (s.png) "Lossless, 16 bits per colour. Large files." else "Quality 100, full colour detail. Smaller files.") {
            Row(Modifier.pit(RoundedCornerShape(12.dp)).padding(3.dp)) { for (p in listOf(true, false)) Box(Modifier.size(62.dp, 42.dp).clipRound(10.dp).background(if (s.png == p) Amber else Color.Transparent).pressable(if (p) "PNG" else "JPEG 100", Cue.SWITCH, if (s.png == p) "Selected" else null) { shell.change { it.copy(png = p) } }, Alignment.Center) { Label(if (p) "PNG" else "JPEG", size = 14.sp, bold = true, color = if (s.png == p) Color(0xFF1B1200) else Soft) } }
        }
        Switch("Also save the unfiltered original", "Adds the untouched photo to your gallery. The app always keeps its own copy.", s.exportOriginal) { v -> shell.change { it.copy(exportOriginal = v) } }
        val full = shell.engine.fullSensor; val now = if (s.capture == Capture.FULL && full == null) Capture.PHONE else s.capture
        Column(Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
            Label("Photo quality", size = 16.sp)
            Row(Modifier.padding(vertical = 9.dp).fillMaxWidth().pit(RoundedCornerShape(12.dp)).padding(3.dp)) {
                for ((c, n) in listOfNotNull(Capture.PHONE to "Best", Capture.BURST to "Burst", if (full != null) Capture.FULL to "Full sensor" else null)) Box(Modifier.weight(1f).height(44.dp).clipRound(10.dp).background(if (now == c) Amber else Color.Transparent).pressable("Photo quality $n", Cue.SWITCH, if (now == c) "Selected" else null) { shell.change { it.copy(capture = c) } }, Alignment.Center) { Label(n, size = 15.sp, bold = true, color = if (now == c) Color(0xFF1B1200) else Soft) }
            }
            Label(when (now) {
                Capture.PHONE -> "Your phone's own photo processing. Best for almost everything."
                Capture.BURST -> "Merges up to 10 plain photos. Low noise, but without the phone's HDR."
                Capture.FULL -> "%d MP at 1×. For bright, still scenes; more noise and a slower shutter button.".format(full!!.width.toLong() * full.height / 1_000_000)
            }, size = 14.sp, color = Quiet)
        }
        if (now == Capture.BURST) Switch("Add detail from longer lenses", "Also takes photos through the telephoto and fuses their detail into the middle.", s.lensZoom) { v -> shell.change { it.copy(lensZoom = v) } }
        if (now == Capture.PHONE && cam.hasNight) Switch("Night mode", "Your phone's own night mode. Hold still for a few seconds.", s.night) { v -> shell.change { it.copy(night = v) } }
        if (cam.hasRaw) Switch("Also keep a RAW file", "For editing on a computer. Your phone may process the photo less.", s.raw) { v -> shell.change { it.copy(raw = v) } }
        Row1("Now taking", listOfNotNull(cam.photoSize?.let { "${it.width} × ${it.height}" }, when (cam.method) { Method.SINGLE -> cam.maker?.let { "phone's $it mode" } ?: "phone's standard processing"; Method.BURST, Method.JPEG_BURST -> "burst"; Method.FULL_SENSOR -> "full sensor" }).joinToString(", ")) {}
        Row1("Manual ISO, shutter and white balance", null) { Pill("Open", Modifier.size(84.dp, 44.dp)) { shell.sheet = Sheet.MANUAL } }
        Switch("Level", null, s.level) { v -> shell.change { it.copy(level = v) } }
        Switch("Volume keys take photos", null, s.volumeShutter) { v -> shell.change { it.copy(volumeShutter = v) } }
        Switch("Haptics", null, s.haptics) { v -> shell.change { it.copy(haptics = v) } }
        Switch("Camera sounds", if (!s.sounds) null else if (shell.feel.muted) "Your phone is on silent, so they are off right now." else if (shell.feel.volumeOff) "Your media volume is at zero." else "They follow your media volume.", s.sounds) { v -> shell.change { it.copy(sounds = v) } }
        if (s.sounds) {
            Row(Modifier.fillMaxWidth().height(56.dp), verticalAlignment = Alignment.CenterVertically) { Label("Loudness", Modifier.width(88.dp), 16.sp); SlotSlider(s.loudness / 100f, "Loudness", Modifier.weight(1f).height(44.dp), 10, "${s.loudness}") { v -> shell.change { it.copy(loudness = (v * 100).roundToInt()) } } }
            Switch("Sounds when the phone is silent", null, s.soundsWhenSilent) { v -> shell.change { it.copy(soundsWhenSilent = v) } }
        }
    }
}

@Composable
private fun ColumnScope.ManualPanel(shell: Shell, cam: CameraState) {
    PanelHead("Manual", "Done") { shell.sheet = Sheet.NONE }
    val m = cam.manual; val e = shell.engine
    @Composable fun Dial(t: String, v: String, auto: Boolean, at: Float, set: (Float) -> Unit, reset: () -> Unit) {
        Row(Modifier.fillMaxWidth().height(58.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.width(78.dp)) { Label(t, size = 14.sp, color = Soft); Label(v, size = 18.sp, color = if (auto) Ink else Amber, family = Condensed, bold = true) }
            SlotSlider(at.coerceIn(0f, 1f), t, Modifier.weight(1f).height(48.dp), 24, v, set); Pill("Auto", Modifier.size(62.dp, 44.dp), if (auto) Amber else Ink, "$t automatic", onClick = reset)
        }
    }
    fun log(v: Double, a: Double, b: Double) = (ln(v / a) / ln(b / a)).toFloat()
    fun exp(p: Float, a: Double, b: Double) = a * (b / a).pow(p.toDouble())
    val iso = cam.isoRange; val sh = cam.shutterRange
    if (iso != null && sh != null) {
        Dial("ISO", "${m.iso ?: cam.iso ?: "–"}", m.iso == null, log((m.iso ?: cam.iso ?: iso.lower).toDouble(), iso.lower.toDouble(), iso.upper.toDouble()), { e.manual(m.copy(iso = exp(it, iso.lower.toDouble(), iso.upper.toDouble()).roundToInt())) }) { e.manual(m.copy(iso = null)) }
        Dial("Shutter", shutterText(m.shutterNs ?: cam.shutterNs), m.shutterNs == null, log((m.shutterNs ?: cam.shutterNs ?: 10_000_000L).toDouble(), sh.lower.toDouble(), sh.upper.toDouble()), { e.manual(m.copy(shutterNs = exp(it, sh.lower.toDouble(), sh.upper.toDouble()).toLong())) }) { e.manual(m.copy(shutterNs = null)) }
        if (m.exposure && (m.iso == null || m.shutterNs == null)) Label("The other value stays where it was when you took over.", size = 14.sp, color = Quiet)
    } else Label("This camera does not let apps set ISO and shutter speed. The exposure dial still works.", Modifier.padding(vertical = 10.dp), color = Soft)
    cam.kelvinRange?.let { k ->
        Dial("White", m.kelvin?.let { "$it K" } ?: "Auto", m.kelvin == null, ((m.kelvin ?: 5200) - k.lower) / (k.upper - k.lower).toFloat(), { e.manual(m.copy(kelvin = ((k.lower + it * (k.upper - k.lower)) / 50).roundToInt() * 50, awb = null)) }) { e.manual(m.copy(kelvin = null)) }
    }
    val modes = listOf(2 to "Bulb", 3 to "Tube", 5 to "Daylight", 6 to "Cloudy", 8 to "Shade").filter { it.first in cam.whiteBalance }
    if (modes.isNotEmpty()) {
        Label("White balance", Modifier.padding(top = 10.dp, bottom = 8.dp), 14.sp, Soft)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(listOf<Pair<Int?, String>>(null to "Auto") + modes) { (id, n) -> val on = m.awb == id && m.kelvin == null; Box(Modifier.height(46.dp).clipRound(23.dp).background(if (on) Amber else Color(0xFF17181A)).pressable("White balance $n", Cue.SWITCH, if (on) "Selected" else null) { e.manual(m.copy(awb = id, kelvin = null)) }.padding(horizontal = 16.dp), Alignment.Center) { Label(n, color = if (on) Color(0xFF1B1200) else Ink, bold = on) } }
        }
    }
    Spacer(Modifier.height(8.dp))
}
