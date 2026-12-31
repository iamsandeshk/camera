package com.iamsandeshk.kesar

import android.util.Log
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.test.platform.app.InstrumentationRegistry
import com.iamsandeshk.kesar.camera.*
import com.iamsandeshk.kesar.data.*
import com.iamsandeshk.kesar.gl.JpegSource
import com.iamsandeshk.kesar.gl.Viewfinder
import com.iamsandeshk.kesar.imaging.*
import com.iamsandeshk.kesar.save.Darkroom
import com.iamsandeshk.kesar.save.JpegOrientation
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

/** Drives the real camera stack of whatever device it runs on. */
class CameraPathsTest : LifecycleOwner {
    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext
    private val app = ctx.applicationContext as App
    override val lifecycle = LifecycleRegistry.createUnsafe(this)
    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private lateinit var view: Viewfinder
    private lateinit var cam: CameraEngine
    private fun say(s: String) { Log.i("KesarTest", s) }

    @Before fun open() = runBlocking(Dispatchers.Main) {
        InstrumentationRegistry.getInstrumentation().uiAutomation.grantRuntimePermission(ctx.packageName, android.Manifest.permission.CAMERA)
        view = Viewfinder(app.catalog) { say("viewfinder error: $it") }
        cam = CameraEngine(ctx, this@CameraPathsTest, view, app.library, scope).apply { patience = 40 }; lifecycle.currentState = Lifecycle.State.RESUMED
    }
    @After fun shut() = runBlocking(Dispatchers.Main) { lifecycle.currentState = Lifecycle.State.DESTROYED; cam.close(); scope.cancel(); view.release() }

    /** The emulator's camera driver sometimes stalls when it starts; that is retried here. */
    private suspend fun ready(s: Settings, front: Boolean = false) {
        for (i in 1..4) {
            cam.start(s, front)
            if (withTimeoutOrNull(25_000) { cam.state.first { it.ready && it.iso != null && it.error == null } } != null) break
            say("no camera frames after 25 s, try $i"); lifecycle.currentState = Lifecycle.State.CREATED; delay(3000); lifecycle.currentState = Lifecycle.State.RESUMED
        }
        assertNull(cam.state.value.error); delay(1500); view.state = view.state.copy(frozen = true)
    }

    private fun shoot(s: Settings, front: Boolean = false, zoom: Float = 1f, want: Kind, prepare: suspend () -> Unit = {}): Photo = runBlocking(Dispatchers.Main) {
        ready(s, front); if (zoom != 1f) { cam.zoom(zoom); delay(1500) }; prepare()
        val c = cam.state.value; say("lenses ${c.lenses.map { "%.2f(${it.physical})".format(it.zoom) }}, zoom range ${c.zoomRange}, method ${c.method}, photo ${c.photoSize}, ISO range ${c.isoRange}, WB ${c.whiteBalance}")
        val m = ctx.getSystemService(android.hardware.camera2.CameraManager::class.java)
        for (i in c.lenses.map { it.camera }.distinct()) { val h = m.getCameraCharacteristics(i); say("camera $i hides ${h.physicalCameraIds.map { q -> val k = m.getCameraCharacteristics(q); q + " f=" + k[android.hardware.camera2.CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS]?.toList() + " sensor=" + k[android.hardware.camera2.CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE] }}") }
        var exposed = 0; val t = System.nanoTime()
        val p = withTimeout(500_000) { cam.shoot(Look("honey_rose_tea_rose"), Ratio.FOUR_THREE) { exposed++; say("shutter open after %.2f s".format((System.nanoTime() - t) / 1e9)) } }
        say("${p.kind} at ${p.zoom}x done after %.2f s: iso ${p.iso} exp ${p.exposureNs} focal ${p.focalMm} exif ${p.exif} dng ${p.dng} frames ${p.frames}".format((System.nanoTime() - t) / 1e9))
        assertEquals(1, exposed); assertEquals(want, p.kind); assertEquals(c.photoSize, cam.state.value.photoSize); assertFalse(cam.state.value.busy); p
    }

    /** Stops the camera and keeps three frames, so slow emulators finish; the merge itself is the same. */
    private fun rest(p: Photo): Photo { runBlocking(Dispatchers.Main) { lifecycle.currentState = Lifecycle.State.CREATED }; return app.library.put(p.copy(frames = p.frames.filter { it.zoom == 1f }.take(3) + p.frames.filter { it.zoom != 1f })) }

    private fun jpegSize(id: String) = android.graphics.BitmapFactory.Options().also { it.inJustDecodeBounds = true; android.graphics.BitmapFactory.decodeFile(app.library.original(id).path, it) }.let { it.outWidth to it.outHeight }
    private val plain = Settings(raw = true)

    @Test fun _lensList() {
        val m = ctx.getSystemService(android.hardware.camera2.CameraManager::class.java)
        for (i in m.cameraIdList.toList() + listOf("2", "3", "4")) {
            val h = runCatching { m.getCameraCharacteristics(i) }.getOrElse { say("camera $i: $it"); null } ?: continue
            say("camera $i caps ${h[android.hardware.camera2.CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES]?.toList()} inside ${h.physicalCameraIds} f=${h[android.hardware.camera2.CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS]?.toList()} sensor=${h[android.hardware.camera2.CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE]}")
        }
        for (f in listOf(false, true)) CameraUnit.find(m, m.cameraIdList.toList(), f).forEach { say("unit ${it.id} base ${it.base} lenses ${it.lenses} full ${it.fullSensor} quad ${it.quad}") }
    }

    @Test fun a_singlePhotoIsUntouchedAndLargest() {
        val p = shoot(plain, want = Kind.SINGLE); val z = cam.state.value.photoSize!!
        assertEquals(z.height to z.width, jpegSize(p.id)); say("single ${jpegSize(p.id)}, exif ${JpegOrientation.read(app.library.original(p.id))}, dng bytes ${app.library.dng(p.id).length()}")
        if (p.dng) assertTrue(app.library.dng(p.id).length() > 1_000_000)
        app.library.delete(p.id)
    }

    @Test fun b_burstWithLensZoom() {
        val multi = CameraUnit.find(ctx.getSystemService(android.hardware.camera2.CameraManager::class.java), listOf("0", "1"), false).firstOrNull()?.lenses.orEmpty().size < 2
        cam.trustZoom = true
        val p = shoot(plain.copy(capture = Capture.BURST), front = multi, want = Kind.BURST) { cam.manual(Manual(200, 120_000_000L)); delay(12_000) }; val z = cam.state.value.photoSize!!
        val near = p.frames.filter { it.zoom == 1f }; assertTrue(near.size >= 3); if (near[0].w > 0) near.forEach { assertEquals(z.height, it.w); assertEquals(z.width, it.h) }
        val d = Darkroom(ctx, app.catalog, app.library).develop(rest(p), true, false)
        say("merged: ${d.note}; saved ${d.latest!!.w}x${d.latest!!.h}, source ${d.sourceW}x${d.sourceH}")
        assertEquals(z.width, d.sourceW); assertEquals(z.height, d.sourceH); val c = centreCrop(z.width, z.height, p.ratio); assertEquals(c.w, d.latest!!.w); assertEquals(c.h, d.latest!!.h)
        app.library.delete(p.id)
    }

    @Test fun c_fullSensor() {
        runBlocking(Dispatchers.Main) { ready(Settings(capture = Capture.FULL), true) }
        if (cam.state.value.method != Method.FULL_SENSOR) { say("this device has no full-sensor mode"); return }
        val p = shoot(Settings(capture = Capture.FULL), front = true, want = Kind.FULL_SENSOR); val z = cam.state.value.photoSize!!
        assertEquals(z.height to z.width, jpegSize(p.id)); say("full sensor ${jpegSize(p.id)}")
        app.library.delete(p.id)
    }

    @Test fun d_frontCameraIsMirrored() {
        val p = shoot(plain, front = true, want = Kind.SINGLE); val o = JpegOrientation.read(app.library.original(p.id)); say("front exif $o"); assertTrue(o in listOf(2, 4, 5, 7)); app.library.delete(p.id)
    }

    @Test fun e_manualExposureReachesThePhoto() {
        var iso = 0
        val p = shoot(plain, want = Kind.SINGLE) { val r = cam.state.value.isoRange!!; iso = (r.lower + r.upper) / 3; cam.manual(Manual(iso, 10_000_000L)); delay(2500); say("live values: iso ${cam.state.value.iso}, shutter ${cam.state.value.shutterNs}") }
        val x = androidx.exifinterface.media.ExifInterface(app.library.original(p.id)); say("photo EXIF iso ${x.getAttribute("PhotographicSensitivity")} shutter ${x.getAttribute("ExposureTime")}")
        assertEquals(iso, p.iso!!, iso / 20); app.library.delete(p.id)
    }
    private fun assertEquals(a: Int, b: Int, tol: Int) = assertTrue("$a vs $b", kotlin.math.abs(a - b) <= tol)

    @Test fun f_jpegBurst() {
        val p = runBlocking(Dispatchers.Main) { cam.streams = false; cam.exposeNs = 1_000_000_000L; ready(plain.copy(capture = Capture.BURST)); assertEquals(Method.JPEG_BURST, cam.state.value.method); cam.manual(Manual(200, 100_000_000L)); delay(60_000); withTimeout(1_200_000) { cam.shoot(Look("honey_rose_tea_rose"), Ratio.SQUARE) {} } }
        say("jpeg burst ${p.frames}"); assertTrue(p.frames.size >= 5)
        val d = Darkroom(ctx, app.catalog, app.library).develop(rest(p), false, false); say("merged: ${d.note}; ${d.latest}"); assertEquals(d.latest!!.w, d.latest!!.h); assertEquals(minOf(d.sourceW, d.sourceH), d.latest!!.w)
        app.library.delete(p.id)
    }

    /** What a person gets without touching any setting. */
    @Test fun g_defaultPhotoIsThePhonesOwn() {
        val p = runBlocking(Dispatchers.Main) {
            cam.start(Settings()); withTimeout(120_000) { cam.state.first { it.ready && it.error == null } }; delay(4000)
            val c = cam.state.value; say("default: method ${c.method}, maker ${c.maker}, night ${c.hasNight}, raw ${c.hasRaw}, size ${c.photoSize}"); assertEquals(Method.SINGLE, c.method)
            // Software-emulated cameras drown in messages at full speed; long exposures give them time. Phones do not need this.
            if (android.os.Build.HARDWARE == "ranchu") { cam.exposeNs = 1_000_000_000L; cam.manual(Manual(200, 100_000_000L)); view.state = view.state.copy(frozen = true); delay(60_000); assertEquals(Method.SINGLE, cam.state.value.method) }
            withTimeout(400_000) { cam.shoot(Settings().shown, Ratio.FOUR_THREE) {} }
        }
        val z = cam.state.value.photoSize!!; assertEquals(z.height to z.width, jpegSize(p.id)); assertFalse(p.dng); assertTrue(p.look.natural)
        val d = Darkroom(ctx, app.catalog, app.library).develop(p, true, false).latest!!; say("saved $d")
        // Natural means untouched: every saved pixel equals the camera's.
        val turn = JpegOrientation.read(app.library.original(p.id)); val a = JpegSource(app.library.original(p.id), turn).use { s -> s.bitmap(com.iamsandeshk.kesar.imaging.Box(200, 300, 256, 256)) }
        val b = ctx.contentResolver.openInputStream(android.net.Uri.parse(d.uri)).use { android.graphics.BitmapFactory.decodeStream(it) }!!
        var worst = 0; for (y in 0 until 256) for (x in 0 until 256) { val q = a.getPixel(x, y); val r = b.getPixel(200 + x, 300 + y); for (s in listOf(0, 8, 16)) worst = maxOf(worst, kotlin.math.abs((q shr s and 255) - (r shr s and 255))) }
        say("largest difference to the camera's own photo: $worst of 255"); assertTrue(worst <= 1); app.library.delete(p.id)
    }
}
