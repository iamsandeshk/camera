package com.iamsandeshk.kesar.feel

import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sin
import kotlin.random.Random

/**
 * Every sound of the camera, computed from struck metal, sliding felt and turning gears. Nothing is sampled.
 * Each part is made of modes (a pitch, a level and how long it rings), a contact noise and a small wooden room.
 */
object Synth {
    const val RATE = 48_000

    private class Mix(seconds: Float, seed: Int) {
        val a = FloatArray((seconds * RATE).toInt()); val r = Random(seed)

        /** A tuned part that is struck: modes are hz, level, ring time. */
        fun strike(at: Float, level: Float, vararg modes: Triple<Float, Float, Float>) {
            val s = (at * RATE).toInt()
            for ((hz, g, ring) in modes) for (i in s until a.size) {
                val t = (i - s) / RATE.toFloat(); if (t > ring * 7) break
                a[i] += level * g * sin(2 * PI.toFloat() * hz * t) * exp(-t / ring) * minOf(1f, t * 3500)
            }
        }

        /** Contact noise between [low] and [high] hertz. */
        fun noise(at: Float, level: Float, long: Float, low: Float, high: Float, attack: Float = .0004f) {
            val s = (at * RATE).toInt(); var l1 = 0f; var l2 = 0f; var h = 0f
            val kl = 1 - exp(-2 * PI.toFloat() * high / RATE); val kh = 1 - exp(-2 * PI.toFloat() * low / RATE)
            for (i in s until a.size) {
                val t = (i - s) / RATE.toFloat(); if (t > attack + long * 7) break
                l1 += kl * (r.nextFloat() * 2 - 1 - l1); l2 += kl * (l1 - l2); h += kh * (l2 - h)
                a[i] += level * 2.2f * (l2 - h) * (if (t < attack) t / attack else exp(-(t - attack) / long))
            }
        }

        /** Short reflections inside the camera body, then loudness. */
        fun finish(peak: Float): ShortArray {
            val dry = a.copyOf()
            for ((ms, g) in listOf(3.1f to .22f, 7.3f to .15f, 12.7f to .09f, 19.9f to .05f)) { val d = (ms * RATE / 1000).toInt(); for (i in d until a.size) a[i] += dry[i - d] * g }
            val top = a.maxOf { abs(it) }.coerceAtLeast(1e-6f); val fade = RATE / 100
            return ShortArray(a.size) { i -> (a[i] / top * peak * minOf(1f, (a.size - 1 - i) / fade.toFloat()) * 32767).toInt().toShort() }
        }
    }

    private fun m(hz: Float, g: Float, ring: Float) = Triple(hz, g, ring)

    fun sound(c: Cue): ShortArray? {
        val x = Mix(when (c) { Cue.WIND -> .62f; Cue.FLIP -> .4f; Cue.SHUTTER -> .36f; Cue.OPEN, Cue.CLOSE, Cue.TRASH -> .3f; Cue.FOCUS, Cue.LAST -> .3f; else -> .16f }, 7 + c.ordinal)
        val peak = when (c) {
            Cue.WHEEL -> { x.noise(0f, .5f, .0016f, 1800f, 9000f); x.strike(0f, .5f, m(2350f, .8f, .006f), m(3900f, .5f, .004f), m(720f, .7f, .009f)); .42f }
            Cue.FAMILY -> { x.noise(0f, .6f, .002f, 1200f, 8000f); x.strike(0f, .7f, m(1450f, .8f, .012f), m(2900f, .4f, .007f), m(430f, .9f, .016f)); .6f }
            Cue.DIAL -> { x.noise(0f, .4f, .0012f, 3000f, 12000f); x.strike(0f, .5f, m(3300f, .8f, .007f), m(5200f, .4f, .004f), m(1150f, .5f, .008f)); .42f }
            Cue.END -> { x.noise(0f, .5f, .004f, 200f, 2500f); x.strike(0f, .9f, m(210f, 1f, .022f), m(520f, .5f, .012f)); .6f }
            Cue.LENS -> { x.noise(0f, .5f, .003f, 900f, 6000f); x.strike(0f, .7f, m(880f, .9f, .016f), m(1730f, .5f, .011f)); x.noise(.032f, .35f, .002f, 2500f, 9000f); x.strike(.032f, .4f, m(3100f, .7f, .007f)); .6f }
            Cue.SWITCH -> { x.noise(0f, .5f, .002f, 1500f, 8000f); x.strike(0f, .7f, m(1350f, .8f, .012f), m(2700f, .4f, .008f), m(390f, .7f, .014f)); x.strike(.021f, .4f, m(810f, .8f, .012f), m(2100f, .3f, .006f)); .6f }
            Cue.BUTTON -> { x.noise(0f, .35f, .0022f, 700f, 5000f); x.strike(0f, .6f, m(980f, .8f, .011f), m(1950f, .3f, .007f), m(310f, .8f, .015f)); .5f }
            Cue.HALF_PRESS -> { x.noise(0f, .3f, .002f, 800f, 4500f); x.strike(0f, .5f, m(1250f, .7f, .008f), m(420f, .6f, .011f)); .34f }
            Cue.SHUTTER -> {            // mirror up, curtain one, curtain two, mirror down
                x.noise(0f, .55f, .006f, 300f, 5000f); x.strike(0f, .6f, m(185f, 1f, .024f), m(640f, .6f, .015f), m(1500f, .4f, .010f))
                x.noise(.038f, .9f, .0045f, 1600f, 12000f); x.strike(.038f, .4f, m(3400f, .5f, .009f), m(2200f, .5f, .010f))
                x.noise(.096f, .8f, .005f, 1400f, 11000f); x.strike(.096f, .4f, m(3050f, .5f, .010f), m(1900f, .5f, .012f))
                x.noise(.121f, .6f, .009f, 200f, 4000f); x.strike(.121f, .75f, m(158f, 1f, .032f), m(480f, .6f, .02f), m(1180f, .4f, .012f), m(4300f, .10f, .03f)); .95f
            }
            Cue.WIND -> {               // film advance: a ratchet that runs up and settles
                var t = 0f; for (i in 0 until 15) { val p = i / 14f; x.noise(t, .4f, .0022f, 1500f, 8000f); x.strike(t, .42f - .1f * abs(p - .5f), m(1500f + 420f * p, .7f, .007f), m(2900f + 500f * p, .4f, .005f), m(340f, .5f, .010f)); t += .026f + .016f * (2 * p - 1).pow(2) }
                x.noise(0f, .10f, .16f, 400f, 2600f, .12f); x.noise(t, .5f, .004f, 500f, 5000f); x.strike(t, .8f, m(300f, .9f, .02f), m(920f, .6f, .014f), m(2100f, .3f, .009f)); .55f
            }
            Cue.FLIP -> { x.noise(0f, .3f, .05f, 500f, 3500f, .09f); x.noise(.16f, .6f, .004f, 700f, 6000f); x.strike(.16f, .8f, m(760f, .8f, .017f), m(1620f, .5f, .012f), m(260f, .8f, .02f)); .6f }
            Cue.LOCK -> { x.noise(0f, .3f, .002f, 1500f, 8000f); x.strike(0f, .5f, m(1500f, .8f, .012f)); x.noise(.062f, .5f, .003f, 900f, 7000f); x.strike(.062f, .8f, m(1980f, .7f, .018f), m(2970f, .4f, .012f), m(420f, .7f, .018f)); .6f }
            Cue.FOCUS -> { x.strike(0f, .5f, m(2093f, 1f, .022f), m(4186f, .15f, .012f)); x.strike(.075f, .5f, m(2637f, 1f, .035f), m(5274f, .15f, .015f)); .3f }
            Cue.COUNT -> { x.noise(0f, .2f, .002f, 1500f, 6000f); x.strike(0f, .7f, m(1175f, 1f, .03f), m(2350f, .25f, .016f)); .5f }
            Cue.LAST -> { x.noise(0f, .2f, .002f, 1500f, 6000f); x.strike(0f, .7f, m(1760f, 1f, .05f), m(3520f, .25f, .025f)); .6f }
            Cue.OPEN -> { x.noise(0f, .5f, .04f, 350f, 2600f, .10f); x.strike(.17f, .5f, m(480f, .8f, .013f), m(1250f, .4f, .008f)); .32f }
            Cue.CLOSE -> { x.noise(0f, .45f, .025f, 300f, 2200f, .06f); x.noise(.1f, .5f, .003f, 400f, 4000f); x.strike(.1f, .9f, m(330f, .9f, .018f), m(890f, .5f, .011f)); .4f }
            Cue.TRASH -> { x.noise(0f, .6f, .05f, 900f, 6500f, .05f); x.strike(.15f, .8f, m(170f, 1f, .03f), m(410f, .4f, .018f)); .5f }
            Cue.REFUSE -> { for (at in listOf(0f, .085f)) { x.noise(at, .3f, .004f, 200f, 1500f); x.strike(at, .8f, m(225f, 1f, .022f), m(340f, .6f, .018f), m(690f, .25f, .01f)) }; .6f }
            Cue.LEVEL -> return null            // felt, not heard
        }
        return x.finish(peak)
    }

    fun wav(s: ShortArray, o: OutputStream) {
        val b = ByteBuffer.allocate(44 + s.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()).putInt(36 + s.size * 2).put("WAVEfmt ".toByteArray()).putInt(16).putShort(1).putShort(1).putInt(RATE).putInt(RATE * 2).putShort(2).putShort(16).put("data".toByteArray()).putInt(s.size * 2)
        for (v in s) b.putShort(v); o.write(b.array())
    }
}
