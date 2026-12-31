package com.iamsandeshk.kesar.ui

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import com.iamsandeshk.kesar.App
import com.iamsandeshk.kesar.camera.CameraEngine
import com.iamsandeshk.kesar.data.*
import com.iamsandeshk.kesar.feel.Cue
import com.iamsandeshk.kesar.feel.Feel
import com.iamsandeshk.kesar.gl.ViewState
import com.iamsandeshk.kesar.gl.Viewfinder
import com.iamsandeshk.kesar.imaging.Ratio
import com.iamsandeshk.kesar.save.DevelopWorker
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first

enum class Sheet { NONE, FILTERS, SETTINGS, MANUAL }

sealed interface Screen {
    data object Camera : Screen
    data object Gallery : Screen
    data class Photo(val id: String) : Screen
    data class Edit(val id: String) : Screen
}

/** Everything the camera screen shows and does, kept apart from how it is drawn. */
class Shell(context: Context, owner: LifecycleOwner, val scope: CoroutineScope) {
    private val app = context.applicationContext as App
    val catalog = app.catalog
    val library = app.library
    val feel = Feel(context)
    var problem by mutableStateOf<String?>(null)
    val view = Viewfinder(catalog) { e -> scope.launch { android.util.Log.e("Kesar", "viewfinder: $e"); problem = "The live filter view stopped working on this phone." } }
    /** Follows the activity, but lets the camera rest while another screen is open. */
    private val watch = object : LifecycleOwner { override val lifecycle = LifecycleRegistry(this) }
    private var outer = Lifecycle.State.INITIALIZED
    private var away = false
    private var rest: Job? = null
    private fun follow() { val s = if (away) minOf(outer, Lifecycle.State.CREATED) else outer; if (s != watch.lifecycle.currentState && !(s == Lifecycle.State.DESTROYED && watch.lifecycle.currentState == Lifecycle.State.INITIALIZED)) watch.lifecycle.currentState = s }
    val engine = CameraEngine(context, watch, view, library, scope)

    var settings by mutableStateOf(Settings()); private set
    var loaded by mutableStateOf(false); private set
    private var shownSheet by mutableStateOf(Sheet.NONE)
    var sheet: Sheet
        get() = shownSheet
        set(v) { if (v != shownSheet) { if (v == Sheet.NONE) feel.play(Cue.CLOSE) else if (shownSheet == Sheet.NONE) feel.play(Cue.OPEN); shownSheet = v } }
    private var shownScreen by mutableStateOf<Screen>(Screen.Camera)
    var screen: Screen
        get() = shownScreen
        set(v) {
            shownScreen = v; rest?.cancel()
            if (v == Screen.Camera) { away = false; follow() }
            else if (!away) rest = scope.launch { delay(8000); while (engine.state.value.busy) delay(300); away = true; follow() }        // a quick look at a photo keeps the camera warm
        }
    var message by mutableStateOf<String?>(null); private set
    var countdown by mutableIntStateOf(0); private set
    var blink by mutableIntStateOf(0); private set
    var comparing by mutableStateOf(false); private set
    var flashing by mutableStateOf(false)
    var turn by mutableIntStateOf(0); private set
    var histogram by mutableStateOf(FloatArray(32))
    val thumbs = mutableStateMapOf<String, ImageBitmap>()
    private var timer: Job? = null
    private var note: Job? = null

    val cameraRests get() = watch.lifecycle.currentState < Lifecycle.State.STARTED

    init {
        owner.lifecycle.addObserver(LifecycleEventObserver { _, e -> outer = e.targetState; follow() })
        view.onHistogram = { h -> scope.launch { histogram = h } }
        scope.launch {
            settings = app.settings.flow.first(); loaded = true; touch(); show()
            DevelopWorker.resume(app, library.photos.value, settings)
        }
        engine.screenFlash = object : androidx.camera.core.ImageCapture.ScreenFlash {
            override fun apply(expirationTimeMillis: Long, listener: androidx.camera.core.ImageCapture.ScreenFlashListener) { scope.launch { flashing = true; delay(350); listener.onCompleted() } }
            override fun clear() { scope.launch { flashing = false } }
        }
    }

    val filter get() = catalog[settings.look.filter]
    /** What the display says: the filter in use, or Natural. */
    val lookName get() = catalog.name(settings.shown)
    private fun touch() { feel.haptics = settings.haptics; feel.sounds = settings.sounds; feel.whenSilent = settings.soundsWhenSilent; val l = settings.loudness / 100f; feel.loudness = l * l }

    private fun show() { view.state = view.state.copy(look = settings.shown, ratio = settings.ratio, original = comparing, turn = turn) }

    fun change(f: (Settings) -> Settings) {
        settings = f(settings); touch(); show(); engine.apply(settings)
        scope.launch(Dispatchers.IO) { app.settings.update { settings } }        // whichever write runs last stores the newest value
    }

    fun say(t: String, ms: Long = 1300) { note?.cancel(); message = t; note = scope.launch { delay(ms); message = null } }

    fun select(id: String) { if (id != settings.look.filter || !settings.filterOn) { change { it.copy(look = it.tweaks[id] ?: Look(id), filterOn = true) }; say(catalog[id].name, 900) } }
    /** Natural leaves the photo as the camera made it; the wheel keeps its place for when the filter comes back. */
    fun natural(on: Boolean = settings.filterOn) { if (on == settings.filterOn) { change { it.copy(filterOn = !on) }; say(lookName, 900) } }
    fun step(by: Int) { val n = catalog.all.size; feel.play(Cue.WHEEL); select(catalog.all[Math.floorMod(catalog.index(settings.look.filter) + by, n)].id) }
    fun tweak(l: Look) = change { if (l.natural) it.copy(filterOn = false) else it.copy(look = l, filterOn = true, tweaks = it.tweaks + (l.filter to l)) }
    fun favourite(id: String) = change { it.copy(favourites = if (id in it.favourites) it.favourites - id else it.favourites + id) }
    fun compare(on: Boolean) { if (comparing != on) { comparing = on; show(); if (on) { note?.cancel(); message = "Original" } else message = null } }
    fun ratio() { feel.play(Cue.SWITCH); change { it.copy(ratio = if (it.ratio == Ratio.SQUARE) Ratio.FOUR_THREE else Ratio.SQUARE) } }
    fun timer() { change { it.copy(timer = when (it.timer) { 0 -> 3; 3 -> 10; else -> 0 }) }; say(if (settings.timer == 0) "Timer off" else "Timer ${settings.timer} s") }
    fun turned(d: Int) { if (d != turn) { turn = d; engine.turned(d); show() } }

    fun live(ids: List<String>) = view.thumbnails(ids, if (ids.isEmpty()) null else { id, b: Bitmap -> scope.launch { thumbs[id] = b.asImageBitmap() } })

    fun flip() { if (engine.state.value.busy) return; feel.play(Cue.FLIP); scope.launch { try { engine.flip() } catch (e: Exception) { if (e is CancellationException) throw e; say("The other camera could not be opened") } } }

    /** Shutter button and volume keys both arrive here. */
    fun fire() {
        if (timer?.isActive == true) { timer?.cancel(); countdown = 0; say("Timer cancelled"); return }
        val s = engine.state.value
        if (!s.ready || s.busy || s.error != null) { feel.play(Cue.REFUSE); return }
        timer = scope.launch {
            for (i in settings.timer downTo 1) { countdown = i; feel.play(if (i == 1) Cue.LAST else Cue.COUNT); delay(1000) }
            countdown = 0
            scope.launch { take() }        // no longer cancellable once the camera is working
        }
    }

    private suspend fun take() {
        try {
            val p = engine.shoot(settings.shown, settings.ratio) { blink++; feel.play(Cue.SHUTTER) }
            feel.play(Cue.WIND); DevelopWorker.enqueue(app, p.id, settings)
        } catch (e: Exception) {
            if (e is CancellationException && !scope.isActive) throw e
            android.util.Log.e("Kesar", "photo failed", e); feel.play(Cue.REFUSE); say("The photo was not taken. Please try again.", 3000)
        }
    }

    fun close() { engine.close(); view.release(); feel.release() }
}
