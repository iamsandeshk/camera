package com.iamsandeshk.kesar

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Range
import android.util.Size
import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import com.iamsandeshk.kesar.camera.*
import com.iamsandeshk.kesar.data.*
import com.iamsandeshk.kesar.imaging.Ratio
import com.iamsandeshk.kesar.ui.*
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Uses the real screens with real touches; only the camera and GPU are missing. Pictures land in build/screens. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xhdpi")
class UiTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private lateinit var shell: Shell
    private val out = File("build/screens").apply { mkdirs() }
    private val sheet: Bitmap by lazy { BitmapFactory.decodeFile("../docs/contact_sheet.jpg") }

    @Suppress("UNCHECKED_CAST")
    private fun camera(change: (CameraState) -> CameraState) {
        val f = CameraEngine::class.java.getDeclaredField("_state").apply { isAccessible = true }.get(shell.engine) as MutableStateFlow<CameraState>
        f.value = change(f.value)
    }

    @Before fun setUp() {
        val app = RuntimeEnvironment.getApplication()
        File(app.filesDir, "originals").deleteRecursively()
        // Robolectric does not run the start-up provider that does this in the real app.
        runCatching { androidx.work.WorkManager.initialize(app, androidx.work.Configuration.Builder().build()) }
    }

    private val light = mutableStateOf(RestLight)
    private fun begin() {
        rule.setContent {
            val scope = rememberCoroutineScope()
            val s = remember { Shell(rule.activity, rule.activity, scope).also { shell = it } }
            CompositionLocalProvider(LocalFeel provides s.feel, LocalTurn provides 0f, LocalLight provides light) {
                if (s.loaded) when (val v = s.screen) {
                    Screen.Camera -> CameraScreen(s, remember { mutableStateOf<Float?>(3f) })
                    Screen.Gallery -> GalleryScreen(s)
                    is Screen.Photo -> PhotoScreen(s, v.id)
                    is Screen.Edit -> EditScreen(s, v.id)
                }
            }
        }
        rule.waitUntil(10_000) { shell.loaded }
        Thread.sleep(300)
        rule.runOnIdle {
            shell.change { Settings() }
            shell.problem = null
            shell.histogram = FloatArray(32) { val x = (it - 13) / 7f; kotlin.math.exp(-x * x) * .9f }
            camera { it.copy(ready = true, error = null, hasFlash = true, lenses = listOf(Lens(.6f, "0", .6f, "2", 2f), Lens(1f, "0", 1f, "3", 6f), Lens(3f, "0", 3f, "4", 12f), Lens(5f, "0", 5f, "5", 20f)), zoomRange = Range(.6f, 15f),
                evRange = Range(-9, 9), iso = 125, shutterNs = 4_166_666, isoRange = Range(50, 6400), shutterRange = Range(62_500, 8_000_000_000), whiteBalance = listOf(1, 2, 3, 5, 6, 8), photoSize = Size(3072, 4080), method = Method.BURST) }
        }
        rule.waitForIdle()
    }

    private fun shot(name: String) {
        rule.waitForIdle()
        val b = rule.onAllNodes(isRoot()).onFirst().captureToImage().asAndroidBitmap()
        File(out, "$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun picture(w: Int, h: Int, at: Int) = Bitmap.createScaledBitmap(Bitmap.createBitmap(sheet, 40 + at * 60, 300, 200, 150), w, h, true)

    private fun addPhotos(n: Int) {
        val lib = (RuntimeEnvironment.getApplication() as App).library
        for (i in 0 until n) {
            val sq = i % 3 == 2; val id = "${1_760_000_000_000 + i}"; val w = 3072; val h = if (sq) 3072 else 4096
            val e = Export("content://media/$i", "KESAR_$i.png", "image/png", w, h, 16, 68_412_345, Look("honey_rose_tea_rose"), if (sq) Ratio.SQUARE else Ratio.FOUR_THREE)
            lib.put(Photo(id, id.toLong(), Kind.BURST, e.ratio, e.look, stage = Stage.READY, exports = if (i == n - 1) emptyList() else listOf(e), note = "9 photos merged, 7.7 used per pixel; 3.0× lens added detail to 40% of its area (match 0.98, scale 0.983); 9.1 s", sourceW = 3072, sourceH = 4096))
            for ((f, k) in listOf(lib.thumb(id) to 4, lib.view(id) to 2)) f.outputStream().use { o -> picture(w / k / 2, h / k / 2, i).compress(Bitmap.CompressFormat.JPEG, 90, o) }
        }
    }

    private fun thumbs() = rule.runOnIdle { shell.catalog.all.forEachIndexed { i, f -> shell.thumbs[f.id] = picture(288, 384, i % 8).asImageBitmap() } }
    private fun node(d: String) = rule.onNode(hasContentDescription(d))

    // ---------------------------------------------------------------- pictures of every screen
    private fun every(tag: String) {
        addPhotos(8); begin(); thumbs()
        rule.runOnIdle { shell.library.update(shell.library.photos.value[0].id) { it.copy(stage = Stage.WORKING) } }
        shot("$tag-camera")
        rule.runOnIdle { shell.change { it.copy(grid = true, timer = 3, flash = Flash.AUTO, ratio = Ratio.SQUARE) }; camera { it.copy(zoom = 3f, ev = 4, locked = false) } }
        rule.waitForIdle(); shot("$tag-camera-square")
        for (s in listOf(Sheet.FILTERS, Sheet.SETTINGS, Sheet.MANUAL)) { rule.runOnIdle { shell.sheet = s }; shot("$tag-${s.name.lowercase()}") }
        rule.runOnIdle { shell.sheet = Sheet.NONE; shell.screen = Screen.Gallery }; Thread.sleep(400); shot("$tag-gallery")
        rule.runOnIdle { shell.screen = Screen.Photo(shell.library.photos.value[1].id) }; Thread.sleep(400); shot("$tag-photo")
        node("Delete").performClick(); shot("$tag-delete")
    }
    @Test fun screensOnATypicalPhone() = every("typical")
    @Test @Config(qualifiers = "w360dp-h640dp-xhdpi") fun screensOnASmallPhone() = every("small")
    @Test @Config(qualifiers = "w480dp-h1040dp-xhdpi") fun screensOnALargePhone() = every("large")

    // ---------------------------------------------------------------- controls
    @Test fun filterWheelTurnsAndCoasts() {
        begin(); val from = shell.catalog.index(shell.settings.look.filter)
        node("Filter wheel").performTouchInput { down(center); repeat(8) { moveBy(Offset(-12.dp.toPx(), 0f), 30) }; advanceEventTime(300); up() }
        rule.waitForIdle(); val a = shell.catalog.index(shell.settings.look.filter)
        assertTrue("dragging 96 dp should pass about three filters, passed ${a - from}", a - from in 2..5)
        node("Filter wheel").performTouchInput { swipeLeft(durationMillis = 90) }
        rule.waitForIdle(); val b = shell.catalog.index(shell.settings.look.filter)
        println("    wheel: slow drag moved ${a - from}, fling moved ${b - a}")
        assertTrue("a fling should coast further", Math.floorMod(b - a, 60) in a - from + 1..40)
    }

    @Test fun tappingTheWheelEndsMovesOneFilter() {
        begin()
        fun now() = shell.catalog.index(shell.settings.look.filter)
        val from = now()
        node("Filter wheel").performTouchInput { click(Offset(width * .9f, centerY)) }; rule.waitForIdle(); assertEquals(from + 1, now())
        node("Filter wheel").performTouchInput { click(Offset(width * .1f, centerY)) }; rule.waitForIdle(); assertEquals(from, now())
        node("Filter wheel").performTouchInput { click(center) }; rule.waitForIdle(); assertEquals(from, now())
    }

    @Test fun startsNaturalAndTheWheelSwitchesTheFilter() {
        begin(); val first = shell.settings.look.filter
        assertTrue("a normal photo must not be filtered", shell.settings.shown.natural); assertEquals(Capture.PHONE, shell.settings.capture); assertEquals("Natural", shell.lookName)
        node("Filter wheel").performTouchInput { click(center) }; rule.waitForIdle(); assertEquals(Look(first), shell.settings.shown)
        node("Filter wheel").performTouchInput { click(center) }; rule.waitForIdle(); assertTrue(shell.settings.shown.natural)
        node("Filter wheel").performTouchInput { click(Offset(width * .9f, centerY)) }; rule.waitForIdle(); assertFalse(shell.settings.shown.natural); assertNotEquals(first, shell.settings.shown.filter)
        rule.runOnIdle { shell.sheet = Sheet.FILTERS }; rule.waitForIdle()
        node("Natural, no filter").performClick(); rule.waitForIdle(); assertTrue(shell.settings.shown.natural); shot("filters-natural")
        node("Strength").performTouchInput { click(Offset(width * .8f, centerY)) }; rule.waitForIdle(); assertTrue(shell.settings.filterOn && shell.settings.look.strength in 60..95)
    }

    /** Someone who already has the app keeps their choices but gets the better photos. */
    @Test fun oldSettingsMoveToTheNewDefaults() {
        val old = """{"png":false,"fullSensor":true,"burst":true,"lensZoom":true,"grid":true,"look":{"filter":"meadow_clover","strength":80},"sounds":true}"""
        val s = kotlinx.serialization.json.Json { ignoreUnknownKeys = true; coerceInputValues = true }.decodeFromString<Settings>(old)
        assertEquals(Capture.PHONE, s.capture); assertTrue(s.shown.natural); assertTrue(s.grid); assertFalse(s.png); assertEquals("meadow_clover", s.look.filter)
    }

    @Test fun lightStaysAboveTheWorld() {
        val up = lightFrom(0f, 9.81f); val right = lightFrom(9.81f, 0f); val left = lightFrom(-9.81f, 0f); val flat = lightFrom(0f, 0f)
        assertTrue("$up", up.y < -.7f && up.x < 0); assertTrue("$right", right.x > .8f); assertTrue("$left", left.x < -.8f); assertEquals(RestLight.x, flat.x, .01f); assertEquals(RestLight.y, flat.y, .01f)
        for (x in -10..10) for (y in -10..10) assertTrue(lightFrom(x.toFloat(), y.toFloat()).getDistance() <= 1.001f)
    }

    /** Close views of the metal parts, lit from three sides and in use. */
    @Test @Config(qualifiers = "w420dp-h920dp-xxhdpi") fun metalUnderMovingLight() {
        addPhotos(3); begin()
        shot("metal-rest")
        light.value = lightFrom(8f, 5f); shot("metal-tilted")
        light.value = RestLight; camera { it.copy(ev = 4, front = false) }
        node("Filter wheel").performTouchInput { down(center); repeat(5) { moveBy(Offset(-9.dp.toPx(), 0f), 30) } }
        shot("metal-turning"); node("Filter wheel").performTouchInput { up() }
        node("Shutter").performTouchInput { down(center) }; shot("metal-pressed"); node("Shutter").performTouchInput { cancel() }
    }

    @Test fun viewfinderSwipeCompareAndRatio() {
        begin(); val first = shell.settings.look.filter
        node("Viewfinder").performTouchInput { swipeLeft(centerX + 150, centerX - 150, 200) }
        rule.waitForIdle(); assertEquals(shell.catalog.index(first) + 1, shell.catalog.index(shell.settings.look.filter))
        node("Viewfinder").performTouchInput { swipeRight(centerX - 150, centerX + 150, 200) }
        rule.waitForIdle(); assertEquals(first, shell.settings.look.filter)
        rule.mainClock.autoAdvance = false
        node("Viewfinder").performTouchInput { down(center) }
        rule.mainClock.advanceTimeBy(600); assertTrue("holding shows the original", shell.comparing); assertTrue(shell.view.state.original)
        node("Viewfinder").performTouchInput { up() }
        rule.mainClock.advanceTimeBy(100); assertFalse(shell.comparing); assertFalse(shell.view.state.original)
        rule.mainClock.autoAdvance = true
        node("Ratio 3:4").performTouchInput { click() }; rule.waitForIdle()
        assertEquals(Ratio.SQUARE, shell.settings.ratio); assertEquals(Ratio.SQUARE, shell.view.state.ratio)
    }

    @Test fun exposureDialTurns() {
        begin()
        node("Exposure").performTouchInput {
            val r = width * .35f; fun at(deg: Float) = center + Offset(kotlin.math.sin(Math.toRadians(deg.toDouble())).toFloat() * r, -kotlin.math.cos(Math.toRadians(deg.toDouble())).toFloat() * r)
            down(at(0f)); for (d in 5..45 step 5) moveTo(at(d.toFloat())); up()
        }
        rule.waitForIdle(); assertEquals("45 degrees is three steps", 3, shell.engine.state.value.ev)
        node("Exposure").performTouchInput { click(); advanceEventTime(120); click() }
        rule.waitForIdle(); assertEquals("double tap returns to zero", 0, shell.engine.state.value.ev)
    }

    @Test fun flashGridTimerSettings() {
        begin()
        node("Flash").performTouchInput { click(Offset(width * .9f, height / 2f)) }; rule.waitForIdle(); assertEquals(Flash.ON, shell.settings.flash)
        node("Flash").performTouchInput { swipe(Offset(width * .9f, height / 2f), Offset(width * .1f, height / 2f), 200) }; rule.waitForIdle(); assertEquals(Flash.OFF, shell.settings.flash)
        node("Grid").performTouchInput { click() }; rule.waitForIdle(); assertTrue(shell.settings.grid)
        for (t in listOf(3, 10, 0)) { node("Timer").performTouchInput { click() }; rule.waitForIdle(); assertEquals(t, shell.settings.timer) }
        node("Settings").performTouchInput { click() }; rule.waitForIdle(); assertEquals(Sheet.SETTINGS, shell.sheet)
        node("JPEG 100").performTouchInput { click() }; rule.waitForIdle(); assertFalse(shell.settings.png)
        node("Volume keys take photos").performScrollTo().performTouchInput { click() }; rule.waitForIdle(); assertFalse(shell.settings.volumeShutter)
        node("Haptics").performScrollTo().performTouchInput { click() }; rule.waitForIdle(); assertFalse(shell.feel.haptics)
        node("Camera sounds").performScrollTo().performTouchInput { click() }; rule.waitForIdle(); assertFalse(shell.feel.sounds)
    }

    @Test fun filterDrawerSlidersAndFavourites() {
        begin(); thumbs(); rule.onNode(hasContentDescription("Filter ", substring = true) and hasClickAction() and !hasContentDescription("wheel", substring = true)).performTouchInput { click() }
        rule.waitForIdle(); assertEquals(Sheet.FILTERS, shell.sheet)
        rule.onAllNodes(hasScrollToNodeAction())[0].performScrollToNode(hasContentDescription("Meadow")); node("Meadow").performTouchInput { click() }; rule.waitForIdle()
        val f = shell.catalog.all.first { it.family == "Meadow" }
        node(f.name).performTouchInput { click(Offset(width / 2f, height * .7f)) }; rule.waitForIdle(); assertEquals(f.id, shell.settings.look.filter)
        node("Add ${f.name} to favourites").performTouchInput { click() }; rule.waitForIdle(); assertTrue(f.id in shell.settings.favourites)
        val g = shell.catalog.all[shell.catalog.index(f.id) + 2]; val before = shell.settings
        node("Add ${g.name} to favourites").performTouchInput { swipe(center, center - Offset(180.dp.toPx(), 0f), 250) }; rule.waitForIdle()
        assertEquals("scrolling the row must not press what is under the finger", before, shell.settings)
        node("Add ${g.name} to favourites").performTouchInput { down(center); advanceEventTime(200); moveBy(-Offset(180.dp.toPx(), 0f), 0); up() }; rule.waitForIdle()
        assertEquals("also when the phone is too busy to report the way", before, shell.settings)
        node("Strength").performTouchInput { swipe(Offset(width * .8f, height / 2f), Offset(width * .25f, height / 2f), 300) }; rule.waitForIdle()
        val v = shell.settings.look.strength; assertTrue("strength is $v", v in 15..30)
        rule.runOnIdle { shell.step(1); shell.step(-1) }; assertEquals("slider positions are remembered per filter", v, shell.settings.look.strength)
        rule.onAllNodes(hasScrollToNodeAction())[0].performScrollToNode(hasContentDescription("Favourites")); node("Favourites").performTouchInput { click() }; rule.waitForIdle(); node("Remove ${f.name} from favourites").assertExists()
        node("Done").performTouchInput { click() }; rule.waitForIdle(); assertEquals(Sheet.NONE, shell.sheet)
    }

    @Test fun lensSliderStopsOnRealLenses() {
        var z by mutableStateOf(1f); lateinit var feel: com.iamsandeshk.kesar.feel.Feel
        rule.setContent { feel = remember { com.iamsandeshk.kesar.feel.Feel(rule.activity) }; CompositionLocalProvider(LocalFeel provides feel) { LensSlider(z, listOf(.6f, 1f, 3f, 5f), 15f, androidx.compose.ui.Modifier, 1.dp) { z = it } } }
        val seen = mutableListOf<Float>()
        for (i in 0..3) { node("Lens and zoom").performTouchInput { click(Offset(29.dp.toPx() + i / 4f * (width - 58.dp.toPx()), height / 2f)) }; rule.waitForIdle(); seen += z }
        assertEquals(listOf(.6f, 1f, 3f, 5f), seen)
        node("Lens and zoom").performTouchInput { swipe(Offset(29.dp.toPx(), height / 2f), Offset(width - 29.dp.toPx(), height / 2f), 400) }; rule.waitForIdle()
        assertEquals(15f, z, .2f)
    }

    @Test fun shutterRefusesWithoutCameraAndCountsDown() {
        begin(); rule.runOnIdle { shell.change { it.copy(timer = 3) } }; rule.mainClock.autoAdvance = false
        node("Shutter").performTouchInput { click() }; rule.mainClock.advanceTimeBy(200)
        assertEquals(3, shell.countdown)
        node("Cancel timer").performTouchInput { click() }; rule.mainClock.advanceTimeBy(200); assertEquals(0, shell.countdown)
        rule.runOnIdle { camera { it.copy(ready = false) } }; node("Shutter").performTouchInput { click() }; rule.mainClock.advanceTimeBy(200); assertEquals(0, shell.countdown)
    }

    @Test fun cameraRestsWhileTheGalleryIsOpen() {
        begin(); assertFalse(shell.cameraRests); rule.mainClock.autoAdvance = false
        rule.runOnUiThread { shell.screen = Screen.Gallery }; rule.mainClock.advanceTimeBy(5000); assertFalse("a quick look keeps it on", shell.cameraRests)
        rule.mainClock.advanceTimeBy(4000); assertTrue(shell.cameraRests)
        rule.runOnUiThread { shell.screen = Screen.Camera }; assertFalse(shell.cameraRests)
    }

    // ---------------------------------------------------------------- gallery
    @Test fun galleryOpensShowsDetailsAndDeletesOnlyAfterAsking() {
        addPhotos(3); begin()
        node("Gallery").performTouchInput { click() }; rule.waitForIdle(); assertEquals(Screen.Gallery, shell.screen)
        rule.onAllNodesWithContentDescription("Photo, Tea Rose")[1].performTouchInput { click() }; rule.waitForIdle()
        val id = (shell.screen as Screen.Photo).id; val n = shell.library.photos.value.size
        rule.onNodeWithText("3072 × 4096, PNG 16-bit, 68.4 MB").assertExists()
        node("Delete").performTouchInput { click() }; rule.waitForIdle(); assertEquals(n, shell.library.photos.value.size)
        node("Keep").performTouchInput { click() }; rule.waitForIdle(); assertNotNull(shell.library[id])
        node("Delete").performTouchInput { click() }; node("Delete for good").performTouchInput { click() }
        rule.waitUntil(5000) { shell.library[id] == null }; assertEquals(n - 1, shell.library.photos.value.size)
        val gone = File(RuntimeEnvironment.getApplication().filesDir, "originals/$id"); rule.waitUntil(5000) { !gone.exists() }
        rule.waitForIdle(); assertFalse("the folder came back", gone.exists())
    }
}
