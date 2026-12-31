package com.iamsandeshk.kesar.ui

import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.*
import com.iamsandeshk.kesar.data.*
import com.iamsandeshk.kesar.feel.Cue
import com.iamsandeshk.kesar.gl.Developer
import com.iamsandeshk.kesar.imaging.Ratio
import com.iamsandeshk.kesar.imaging.centreCrop
import com.iamsandeshk.kesar.save.Darkroom
import com.iamsandeshk.kesar.save.DevelopWorker
import kotlinx.coroutines.*
import java.io.File
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

@Composable
fun rememberImage(f: File, version: Any): ImageBitmap? {
    var b by remember(f.path) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(f.path, version) { b = withContext(Dispatchers.IO) { if (f.exists()) BitmapFactory.decodeFile(f.path)?.asImageBitmap() else null } }
    return b
}

fun sizeText(b: Long): String = if (b >= 1_000_000) "%.1f MB".format(Locale.US, b / 1e6) else "%d KB".format(Locale.US, b / 1000)

@Composable
private fun Bar(title: String, onBack: () -> Unit, end: @Composable () -> Unit = {}) = Row(Modifier.fillMaxWidth().height(64.dp).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
    RoundButton(Icons.BACK, "Back", 46.dp, onClick = onBack); Label(title, Modifier.weight(1f).padding(horizontal = 14.dp), 19.sp, bold = true, lines = 1); end()
}

@Composable
fun GalleryScreen(shell: Shell) {
    val photos by shell.library.photos.collectAsState(); BackHandler { shell.screen = Screen.Camera }
    Column(Modifier.fillMaxSize().body().safeDrawingPadding()) {
        Bar("Gallery", { shell.screen = Screen.Camera })
        if (photos.isEmpty()) Box(Modifier.fillMaxSize().padding(40.dp), Alignment.Center) { Label("Photos you take with Kesar appear here, together with their untouched originals.", size = 16.sp, color = Soft, align = TextAlign.Center) }
        else LazyVerticalGrid(GridCells.Adaptive(112.dp), Modifier.fillMaxSize().padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp), contentPadding = PaddingValues(bottom = 16.dp)) {
            items(photos, { it.id }) { p ->
                val img = rememberImage(shell.library.thumb(p.id), p.exports.size)
                Box(Modifier.fillMaxWidth().aspectRatio(.75f).clipRound(6.dp).background(Color(0xFF101112)).pressable("Photo, ${shell.catalog.name(p.look)}") { shell.screen = Screen.Photo(p.id) }, Alignment.Center) {
                    if (img != null) Image(img, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                    if (p.stage != Stage.READY) Label(if (p.stage == Stage.FAILED) "Not saved" else "Developing…", Modifier.background(Color(0xB0000000), RoundedCornerShape(8.dp)).padding(horizontal = 8.dp, vertical = 3.dp), 14.sp, if (p.stage == Stage.FAILED) Coral else Lcd)
                }
            }
        }
    }
}

private fun exists(c: Context, uri: String) = runCatching { c.contentResolver.openAssetFileDescriptor(Uri.parse(uri), "r")!!.close() }.isSuccess

@Composable
fun PhotoScreen(shell: Shell, id: String) {
    val photos by shell.library.photos.collectAsState(); val context = LocalContext.current; val scope = rememberCoroutineScope()
    var asking by remember { mutableStateOf(false) }
    BackHandler { if (asking) asking = false else shell.screen = Screen.Gallery }
    if (photos.isEmpty()) { LaunchedEffect(Unit) { shell.screen = Screen.Gallery }; return }
    val pager = rememberPagerState(photos.indexOfFirst { it.id == id }.coerceAtLeast(0)) { photos.size }
    var zoomed by remember { mutableStateOf(false) }
    val p = photos[pager.currentPage.coerceIn(photos.indices)]
    Box(Modifier.fillMaxSize().body()) {
        Column(Modifier.fillMaxSize().safeDrawingPadding()) {
            Bar(shell.catalog.name(p.look), { shell.screen = Screen.Gallery })
            HorizontalPager(pager, Modifier.weight(1f).fillMaxWidth(), userScrollEnabled = !zoomed, key = { photos.getOrNull(it)?.id ?: it }) { i ->
                val q = photos.getOrNull(i) ?: return@HorizontalPager
                val img = rememberImage(shell.library.view(q.id), q.exports.size) ?: rememberImage(shell.library.thumb(q.id), q.exports.size)
                Box(Modifier.fillMaxSize().padding(horizontal = 12.dp), Alignment.Center) {
                    if (img != null) ZoomImage(img, q.latest, shell.catalog.name(q.look), i == pager.currentPage) { zoomed = it }
                    else Label(if (q.stage == Stage.FAILED) "" else "Developing…", size = 17.sp, color = Lcd)
                }
            }
            Column(Modifier.fillMaxWidth().padding(16.dp)) {
                val e = p.latest
                if (e != null) {
                    Label("${e.w} × ${e.h}, ${if (e.mime == "image/png") "PNG" else "JPEG 100"} ${e.bits}-bit, ${sizeText(e.bytes)}", size = 17.sp, bold = true)
                    val how = when (p.kind) { Kind.SINGLE -> "Single photo"; Kind.FULL_SENSOR -> "Full-sensor photo"; Kind.BURST -> "Detail burst" } + if (p.dng) " with DNG" else ""
                    Label("$how. ${p.note?.substringBeforeLast(";")?.replace(Regex(" \\([^)]*\\)"), "")?.replaceFirstChar { it.uppercase() }?.plus(". ") ?: ""}${DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(p.taken))}", Modifier.padding(top = 3.dp), 14.sp, Soft)
                }
                if (p.stage == Stage.FAILED) Label("This photo could not be finished (${p.error}). Its original is safe.", Modifier.padding(top = 4.dp), 15.sp, Coral)
                else if (e == null || p.stage != Stage.READY) Label("Developing at full size in the background…", Modifier.padding(top = 4.dp), 15.sp, Lcd)
                Spacer(Modifier.height(14.dp))
                val can = p.stage == Stage.READY || p.exports.isNotEmpty()
                Row(horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                    if (p.stage == Stage.FAILED) Pill("Try again", Modifier.weight(1f).height(50.dp)) { DevelopWorker.enqueue(context, p.id, shell.settings); shell.library.update(p.id) { it.copy(stage = Stage.WAITING) } }
                    else Pill("Re-edit", Modifier.weight(1f).height(50.dp), enabled = can && p.stage == Stage.READY) { shell.screen = Screen.Edit(p.id) }
                    Pill("Share", Modifier.weight(1f).height(50.dp), enabled = can) { e?.let {
                        if (exists(context, it.uri)) context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType(it.mime).putExtra(Intent.EXTRA_STREAM, Uri.parse(it.uri)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION).apply { clipData = android.content.ClipData.newRawUri(null, Uri.parse(it.uri)) }, null))
                        else shell.say("The saved file was removed from the phone. Re-edit to save it again.", 3500)
                    } }
                    Pill("Delete", Modifier.weight(1f).height(50.dp), Coral) { asking = true }
                }
                shell.message?.let { Label(it, Modifier.padding(top = 10.dp), 15.sp, Amber) }
            }
        }
        if (asking) Ask("Delete this photo?", "The ${if (p.exports.size > 1) "${p.exports.size} saved files" else "saved file"} and the untouched original will be removed. This cannot be undone.", { asking = false }) {
            asking = false; val n = photos.size; scope.launch(Dispatchers.IO) { shell.library.delete(p.id) }; shell.feel.play(Cue.TRASH); if (n == 1) shell.screen = Screen.Gallery
        }
    }
}

@Composable
private fun Ask(title: String, text: String, onNo: () -> Unit, onYes: () -> Unit) = Box(Modifier.fillMaxSize().background(Color(0xA6000000)).pointerInput(Unit) { detectTapGestures { onNo() } }, Alignment.Center) {
    Column(Modifier.padding(28.dp).widthIn(max = 380.dp).knob(RoundedCornerShape(22.dp)).pointerInput(Unit) { detectTapGestures { } }.padding(22.dp)) {
        Label(title, size = 20.sp, bold = true); Label(text, Modifier.padding(top = 8.dp, bottom = 20.dp), 16.sp, Soft)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) { Pill("Keep", Modifier.weight(1f).height(50.dp), onClick = onNo); Pill("Delete", Modifier.weight(1f).height(50.dp), Coral, "Delete for good", onClick = onYes) }
    }
}

/** The saved file itself, for looking closely. Only pictures over 4096 pixels are reduced, because no screen texture holds more. */
internal fun closeUp(c: Context, e: Export): ImageBitmap? = runCatching {
    var s = 1; while (maxOf(e.w, e.h) / s > 4096) s *= 2
    c.contentResolver.openInputStream(Uri.parse(e.uri)).use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = s; inPreferredConfig = android.graphics.Bitmap.Config.ARGB_8888 }) }?.asImageBitmap()
}.onFailure { if (it is OutOfMemoryError) android.util.Log.w("Kesar", "close view needs too much memory") }.getOrNull()

@Composable
private fun ZoomImage(small: ImageBitmap, file: Export?, name: String, current: Boolean, onZoomed: (Boolean) -> Unit) {
    var z by remember { mutableFloatStateOf(1f) }; var o by remember { mutableStateOf(Offset.Zero) }
    LaunchedEffect(current) { if (!current) { z = 1f; o = Offset.Zero } }
    val context = LocalContext.current; var sharp by remember(file) { mutableStateOf<ImageBitmap?>(null) }; val near by remember { derivedStateOf { z > 1.2f } }
    LaunchedEffect(near, current, file) { if (!current) sharp = null else if (near && sharp == null && file != null) sharp = withContext(Dispatchers.IO) { closeUp(context, file) } }
    val img = sharp ?: small
    fun set(nz: Float, no: Offset, w: Int, h: Int) { z = nz.coerceIn(1f, 8f); val mx = w * (z - 1) / 2; val my = h * (z - 1) / 2; o = Offset(no.x.coerceIn(-mx, mx), no.y.coerceIn(-my, my)); onZoomed(z > 1.01f) }
    Box(Modifier.fillMaxSize().clipToBounds().semantics { contentDescription = "Photo, $name" }
        .pointerInput(Unit) { detectTapGestures(onDoubleTap = { t -> val c = Offset(size.width / 2f, size.height / 2f); if (z > 1f) set(1f, Offset.Zero, size.width, size.height) else set(3f, (c - t) * 2f, size.width, size.height) }) }
        .pointerInput(Unit) {
            awaitEachGesture {
                awaitFirstDown(false)
                while (true) {
                    val e = awaitPointerEvent(); if (e.changes.none { it.pressed }) break
                    if (e.changes.count { it.pressed } > 1 || z > 1.01f) {
                        val k = e.calculateZoom(); val c = e.calculateCentroid(false).let { if (it == Offset.Unspecified) Offset.Zero else it - Offset(size.width / 2f, size.height / 2f) }; val nz = (z * k).coerceIn(1f, 8f)
                        set(nz, (o - c) * (nz / z) + c + e.calculatePan(), size.width, size.height); e.changes.forEach { it.consume() }
                    }
                }
            }
        }, Alignment.Center) { Image(img, null, Modifier.fillMaxSize().graphicsLayer { scaleX = z; scaleY = z; translationX = o.x; translationY = o.y }, filterQuality = FilterQuality.High) }
}

/** Changes filters on the untouched original; saving renders every pixel again. */
@Composable
fun EditScreen(shell: Shell, id: String) {
    val context = LocalContext.current; val photo = remember(id) { shell.library[id] }
    if (photo == null) { LaunchedEffect(Unit) { shell.screen = Screen.Gallery }; return }
    var look by remember { mutableStateOf(photo.look) }; var ratio by remember { mutableStateOf(photo.ratio) }; var raw by remember { mutableStateOf(false) }
    var shown by remember { mutableStateOf<ImageBitmap?>(null) }; val thumbs = remember { mutableStateMapOf<String, ImageBitmap>() }; var wanted by remember { mutableStateOf(emptyList<String>()) }
    var failed by remember { mutableStateOf(false) }
    val lab = remember { Lab(context, shell.catalog, shell.library, photo) }
    DisposableEffect(lab) { onDispose { lab.close() } }
    LaunchedEffect(look, ratio, raw) { try { shown = lab.render(if (raw) look.copy(strength = 0) else look, ratio) } catch (e: Exception) { if (e is CancellationException) throw e; android.util.Log.e("Kesar", "editor", e); failed = true } }
    LaunchedEffect(wanted, ratio) { for (f in wanted) lab.thumb(Look(f), ratio)?.let { thumbs[f] = it } }
    fun leave() { shell.screen = Screen.Photo(id) }
    BackHandler { leave() }
    Column(Modifier.fillMaxSize().body().safeDrawingPadding()) {
        Bar("Re-edit", { leave() }) { Pill(ratio.label, Modifier.size(62.dp, 44.dp), Amber, "Ratio ${ratio.label}") { ratio = if (ratio == Ratio.SQUARE) Ratio.FOUR_THREE else Ratio.SQUARE } }
        Box(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 12.dp).semantics { contentDescription = "Photo preview. Hold to see the original." }.pointerInput(Unit) { detectTapGestures(onPress = { val j = withTimeoutOrNull(250) { tryAwaitRelease() }; if (j == null) { raw = true; tryAwaitRelease(); raw = false } }) }, Alignment.Center) {
            shown?.let { Image(it, null, Modifier.fillMaxSize(), filterQuality = FilterQuality.High) } ?: Label(if (failed) "The original could not be opened." else "Opening the original…", color = if (failed) Coral else Lcd)
            if (raw) Label("Original", Modifier.align(Alignment.TopCenter).padding(10.dp).background(Color(0xB8000000), RoundedCornerShape(16.dp)).padding(horizontal = 14.dp, vertical = 5.dp), bold = true)
        }
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
            FilterPanel(shell.catalog, look, shell.settings.favourites, thumbs, { wanted = it }, shell::favourite, { look = Look(it) }, { look = it }, "Save") {
                if (look != photo.look || ratio != photo.ratio) {
                    shell.library.update(id) { it.copy(look = look, ratio = ratio, stage = Stage.WAITING) }; shell.feel.play(Cue.LOCK)
                    DevelopWorker.enqueue(context.applicationContext, id, shell.settings.copy(exportOriginal = false))
                }
                leave()
            }
        }
    }
}

/** One thread that owns the editor's GPU context. */
private class Lab(context: Context, private val catalog: FilterCatalog, private val lib: Library, private val photo: Photo) {
    private val thread = Executors.newSingleThreadExecutor().asCoroutineDispatcher(); private val room = Darkroom(context, catalog, lib)
    private var dev: Developer? = null; private val open = HashMap<Pair<Ratio, Int>, Developer.Session>(); private var closed = false
    private fun session(r: Ratio, short: Int) = open.getOrPut(r to short) { val d = dev ?: Developer(catalog).also { dev = it }; room.open(photo).use { s -> d.Session(s, centreCrop(s.width, s.height, r), short) } }
    suspend fun render(l: Look, r: Ratio) = withContext(thread) { session(r, 900).render(l).asImageBitmap() }
    suspend fun thumb(l: Look, r: Ratio) = withContext(thread) { if (closed) null else session(r, 220).render(l).asImageBitmap() }
    fun close() { thread.executor.execute { closed = true; open.values.forEach { it.close() }; dev?.close() }; thread.close() }
}
