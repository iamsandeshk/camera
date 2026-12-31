package com.iamsandeshk.kesar.feel

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaActionSound
import android.media.SoundPool
import android.os.Build
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.VibrationEffect.Composition as Prim
import android.os.Vibrator
import android.os.VibratorManager
import androidx.camera.core.CameraInfo
import java.io.File
import java.util.concurrent.Executors
import kotlin.random.Random

/** Every control has its own touch and sound. */
enum class Cue { WHEEL, DIAL, LENS, SWITCH, BUTTON, HALF_PRESS, SHUTTER, FLIP, LOCK, COUNT, LEVEL, REFUSE, FAMILY, END, FOCUS, WIND, LAST, OPEN, CLOSE, TRASH }

class Feel(context: Context) {
    @Volatile var haptics = true
    @Volatile var sounds = true
    /** 0..1 */
    @Volatile var loudness = .5f
    @Volatile var whenSilent = false
    private val vib: Vibrator = if (Build.VERSION.SDK_INT >= 31) context.getSystemService(VibratorManager::class.java).defaultVibrator
        else @Suppress("DEPRECATION") (context.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator)
    private val worker = Executors.newSingleThreadExecutor()
    /** In some countries a phone's shutter must be heard; there the system's own sound is always used. */
    private val lawful = runCatching { CameraInfo.mustPlayShutterSound() }.getOrDefault(false)
    private val action by lazy { MediaActionSound().apply { load(MediaActionSound.SHUTTER_CLICK) } }
    private val audio = context.getSystemService(AudioManager::class.java)
    /** Several sounds may ring at once, as in a real camera. */
    private val pool = SoundPool.Builder().setMaxStreams(8).setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()).build()
    private val ids = java.util.concurrent.ConcurrentHashMap<Cue, Int>()
    private val effects: Map<Cue, VibrationEffect>

    init {
        effects = Cue.entries.mapNotNull { c -> effect(c)?.let { c to it } }.toMap()
        worker.execute {
            val dir = File(context.cacheDir, "sounds").apply { mkdirs() }
            for (c in Cue.entries) runCatching { Synth.sound(c)?.let { s -> val f = File(dir, "${c.name}.wav"); f.outputStream().use { Synth.wav(s, it) }; ids[c] = pool.load(f.path, 1) } }
        }
    }

    /** True while the phone itself is on silent or vibrate and the person has not asked for sounds there. */
    val muted get() = !whenSilent && audio.ringerMode != AudioManager.RINGER_MODE_NORMAL
    val volumeOff get() = audio.getStreamVolume(AudioManager.STREAM_MUSIC) == 0

    fun play(c: Cue) {
        if (haptics) effects[c]?.let { e -> runCatching { if (Build.VERSION.SDK_INT >= 33) vib.vibrate(e, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_TOUCH)) else vib.vibrate(e) } }
        if (c == Cue.SHUTTER && lawful) action.play(MediaActionSound.SHUTTER_CLICK)
        else if (sounds && !muted) worker.execute {
            // Moving parts never sound twice exactly the same.
            val loose = c == Cue.WHEEL || c == Cue.DIAL || c == Cue.BUTTON || c == Cue.LENS
            val v = loudness * (if (loose) .85f + Random.nextFloat() * .15f else 1f)
            ids[c]?.let { pool.play(it, v, v, if (c == Cue.SHUTTER || c == Cue.WIND) 2 else 1, 0, if (loose) .96f + Random.nextFloat() * .08f else 1f) }
        }
    }

    private fun effect(c: Cue): VibrationEffect? {
        if (!vib.hasVibrator()) return null
        fun rich(vararg p: Triple<Int, Float, Int>): VibrationEffect? {
            if (Build.VERSION.SDK_INT < 30 || !vib.areAllPrimitivesSupported(*p.map { it.first }.toIntArray())) return null
            return VibrationEffect.startComposition().apply { p.forEach { addPrimitive(it.first, it.second, it.third) } }.compose()
        }
        fun plain(id: Int, ms: Long, power: Int) = if (Build.VERSION.SDK_INT >= 29) VibrationEffect.createPredefined(id) else VibrationEffect.createOneShot(ms, power)
        val tick = 2; val click = 0; val heavy = 5; val double = 1       // VibrationEffect.EFFECT_*
        if (Build.VERSION.SDK_INT >= 31) when (c) {
            Cue.WHEEL -> rich(Triple(Prim.PRIMITIVE_LOW_TICK, 0.7f, 0))
            Cue.DIAL -> rich(Triple(Prim.PRIMITIVE_TICK, 0.75f, 0))
            Cue.LENS -> rich(Triple(Prim.PRIMITIVE_CLICK, 0.55f, 0), Triple(Prim.PRIMITIVE_TICK, 0.4f, 30))
            Cue.SWITCH -> rich(Triple(Prim.PRIMITIVE_CLICK, 0.8f, 0))
            Cue.BUTTON -> rich(Triple(Prim.PRIMITIVE_CLICK, 0.4f, 0))
            Cue.HALF_PRESS -> rich(Triple(Prim.PRIMITIVE_LOW_TICK, 1f, 0))
            Cue.SHUTTER -> rich(Triple(Prim.PRIMITIVE_CLICK, 1f, 0), Triple(Prim.PRIMITIVE_THUD, 0.5f, 25))
            Cue.FLIP -> rich(Triple(Prim.PRIMITIVE_QUICK_RISE, 0.5f, 0), Triple(Prim.PRIMITIVE_CLICK, 0.6f, 60))
            Cue.LOCK -> rich(Triple(Prim.PRIMITIVE_CLICK, 0.6f, 0), Triple(Prim.PRIMITIVE_CLICK, 0.9f, 60))
            Cue.COUNT, Cue.LEVEL, Cue.LAST -> rich(Triple(Prim.PRIMITIVE_TICK, 0.5f, 0))
            Cue.FAMILY -> rich(Triple(Prim.PRIMITIVE_CLICK, 0.5f, 0))
            Cue.END -> rich(Triple(Prim.PRIMITIVE_THUD, 0.45f, 0))
            Cue.WIND -> rich(*Array(8) { Triple(Prim.PRIMITIVE_LOW_TICK, .25f + .04f * it, 42) }, Triple(Prim.PRIMITIVE_CLICK, .5f, 30))
            Cue.TRASH -> rich(Triple(Prim.PRIMITIVE_THUD, 0.5f, 60))
            Cue.FOCUS, Cue.OPEN, Cue.CLOSE -> return null
            Cue.REFUSE -> rich(Triple(Prim.PRIMITIVE_CLICK, 0.9f, 0), Triple(Prim.PRIMITIVE_CLICK, 0.9f, 90), Triple(Prim.PRIMITIVE_CLICK, 0.9f, 90))
        }?.let { return it }
        return when (c) {
            Cue.WHEEL, Cue.DIAL, Cue.COUNT, Cue.LEVEL, Cue.HALF_PRESS -> plain(tick, 8, 60)
            Cue.LENS, Cue.SWITCH, Cue.BUTTON, Cue.FLIP -> plain(click, 14, 120)
            Cue.SHUTTER -> plain(heavy, 24, 230)
            Cue.FAMILY, Cue.END, Cue.TRASH -> plain(click, 14, 140)
            Cue.LAST -> plain(tick, 8, 60)
            Cue.FOCUS, Cue.OPEN, Cue.CLOSE, Cue.WIND -> null
            Cue.LOCK, Cue.REFUSE -> plain(double, 30, 180)
        }
    }

    fun release() { worker.execute { pool.release() }; worker.shutdown() }
}
