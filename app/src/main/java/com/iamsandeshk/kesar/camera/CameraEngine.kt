@file:OptIn(androidx.camera.camera2.interop.ExperimentalCamera2Interop::class)

package com.iamsandeshk.kesar.camera

import android.content.Context
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.TotalCaptureResult
import android.hardware.display.DisplayManager
import android.os.Build
import android.util.Range
import android.util.Size
import android.view.Display
import android.view.Surface
import androidx.camera.camera2.interop.Camera2CameraControl
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.CaptureRequestOptions
import androidx.camera.core.*
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.extensions.ExtensionMode
import androidx.camera.extensions.ExtensionsManager
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.lifecycle.awaitInstance
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.iamsandeshk.kesar.data.*
import com.iamsandeshk.kesar.gl.Viewfinder
import com.iamsandeshk.kesar.imaging.Orientation
import com.iamsandeshk.kesar.imaging.Ratio
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.util.concurrent.Executors
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.abs

/** null means automatic. */
data class Manual(val iso: Int? = null, val shutterNs: Long? = null, val awb: Int? = null, val kelvin: Int? = null) {
    val exposure get() = iso != null || shutterNs != null
}

data class CameraState(
    val ready: Boolean = false,
    val error: String? = null,
    val front: Boolean = false,
    val hasFront: Boolean = true,
    val lenses: List<Lens> = emptyList(),
    val zoom: Float = 1f,
    val zoomRange: Range<Float> = Range(1f, 1f),
    val ev: Int = 0, val evRange: Range<Int> = Range(0, 0), val evStep: Float = 1f / 3,
    val hasFlash: Boolean = false,
    val isoRange: Range<Int>? = null, val shutterRange: Range<Long>? = null,
    val whiteBalance: List<Int> = emptyList(), val kelvinRange: Range<Int>? = null,
    val manual: Manual = Manual(),
    val locked: Boolean = false,
    val iso: Int? = null, val shutterNs: Long? = null,
    val busy: Boolean = false,
    /** Upright size of the untouched photo that the shutter would take now. */
    val photoSize: Size? = null,
    val method: Method = Method.SINGLE,
    /** Name of the maker's processing mode in use, when the phone opens one to apps. */
    val maker: String? = null,
    val hasNight: Boolean = false, val hasRaw: Boolean = false,
)

enum class Method { SINGLE, BURST, JPEG_BURST, FULL_SENSOR }

@androidx.annotation.OptIn(androidx.camera.camera2.interop.ExperimentalCamera2Interop::class)
class CameraEngine(private val context: Context, private val owner: LifecycleOwner, private val view: Viewfinder, private val library: Library, private val scope: CoroutineScope) {
    private val main = ContextCompat.getMainExecutor(context)
    private val frames = Executors.newSingleThreadExecutor()
    private val display: Display = context.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
    private val _state = MutableStateFlow(CameraState())
    val state: StateFlow<CameraState> = _state
    private var provider: ProcessCameraProvider? = null
    private var units = emptyList<CameraUnit>()
    private lateinit var unit: CameraUnit
    private var camera: Camera? = null
    private var capture: ImageCapture? = null
    private var analysis: ImageAnalysis? = null
    private var rawToo = false
    private var settings = Settings()
    private var bound: List<Any?>? = null
    private var turn = 0
    private var trouble: Job? = null
    /** Tests switch this off to take the path of phones that cannot stream full-size frames. */
    @androidx.annotation.VisibleForTesting var streams = true
    /** Tests on slow emulators expose every frame for this long, or camera messages arrive faster than they can be handled. */
    @androidx.annotation.VisibleForTesting var exposeNs: Long? = null
    var screenFlash: ImageCapture.ScreenFlash? = null
    private val facts = ArrayDeque<FrameFacts>()
    /** Waiting times are multiplied by this; tests on slow emulated cameras raise it. */
    @androidx.annotation.VisibleForTesting var patience = 1L
    /** Emulated cameras zoom without changing lenses; tests may accept that to run the whole path. */
    @androidx.annotation.VisibleForTesting var trustZoom = false

    // ---------------------------------------------------------------- set-up
    private val changing = kotlinx.coroutines.sync.Mutex()
    /** Lenses do not change while the app runs, so each side is examined once. */
    private val known = java.util.concurrent.ConcurrentHashMap<Boolean, List<CameraUnit>>()
    /** The first stream set each camera accepted; the refused ones before it are not tried again. */
    private val accepted = HashMap<List<Any?>, Int>()

    // The maker's own photo modes (HDR, Auto, Night), offered to apps through CameraX Extensions.
    private var extensions: ExtensionsManager? = null
    private val modes = HashMap<String, List<Int>>()
    private val refused = HashSet<Pair<String, Int>>()
    private val makerZoom = HashMap<Pair<String, Int>, Range<Float>>()
    private val makerEv = HashMap<Pair<String, Int>, Boolean>()
    private var mode = ExtensionMode.NONE

    private fun only(u: CameraUnit) = CameraSelector.Builder().addCameraFilter { l -> l.filter { Camera2CameraInfo.from(it).cameraId == u.id } }.build()

    private suspend fun findModes(p: ProcessCameraProvider, all: List<CameraUnit>) {
        try {
            val x = extensions ?: withTimeoutOrNull(4000 * patience) {
                val f = ExtensionsManager.getInstanceAsync(context, p)
                suspendCancellableCoroutine<ExtensionsManager> { k -> f.addListener({ runCatching { f.get() }.fold({ if (k.isActive) k.resume(it) }, { if (k.isActive) k.resumeWithException(it) }) }, main) }
            }?.also { extensions = it } ?: return
            for (u in all) if (u.id !in modes) modes[u.id] = withContext(Dispatchers.Default) { listOf(ExtensionMode.AUTO, ExtensionMode.HDR, ExtensionMode.NIGHT).filter { x.isExtensionAvailable(only(u), it) } }
            android.util.Log.i("Kesar", "maker modes $modes")
        } catch (e: Exception) { if (e is CancellationException) throw e; android.util.Log.w("Kesar", "the phone's extra photo modes are not usable", e) }
    }

    /** The maker mode that fits the present settings; NONE where it would ignore something the person has set. */
    private fun makerMode(): Int {
        val s = state.value; val has = modes[unit.id].orEmpty().filter { (unit.id to it) !in refused }
        if (settings.capture != Capture.PHONE || settings.raw || settings.flash != Flash.OFF || s.manual != Manual()) return ExtensionMode.NONE
        val m = (if (settings.night) listOf(ExtensionMode.NIGHT, ExtensionMode.AUTO, ExtensionMode.HDR) else listOf(ExtensionMode.AUTO, ExtensionMode.HDR)).firstOrNull { it in has } ?: return ExtensionMode.NONE
        val z = s.zoom / unit.base; val r = makerZoom[unit.id to m]
        if (r != null && (z < r.lower * .99f || z > r.upper * 1.01f)) return ExtensionMode.NONE
        return if (s.ev != 0 && makerEv[unit.id to m] == false) ExtensionMode.NONE else m
    }

    suspend fun start(s: Settings, front: Boolean = false) = changing.withLock {
        settings = s
        try {
            val p = provider ?: ProcessCameraProvider.awaitInstance(context).also { provider = it }
            pick(p, front); bind()
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            fail("The camera could not be opened. Close other camera apps and try again.", e)
        }
    }

    private fun fail(text: String, e: Throwable? = null) { android.util.Log.e("Kesar", text, e); _state.update { it.copy(error = text, busy = false) } }

    private suspend fun side(p: ProcessCameraProvider, front: Boolean): List<CameraUnit> = known[front] ?: run {
        val m = context.getSystemService(CameraManager::class.java)
        val ids = p.availableCameraInfos.map { Camera2CameraInfo.from(it).cameraId }
        withContext(Dispatchers.Default) { CameraUnit.find(m, ids, front) }.also { if (it.isNotEmpty()) known[front] = it }
    }

    private suspend fun pick(p: ProcessCameraProvider, front: Boolean) {
        val all = side(p, front); val other = side(p, !front).isNotEmpty()
        check(all.isNotEmpty()) { "no camera" }
        findModes(p, all)
        units = all; unit = all[0]
        val lenses = all.flatMap { it.lenses }.sortedBy { it.zoom }
        _state.update {
            it.copy(front = front, hasFront = other, lenses = lenses, zoom = 1f, zoomRange = Range(all.minOf { u -> u.base * u.zoom.lower }, minOf(maxOf(10f, lenses.last().zoom * 3), all.maxOf { u -> u.base * u.zoom.upper })),
                manual = Manual(), locked = false, ev = 0)
        }
    }

    suspend fun flip() { if (!changing.isLocked) changing.withLock {
        val p = provider ?: return@withLock
        side(p, true); side(p, false)      // looked up first, so that nothing below waits and lets a shutter press in between
        if (!state.value.busy) { pick(p, !state.value.front); bind() }
    } }

    /** Reacts to settings; the camera is only reconfigured when a setting really needs it. */
    fun apply(s: Settings) {
        settings = s
        if (camera != null && !state.value.busy) { if (plan() != bound) bind() else { flashMode(); publishMethod() } }
    }

    /** Exposures this long are taken as one photo. */
    private val slow get() = (state.value.manual.shutterNs ?: 0) > 125_000_000
    private fun plan(): List<Any?> = listOf(unit.id, settings.capture, slow, settings.flash, settings.raw, makerMode())

    private fun selector(size: Size? = null, largest: Boolean = settings.capture != Capture.PHONE) = ResolutionSelector.Builder()
        .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
        .setResolutionStrategy(size?.let { ResolutionStrategy(it, ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER) } ?: ResolutionStrategy.HIGHEST_AVAILABLE_STRATEGY)
        // Sizes beyond the normal list skip the phone's HDR and noise processing, so they are only used when asked for.
        .apply { if (size == null && largest) setAllowedResolutionMode(ResolutionSelector.PREFER_HIGHER_RESOLUTION_OVER_CAPTURE_RATE) }
        .build()

    private fun preview(report: Boolean = true): Preview {
        val b = Preview.Builder().setResolutionSelector(selector(Size(1440, 1080)))
        if (report) Camera2Interop.Extender(b).setSessionCaptureCallback(object : CameraCaptureSession.CaptureCallback() {
            override fun onCaptureCompleted(s: CameraCaptureSession, q: CaptureRequest, r: TotalCaptureResult) = note(FrameFacts.of(r))
        })
        return b.build().also { p ->
            p.setSurfaceProvider(main) { q ->
                view.openInput(q.resolution.width, q.resolution.height) { s -> q.provideSurface(s, main) { view.closeInput(it.surface) } }
            }
        }
    }

    /** Asks for the slow, careful version of the phone's noise reduction and sharpening, where it lists one. */
    private fun finest(b: ImageCapture.Builder) {
        val c = unit.chars; val x = Camera2Interop.Extender(b)
        if (c[android.hardware.camera2.CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES]?.contains(CameraMetadata.NOISE_REDUCTION_MODE_HIGH_QUALITY) == true) x.setCaptureRequestOption(CaptureRequest.NOISE_REDUCTION_MODE, CameraMetadata.NOISE_REDUCTION_MODE_HIGH_QUALITY)
        if (c[android.hardware.camera2.CameraCharacteristics.EDGE_AVAILABLE_EDGE_MODES]?.contains(CameraMetadata.EDGE_MODE_HIGH_QUALITY) == true) x.setCaptureRequestOption(CaptureRequest.EDGE_MODE, CameraMetadata.EDGE_MODE_HIGH_QUALITY)
    }

    private var shown = 0L
    private fun note(f: FrameFacts) {
        synchronized(facts) { facts.addLast(f); while (facts.size > 90) facts.removeFirst() }
        val now = System.nanoTime()
        if (now - shown > 200_000_000) { shown = now; _state.update { it.copy(iso = f.iso, shutterNs = f.exposureNs) } }
    }
    private fun latest() = synchronized(facts) { facts.lastOrNull() }
    private fun factsAt(t: Long) = synchronized(facts) { facts.lastOrNull { it.time == t } }

    /**
     * Finds the best stream set this phone accepts. Burst frames are only used when they are exactly
     * as large as a normal photo; otherwise full-size JPEGs are taken in a row instead.
     */
    private fun bind() {
        val p = provider ?: return
        val flashOn = settings.flash == Flash.ON
        val pick = only(unit)
        val info = p.getCameraInfo(pick)
        val raw = ImageCapture.OUTPUT_FORMAT_RAW_JPEG in ImageCapture.getImageCaptureCapabilities(info).supportedOutputFormats
        fun still(withRaw: Boolean) = ImageCapture.Builder().setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY).setJpegQuality(100).setResolutionSelector(selector())
            .apply { if (withRaw) setOutputFormat(ImageCapture.OUTPUT_FORMAT_RAW_JPEG); finest(this) }.build()
        fun stream() = ImageAnalysis.Builder().setResolutionSelector(selector()).setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_YUV_420_888).build()

        val wantBurst = settings.capture == Capture.BURST && !flashOn && !slow; val wanted = makerMode()
        val tries = buildList<Triple<ImageCapture?, ImageAnalysis?, Boolean>> {
            if (wanted != ExtensionMode.NONE) add(Triple(ImageCapture.Builder().setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY).setJpegQuality(100).setResolutionSelector(selector()).build(), null, false))
            if (wantBurst && streams) { add(Triple(still(false), stream(), false)); if (settings.flash == Flash.OFF) add(Triple(null, stream(), false)) }
            // A burst of JPEGs needs the plain mode: RAW + JPEG cannot deliver a JPEG alone.
            if (raw && settings.raw && !wantBurst) add(Triple(still(true), null, true))
            add(Triple(still(false), null, false))
        }
        val best = unit.chars[android.hardware.camera2.CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP]?.let { m ->
            val j = m.getOutputSizes(android.graphics.ImageFormat.JPEG).orEmpty().toList() + m.getHighResolutionOutputSizes(android.graphics.ImageFormat.JPEG).orEmpty()
            CameraUnit.biggest(j.filter { abs(it.width * 3 - it.height * 4) < it.height / 10 })
        }
        val normal = CameraUnit.biggest(unit.chars[android.hardware.camera2.CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP]?.getOutputSizes(android.graphics.ImageFormat.JPEG)?.filter { abs(it.width * 3 - it.height * 4) < it.height / 10 })
        camera = null; trouble?.cancel(); mode = ExtensionMode.NONE
        synchronized(facts) { facts.clear() }; _state.update { it.copy(iso = null, shutterNs = null) }
        val evNormal = info.exposureState.let { it.exposureCompensationRange to it.exposureCompensationStep.toFloat() }
        val sort = plan() + streams; val skip = if (wanted == ExtensionMode.NONE) accepted[sort] ?: 0 else 0
        for ((i, t) in tries.withIndex()) {
            if (i < skip) continue
            val (c, a, r) = t
            p.unbindAll()
            if (wanted != ExtensionMode.NONE && i == 0) {
                val key = unit.id to wanted
                // Some phones refuse a maker mode together with live reports of ISO and shutter; the mode matters more.
                val cam = listOf(true, false).firstNotNullOfOrNull { report ->
                    try { p.bindToLifecycle(owner, extensions!!.getExtensionEnabledCameraSelector(pick, wanted), preview(report), c!!) } catch (e: Exception) { android.util.Log.w("Kesar", "maker mode $wanted refused (reports: $report)", e); p.unbindAll(); null }
                }
                if (cam == null) { refused += key; continue }
                val got = c!!.resolutionInfo?.resolution
                // Better processing must not cost resolution.
                if (got == null || normal != null && CameraUnit.area(got) < CameraUnit.area(normal) * 0.9) { android.util.Log.i("Kesar", "maker mode $wanted offers only $got, not used"); refused += key; continue }
                cam.cameraInfo.zoomState.value?.let { makerZoom[key] = Range(it.minZoomRatio, maxOf(it.minZoomRatio, it.maxZoomRatio)) }
                makerEv[key] = cam.cameraInfo.exposureState.isExposureCompensationSupported
                if (makerMode() != wanted) continue
                camera = cam; capture = c; analysis = null; rawToo = false; mode = wanted
                break
            }
            val cam = try { p.bindToLifecycle(owner, pick, *listOfNotNull(preview(), c, a).toTypedArray()) } catch (e: IllegalArgumentException) { continue }
            val full = c?.resolutionInfo?.resolution ?: best
            val got = a?.resolutionInfo?.resolution
            val fits = Runtime.getRuntime().maxMemory() * 0.7 > (got?.let { CameraUnit.area(it) } ?: 0) * 6.5
            if (a != null && (got == null || full != null && CameraUnit.area(got) < CameraUnit.area(full) * 0.98 || !fits)) continue
            camera = cam; capture = c; analysis = a; rawToo = r; if (wanted == ExtensionMode.NONE) accepted[sort] = i
            break
        }
        val cam = camera ?: return fail("This camera refused every photo mode.")
        bound = plan(); rotate(); flashMode()
        cam.cameraControl.setZoomRatio((state.value.zoom / unit.base).coerceIn(unit.zoom.lower, unit.zoom.upper))
        _state.update {
            it.copy(ready = true, error = null, evRange = evNormal.first, evStep = evNormal.second, hasFlash = unit.hasFlash || unit.front,
                isoRange = unit.iso, shutterRange = unit.shutter, whiteBalance = unit.whiteBalance, kelvinRange = unit.kelvin,
                maker = when (mode) { ExtensionMode.AUTO -> "Auto"; ExtensionMode.HDR -> "HDR"; ExtensionMode.NIGHT -> "Night"; else -> null }, hasNight = ExtensionMode.NIGHT in modes[unit.id].orEmpty(), hasRaw = raw)
        }
        if (state.value.ev != 0) cam.cameraControl.setExposureCompensationIndex(state.value.ev)
        push(); publishMethod()
        cam.cameraInfo.cameraState.removeObservers(owner)
        cam.cameraInfo.cameraState.observe(owner) { s ->
            val err = s.error
            if (err != null && err.type == androidx.camera.core.CameraState.ErrorType.CRITICAL) {
                // CameraX often recovers by itself; the message is for when it does not.
                if (trouble?.isActive != true) trouble = scope.launch(Dispatchers.Main) { delay(2500 * patience); fail("The camera stopped. It may be in use by another app or turned off in the phone's privacy settings.") }
            } else if (s.type == androidx.camera.core.CameraState.Type.OPEN) { trouble?.cancel(); _state.update { it.copy(error = null) } }
        }
    }

    private fun flashWanted() = settings.flash == Flash.ON || settings.flash == Flash.AUTO && latest()?.let { f ->
        f.needsFlash || (f.iso ?: 0).toDouble() * (f.exposureNs ?: 0) / 1e9 > 40        // roughly a dim room
    } == true

    private fun method(): Method {
        val s = state.value
        return when {
            (unit.hasFlash || unit.front) && capture != null && flashWanted() -> Method.SINGLE
            settings.capture == Capture.FULL && unit.fullSensor != null && Build.VERSION.SDK_INT >= 31 && abs(s.zoom / unit.base - 1) < 0.02f -> Method.FULL_SENSOR
            settings.capture != Capture.BURST || slow -> if (capture != null) Method.SINGLE else Method.BURST
            analysis != null -> Method.BURST
            else -> Method.JPEG_BURST
        }
    }

    private fun publishMethod() {
        val m = method()
        val size = when (m) { Method.FULL_SENSOR -> unit.fullSensor; Method.BURST -> analysis?.resolutionInfo?.resolution; else -> capture?.resolutionInfo?.resolution }
        _state.update { it.copy(method = m, photoSize = size?.let { z -> Size(minOf(z.width, z.height), maxOf(z.width, z.height)) }) }
    }

    // ---------------------------------------------------------------- controls
    fun zoom(z: Float) {
        val s = state.value; if (s.busy || camera == null) return
        val v = z.coerceIn(s.zoomRange.lower, s.zoomRange.upper)
        val best = units.filter { it.base <= v * 1.001f && it.base * it.zoom.lower <= v * 1.001f }.maxByOrNull { it.base } ?: units.minBy { it.base }
        _state.update { it.copy(zoom = v) }
        if (best !== unit || plan() != bound) { unit = best; bind() } else camera?.cameraControl?.setZoomRatio((v / unit.base).coerceIn(unit.zoom.lower, unit.zoom.upper))
        publishMethod()
    }

    fun ev(i: Int) { val v = i.coerceIn(state.value.evRange.lower, state.value.evRange.upper); if (v != state.value.ev) { _state.update { it.copy(ev = v) }; if (camera != null && plan() != bound && !state.value.busy) bind() else camera?.cameraControl?.setExposureCompensationIndex(v) } }

    /** Position inside the full upright 3:4 frame, 0..1. */
    fun focus(x: Float, y: Float, lock: Boolean, done: (Boolean) -> Unit) {
        val cam = camera ?: return
        val point = DisplayOrientedMeteringPointFactory(display, cam.cameraInfo, 3f, 4f).createPoint(x * 3, y * 4, 0.18f)
        val a = FocusMeteringAction.Builder(point, FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE or FocusMeteringAction.FLAG_AWB)
        if (lock) a.disableAutoCancel()
        setLocked(false)
        val f = cam.cameraControl.startFocusAndMetering(a.build())
        f.addListener({ val ok = runCatching { f.get().isFocusSuccessful }.getOrDefault(false); if (lock) setLocked(true); done(ok) }, main)
    }

    fun unlock() { setLocked(false); camera?.cameraControl?.cancelFocusAndMetering() }
    private fun setLocked(v: Boolean) { if (state.value.locked != v) { _state.update { it.copy(locked = v) }; push() } }
    fun manual(m: Manual) { _state.update { it.copy(manual = m) }; if (camera != null && plan() != bound && !state.value.busy) bind() else push(); publishMethod() }

    /** Only keys this camera supports are ever set. */
    private fun options(): Map<CaptureRequest.Key<*>, Any> = buildMap {
        val s = state.value; val m = s.manual
        if (m.exposure && unit.iso != null && unit.shutter != null) {
            put(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_OFF)
            put(CaptureRequest.SENSOR_SENSITIVITY, (m.iso ?: s.iso ?: 100).coerceIn(unit.iso!!.lower, unit.iso!!.upper))
            put(CaptureRequest.SENSOR_EXPOSURE_TIME, (exposeNs ?: m.shutterNs ?: s.shutterNs ?: 16_666_666L).coerceIn(unit.shutter!!.lower, unit.shutter!!.upper))
        } else if (s.locked && unit.aeLock) put(CaptureRequest.CONTROL_AE_LOCK, true)
        if (m.kelvin != null && unit.kelvin != null && Build.VERSION.SDK_INT >= 36) {
            put(CaptureRequest.CONTROL_AWB_MODE, CameraMetadata.CONTROL_AWB_MODE_OFF)
            put(CaptureRequest.COLOR_CORRECTION_MODE, CameraMetadata.COLOR_CORRECTION_MODE_CCT)
            put(CaptureRequest.COLOR_CORRECTION_COLOR_TEMPERATURE, m.kelvin.coerceIn(unit.kelvin!!.lower, unit.kelvin!!.upper))
        } else if (m.awb != null && m.awb in unit.whiteBalance) put(CaptureRequest.CONTROL_AWB_MODE, m.awb)
    }

    @Suppress("UNCHECKED_CAST")
    private fun push() {
        val b = CaptureRequestOptions.Builder(); options().forEach { (k, v) -> b.setCaptureRequestOption(k as CaptureRequest.Key<Any>, v) }
        camera?.let { c ->
            // Maker modes may not take single settings; focus and metering still work there.
            if (mode == ExtensionMode.NONE) Camera2CameraControl.from(c.cameraControl).setCaptureRequestOptions(b.build()) else runCatching { Camera2CameraControl.from(c.cameraControl).setCaptureRequestOptions(b.build()) }
        }
    }

    val fullSensor: Size? get() = if (this::unit.isInitialized) unit.fullSensor else null

    fun turned(degrees: Int) { turn = degrees; rotate() }
    private fun rotate() {
        val r = when (turn) { 90 -> Surface.ROTATION_270; 180 -> Surface.ROTATION_180; 270 -> Surface.ROTATION_90; else -> Surface.ROTATION_0 }
        capture?.targetRotation = r; analysis?.targetRotation = r
    }

    private fun flashMode() {
        val c = capture ?: return
        if (unit.front && !unit.hasFlash) {
            c.screenFlash = screenFlash
            c.flashMode = if (screenFlash != null && flashWanted()) ImageCapture.FLASH_MODE_SCREEN else ImageCapture.FLASH_MODE_OFF
        } else c.flashMode = when (settings.flash) { Flash.ON -> ImageCapture.FLASH_MODE_ON; Flash.AUTO -> ImageCapture.FLASH_MODE_AUTO; Flash.OFF -> ImageCapture.FLASH_MODE_OFF }
    }

    // ---------------------------------------------------------------- shutter
    /** Takes one picture and stores its untouched frames. [exposed] runs when the picture has really been taken. */
    suspend fun shoot(look: Look, ratio: Ratio, onExposed: () -> Unit): Photo {
        var told = false; val exposed = { if (!told) { told = true; onExposed() } }
        check(state.value.ready && !state.value.busy) { "camera is not ready" }
        _state.update { it.copy(busy = true) }
        val now = System.currentTimeMillis(); val id = now.toString()
        try {
            flashMode()
            val base = Photo(id, now, Kind.SINGLE, ratio, look, zoom = state.value.zoom)
            var m = method()
            var shot: Photo? = null
            if (m == Method.FULL_SENSOR && Build.VERSION.SDK_INT >= 31) {
                shot = try { full(base, exposed) } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    android.util.Log.w("Kesar", "full-sensor photo failed, using the normal mode", e); null
                }
                if (shot == null) m = if (analysis != null) Method.BURST else Method.SINGLE
            }
            if (shot == null) shot = when (m) {
                Method.BURST -> burst(base, exposed)
                Method.JPEG_BURST -> jpegs(base, exposed)
                else -> try { single(base, exposed) } catch (e: Exception) {
                    if (e is CancellationException || mode == ExtensionMode.NONE) throw e
                    // The maker's mode failed: take this photo the normal way and stay there.
                    android.util.Log.w("Kesar", "maker mode failed, using the normal mode", e); refused += unit.id to mode; bind(); single(base, exposed)
                }
            }
            exposed()          // some maker modes never report the moment itself
            return library.put(shot)
        } catch (e: Throwable) {
            library.dir(id).deleteRecursively(); throw e
        } finally {
            view.state = view.state.copy(frozen = false)
            _state.update { it.copy(busy = false) }
            if (plan() != bound) bind()
        }
    }

    private fun Photo.with(f: FrameFacts?) = copy(iso = f?.iso, exposureNs = f?.exposureNs, focalMm = f?.focal, aperture = f?.aperture)

    private suspend fun take(jpeg: File, dng: File?, exposed: () -> Unit) {
        val c = checkNotNull(capture)
        fun out(f: File) = ImageCapture.OutputFileOptions.Builder(f).setMetadata(ImageCapture.Metadata().apply { isReversedHorizontal = unit.front }).build()
        // A camera that hangs must not keep the shutter blocked for ever.
        val limit = (20_000 + (state.value.manual.shutterNs ?: 0) / 1_000_000 * 4) * patience
        withTimeoutOrNull(limit) { suspendCancellableCoroutine<Unit> { k ->
            var left = if (dng != null) 2 else 1
            val cb = object : ImageCapture.OnImageSavedCallback {
                override fun onCaptureStarted() = exposed()
                override fun onImageSaved(r: ImageCapture.OutputFileResults) { if (--left == 0 && k.isActive) k.resume(Unit) }
                override fun onError(e: ImageCaptureException) { if (k.isActive) k.resumeWithException(e) }
            }
            if (dng != null) c.takePicture(out(dng), out(jpeg), main, cb) else c.takePicture(out(jpeg), main, cb)
        } } ?: throw java.io.IOException("the camera did not deliver the photo in time")
    }

    private suspend fun single(p: Photo, exposed: () -> Unit): Photo {
        take(library.original(p.id), if (rawToo) library.dng(p.id) else null, exposed)
        return p.with(latest()).copy(dng = rawToo)
    }

    private suspend fun jpegs(p: Photo, exposed: () -> Unit): Photo {
        val dir = library.dir(p.id); var first = true; val out = mutableListOf<Frame>()
        for (i in 0 until 5) {
            val f = if (i == 0) library.original(p.id) else File(dir, "f$i.jpg")
            val ok = runCatching { take(f, null) { if (first) { first = false; exposed() } } }
            if (ok.isFailure) { if (i == 0) throw ok.exceptionOrNull()!!; break }
            out += Frame(f.name, 0, 0)
        }
        var p2 = p.with(latest()).copy(kind = Kind.BURST)
        if (settings.lensZoom) {
            view.state = view.state.copy(frozen = true)
            for (l in teles()) {
                goTo(l) ?: continue
                val f = File(dir, "z${out.size}.jpg")
                if (runCatching { take(f, null) {} }.isSuccess && latest()?.let { onLens(it, l) } == true) out += Frame(f.name, 0, 0, l.onCamera * unit.base / p.zoom) else f.delete()
            }
            restore(p.zoom)
        }
        return p2.copy(frames = out)
    }

    @androidx.annotation.RequiresApi(31)
    private suspend fun full(p: Photo, exposed: () -> Unit): Photo {
        val c = provider ?: error("closed"); val file = library.original(p.id)
        c.unbindAll(); camera = null; bound = null
        try {
            val s = CompletableDeferred<Surface>(); view.openInput(1440, 1080) { s.complete(it) }
            val f = FullSensor(context, view.handler).capture(unit, s.await(), turn, options(), file, exposed)
            // Front photos match the mirrored viewfinder; only the orientation tag changes, never the pixels.
            if (unit.front) androidx.exifinterface.media.ExifInterface(file).apply { flipHorizontally(); saveAttributes() }
            return p.with(f).copy(kind = Kind.FULL_SENSOR)
        } finally { bind() }
    }

    // Lens-zoom frames -------------------------------------------------
    /** Longer lenses that can add detail to the middle of the current picture, on this same camera. */
    private fun teles(): List<Lens> {
        val z = state.value.zoom
        val real = unit.lenses.filter { it.zoom >= z * 1.4f && it.zoom <= z * 6.5f }
        val centre = if (unit.quad && z < 1.4f && real.none { it.zoom < 2.6f } && unit.zoom.upper >= 2f) listOf(Lens(2f * unit.base, unit.id, 2f, unit.lenses.firstOrNull { it.onCamera == 1f }?.physical, 0f)) else emptyList()
        return centre + real.take(3)
    }

    private fun onLens(f: FrameFacts, l: Lens): Boolean {
        if (f.zoom != null && abs(f.zoom / l.onCamera - 1) > 0.03f) return false
        if (trustZoom || l.focal == 0f) return true                                       // centre of a pixel-grouping sensor
        return if (f.physical != null && l.physical != null) f.physical == l.physical else f.focal != null && abs(f.focal / l.focal - 1) < 0.03f
    }

    private suspend fun goTo(l: Lens): FrameFacts? {
        camera?.cameraControl?.setZoomRatio(l.onCamera.coerceAtMost(unit.zoom.upper)) ?: return null
        return withTimeoutOrNull(1300 * patience) { var f = latest(); while (f == null || !onLens(f, l)) { delay(15); f = latest() }; f }
    }

    private suspend fun restore(z: Float) {
        val want = z / unit.base
        camera?.cameraControl?.setZoomRatio(want)
        withTimeoutOrNull(1000 * patience) { while (latest()?.zoom?.let { abs(it / want - 1) > 0.03f } == true) delay(15) }
        delay(80)
    }

    private suspend fun burst(p: Photo, exposed: () -> Unit): Photo {
        val a = checkNotNull(analysis); val dir = library.dir(p.id); val size = checkNotNull(a.resolutionInfo?.resolution)
        val exposure = latest()?.exposureNs ?: 16_000_000L
        val count = (900_000_000L / maxOf(exposure, 33_000_000L)).toInt().coerceIn(4, 10).let { if (CameraUnit.area(size) > 24_000_000) minOf(it, 4) else it }
        val out = mutableListOf<Frame>(); val times = mutableListOf<Long>(); var degrees = 0; var first = true
        var accept: ((ImageProxy) -> Boolean) = { false }; var left = 0; var done = CompletableDeferred<Unit>(); var zoom = 1f
        val lock = Any()
        a.setAnalyzer(frames) { image ->
            image.use {
                synchronized(lock) {
                    if (left > 0 && accept(it)) {
                        val f = YuvFile.write(it, File(dir, "f${out.size}.yuv")).copy(zoom = zoom)
                        out += f; times += it.imageInfo.timestamp; degrees = it.imageInfo.rotationDegrees
                        if (first) { first = false; main.execute(exposed) }
                        if (--left == 0) done.complete(Unit)
                    }
                }
            }
        }
        try {
            // Frames whose zoom has not settled would not line up with the viewfinder.
            val want = p.zoom / unit.base
            synchronized(lock) { accept = { i -> facts(i)?.zoom?.let { z -> abs(z / want - 1) < 0.03f } ?: true }; left = count }
            withTimeoutOrNull(6000 * patience) { done.await() }
            synchronized(lock) { left = 0 }
            check(out.isNotEmpty()) { "no frames arrived from the camera" }
            val main1 = factsAt(times[0]) ?: latest()
            if (settings.lensZoom) {
                val lenses = teles()
                if (lenses.isNotEmpty()) {
                    view.state = view.state.copy(frozen = true)
                    for (l in lenses) {
                        goTo(l) ?: continue
                        done = CompletableDeferred()
                        synchronized(lock) { zoom = l.onCamera / want; accept = { i -> facts(i)?.let { onLens(it, l) } == true }; left = 2 }
                        withTimeoutOrNull(900 * patience) { done.await() }
                        synchronized(lock) { left = 0 }
                    }
                    a.clearAnalyzer(); restore(p.zoom)
                }
            }
            return p.with(main1).copy(kind = Kind.BURST, frames = out.toList(), exif = Orientation.fromRotation(degrees, unit.front))
        } finally { a.clearAnalyzer() }
    }

    /** The camera's report for this exact frame; it can arrive slightly after the picture. */
    private fun facts(i: ImageProxy): FrameFacts? {
        repeat(30 * patience.toInt()) { factsAt(i.imageInfo.timestamp)?.let { return it }; Thread.sleep(8) }
        return null
    }

    fun close() { provider?.unbindAll(); frames.shutdown() }
}
