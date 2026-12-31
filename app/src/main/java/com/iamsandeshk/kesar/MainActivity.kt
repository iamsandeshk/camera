package com.iamsandeshk.kesar

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS
import android.view.KeyEvent
import android.view.OrientationEventListener
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.iamsandeshk.kesar.feel.Cue
import com.iamsandeshk.kesar.ui.*
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot

class MainActivity : ComponentActivity() {
    lateinit var shell: Shell; private set
    private val needed = buildList { add(Manifest.permission.CAMERA); if (Build.VERSION.SDK_INT < 29) add(Manifest.permission.WRITE_EXTERNAL_STORAGE) }.toTypedArray()
    private var allowed by mutableStateOf(false); private var asked by mutableStateOf(false)
    private val roll = mutableStateOf<Float?>(null)
    private val light = mutableStateOf(RestLight)
    private val ask = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { asked = true; check() }
    private lateinit var turning: OrientationEventListener

    private fun check() { allowed = needed.all { ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED } }

    /** Angle between the phone and the horizon, measured from the nearest upright position. */
    private val gravity = object : SensorEventListener {
        private var x = 0f; private var y = 0f; private var level = false
        override fun onAccuracyChanged(s: Sensor?, a: Int) = Unit
        override fun onSensorChanged(e: SensorEvent) {
            x += (e.values[0] - x) * .2f; y += (e.values[1] - y) * .2f
            val l = lightFrom(x, y); if ((l - light.value).getDistance() > .02f) light.value = l
            if (hypot(x, y) < 2.5f) { roll.value = null; return }          // lying flat: there is no horizon
            val a = Math.toDegrees(atan2(x, y).toDouble()).toFloat() + shell.turn; var d = ((a % 360) + 540) % 360 - 180
            if (abs(d) > 60) d = 0f
            val on = abs(d) < 1f; if (on && !level && shell.settings.level && shell.screen == Screen.Camera) shell.feel.play(Cue.LEVEL)
            level = if (level) abs(d) < 1.6f else on
            val old = roll.value; if (old == null || abs(old - d) > .15f) roll.value = d          // no redraw for tremble
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(SystemBarStyle.dark(Color.TRANSPARENT), SystemBarStyle.dark(Color.TRANSPARENT))
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // The fastest rate the screen offers at its present size, for smoother controls.
        @Suppress("DEPRECATION") val screen = if (Build.VERSION.SDK_INT >= 30) display else windowManager.defaultDisplay
        screen?.let { d -> val now = d.mode; d.supportedModes.filter { it.physicalWidth == now.physicalWidth && it.physicalHeight == now.physicalHeight }.maxByOrNull { it.refreshRate }?.let { m -> window.attributes = window.attributes.apply { preferredDisplayModeId = m.modeId } } }
        shell = Shell(this, this, lifecycleScope); check()
        turning = object : OrientationEventListener(this) {
            override fun onOrientationChanged(o: Int) {
                if (o == ORIENTATION_UNKNOWN) return
                val away = abs(((o - shell.turn) % 360 + 540) % 360 - 180)
                if (away > 55) shell.turned((o + 45) / 90 % 4 * 90)
            }
        }
        setContent {
            CompositionLocalProvider(LocalFeel provides shell.feel, LocalLight provides light) {
                if (!allowed) Welcome() else {
                    LaunchedEffect(shell.loaded) { if (shell.loaded) shell.engine.start(shell.settings) }
                    LaunchedEffect(shell.flashing) { window.attributes = window.attributes.apply { screenBrightness = if (shell.flashing) 1f else WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE } }
                    var goal by remember { mutableFloatStateOf(0f) }
                    LaunchedEffect(shell.turn) { val d = ((-shell.turn - goal) % 360 + 540) % 360 - 180; goal += d }
                    val turn by animateFloatAsState(goal, spring(.7f, 220f), label = "turn")
                    if (shell.loaded) CompositionLocalProvider(LocalTurn provides turn) {
                        Crossfade(shell.screen, label = "screen") { s ->
                            when (s) { Screen.Camera -> CameraScreen(shell, roll); Screen.Gallery -> GalleryScreen(shell); is Screen.Photo -> PhotoScreen(shell, s.id); is Screen.Edit -> EditScreen(shell, s.id) }
                        }
                    }
                }
            }
        }
        if (!allowed) ask.launch(needed)
    }

    @Composable
    private fun Welcome() = Column(Modifier.fillMaxSize().body().safeDrawingPadding().padding(32.dp), Arrangement.Center, Alignment.CenterHorizontally) {
        Label("Kesar needs the camera to take photos.", size = 22.sp, bold = true, align = TextAlign.Center)
        Label("Photos stay on this phone. The app has no internet access.", Modifier.padding(top = 10.dp, bottom = 26.dp), 16.sp, Soft, align = TextAlign.Center)
        Pill("Allow camera", Modifier.size(200.dp, 52.dp), Amber) {
            if (asked && needed.any { !shouldShowRequestPermissionRationale(it) && ContextCompat.checkSelfPermission(this@MainActivity, it) != PackageManager.PERMISSION_GRANTED }) startActivity(Intent(ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
            else ask.launch(needed)
        }
    }

    override fun onResume() {
        super.onResume(); check(); turning.enable()
        val m = getSystemService(Context.SENSOR_SERVICE) as SensorManager
        (m.getDefaultSensor(Sensor.TYPE_GRAVITY) ?: m.getDefaultSensor(Sensor.TYPE_ACCELEROMETER))?.let { m.registerListener(gravity, it, SensorManager.SENSOR_DELAY_UI) }
    }

    override fun onPause() { super.onPause(); turning.disable(); (getSystemService(Context.SENSOR_SERVICE) as SensorManager).unregisterListener(gravity) }

    private fun isShutter(code: Int) = allowed && shell.screen == Screen.Camera &&
        (code == KeyEvent.KEYCODE_CAMERA || (code == KeyEvent.KEYCODE_VOLUME_UP || code == KeyEvent.KEYCODE_VOLUME_DOWN) && shell.settings.volumeShutter)

    override fun onKeyDown(code: Int, e: KeyEvent): Boolean {
        if (!isShutter(code)) return super.onKeyDown(code, e)
        if (e.repeatCount == 0) shell.fire()
        return true
    }

    override fun onKeyUp(code: Int, e: KeyEvent) = isShutter(code) || super.onKeyUp(code, e)

    override fun onDestroy() { shell.close(); super.onDestroy() }
}
