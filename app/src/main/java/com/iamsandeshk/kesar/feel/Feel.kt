package com.iamsandeshk.kesar.feel

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaActionSound
import android.os.Build
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.VibrationEffect.Composition as Prim
import android.os.Vibrator
import android.os.VibratorManager
import androidx.camera.core.CameraInfo
import java.util.concurrent.Executors
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin
import kotlin.random.Random

/** Every control has its own touch and sound. */
enum class Cue { WHEEL, DIAL, LENS, SWITCH, BUTTON, HALF_PRESS, SHUTTER, FLIP, LOCK, COUNT, LEVEL, REFUSE }

class Feel(context: Context) {
    @Volatile var haptics = true
    @Volatile var sounds = true
    private val vib: Vibrator = if (Build.VERSION.SDK_INT >= 31) context.getSystemService(VibratorManager::class.java).defaultVibrator
        else @Suppress("DEPRECATION") (context.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator)
    private val worker = Executors.newSingleThreadExecutor()
    /** In some countries a phone's shutter must be heard; there the system's own sound is always used. */
    private val lawful = runCatching { CameraInfo.mustPlayShutterSound() }.getOrDefault(false)
    private val action by lazy { MediaActionSound().apply { load(MediaActionSound.SHUTTER_CLICK) } }
    private val tracks = HashMap<Cue, AudioTrack>()
    private val effects: Map<Cue, VibrationEffect>

    init {
        effects = Cue.entries.mapNotNull { c -> effect(c)?.let { c to it } }.toMap()
        worker.execute { for (c in Cue.entries) sound(c)?.let { s -> runCatching { track(s) }.getOrNull()?.let { tracks[c] = it } } }
    }

    fun play(c: Cue) {
        if (haptics) effects[c]?.let { e -> runCatching { if (Build.VERSION.SDK_INT >= 33) vib.vibrate(e, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_TOUCH)) else vib.vibrate(e) } }
        if (c == Cue.SHUTTER && lawful) action.play(MediaActionSound.SHUTTER_CLICK)
        else if (sounds) worker.execute { runCatching { tracks[c]?.run { if (playState == AudioTrack.PLAYSTATE_PLAYING) stop(); reloadStaticData(); play() } } }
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
            Cue.COUNT, Cue.LEVEL -> rich(Triple(Prim.PRIMITIVE_TICK, 0.5f, 0))
            Cue.REFUSE -> rich(Triple(Prim.PRIMITIVE_CLICK, 0.9f, 0), Triple(Prim.PRIMITIVE_CLICK, 0.9f, 90), Triple(Prim.PRIMITIVE_CLICK, 0.9f, 90))
        }?.let { return it }
        return when (c) {
            Cue.WHEEL, Cue.DIAL, Cue.COUNT, Cue.LEVEL, Cue.HALF_PRESS -> plain(tick, 8, 60)
            Cue.LENS, Cue.SWITCH, Cue.BUTTON, Cue.FLIP -> plain(click, 14, 120)
            Cue.SHUTTER -> plain(heavy, 24, 230)
            Cue.LOCK, Cue.REFUSE -> plain(double, 30, 180)
        }
    }

    /** A struck part: a noise snap plus a few decaying resonances. Everything is computed here, nothing is sampled. */
    private class Hit(val at: Float, val gain: Float, val snap: Float, val tones: List<Pair<Float, Float>>, val decay: Float)

    private fun sound(c: Cue): ShortArray? {
        fun h(at: Float, g: Float, snap: Float, d: Float, vararg f: Float) = Hit(at, g, snap, f.map { it to 1f / f.size }, d)
        val hits = when (c) {
            Cue.WHEEL -> listOf(h(0f, .16f, .5f, .007f, 1900f, 3100f))
            Cue.DIAL -> listOf(h(0f, .2f, .35f, .010f, 2600f, 4300f))
            Cue.LENS -> listOf(h(0f, .24f, .4f, .016f, 900f, 1700f), h(.028f, .12f, .6f, .006f, 3300f))
            Cue.SWITCH -> listOf(h(0f, .3f, .5f, .012f, 1300f, 2700f), h(.02f, .16f, .3f, .012f, 780f))
            Cue.BUTTON -> listOf(h(0f, .18f, .3f, .010f, 1100f, 2100f))
            Cue.HALF_PRESS -> listOf(h(0f, .1f, .4f, .007f, 1500f))
            Cue.SHUTTER -> listOf(h(0f, .5f, .7f, .014f, 620f, 1450f, 3800f), h(.045f, .42f, .6f, .02f, 410f, 1100f, 2900f), h(.075f, .12f, .8f, .03f, 5200f))
            Cue.FLIP -> listOf(h(0f, .1f, .9f, .05f, 500f), h(.09f, .24f, .4f, .014f, 980f, 1900f))
            Cue.LOCK -> listOf(h(0f, .2f, .3f, .012f, 1500f), h(.06f, .26f, .3f, .015f, 2000f, 3000f))
            Cue.COUNT -> listOf(h(0f, .22f, .1f, .03f, 1250f))
            Cue.REFUSE -> listOf(h(0f, .26f, .2f, .03f, 230f, 350f), h(.1f, .26f, .2f, .03f, 210f, 320f))
            Cue.LEVEL -> return null
        }
        val n = ((hits.maxOf { it.at + it.decay * 7 } + .01f) * RATE).toInt(); val r = Random(c.ordinal); val mix = FloatArray(n)
        for (x in hits) {
            var low = 0f; val s = (x.at * RATE).toInt()
            for (i in s until n) {
                val t = (i - s) / RATE.toFloat(); low += (r.nextFloat() * 2 - 1 - low) * .55f
                var v = low * x.snap * exp(-t / (x.decay * .35f))
                for ((f, g) in x.tones) v += sin(2 * PI.toFloat() * f * t) * g * exp(-t / x.decay)
                mix[i] += v * x.gain * minOf(1f, t * 4000)
            }
        }
        return ShortArray(n) { (mix[it].coerceIn(-1f, 1f) * minOf(1f, (n - it) / 200f) * 32767).toInt().toShort() }
    }

    private fun track(s: ShortArray) = AudioTrack.Builder()
        .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
        .setAudioFormat(AudioFormat.Builder().setSampleRate(RATE).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
        .setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(s.size * 2).build().also { it.write(s, 0, s.size) }

    fun release() { worker.execute { tracks.values.forEach { it.release() }; tracks.clear() }; worker.shutdown() }
    private companion object { const val RATE = 44100 }
}
