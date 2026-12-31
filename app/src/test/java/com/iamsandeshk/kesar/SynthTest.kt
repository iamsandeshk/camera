package com.iamsandeshk.kesar

import com.iamsandeshk.kesar.feel.Cue
import com.iamsandeshk.kesar.feel.Synth
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import kotlin.math.abs

class SynthTest {
    /** Also leaves the sounds in build/sounds for listening. */
    @Test fun everySoundIsCleanLoudEnoughAndDifferent() {
        val dir = File("build/sounds").apply { mkdirs() }; val all = HashMap<Cue, ShortArray>()
        for (c in Cue.entries) {
            val s = Synth.sound(c); if (c == Cue.LEVEL) { assertNull(s); continue }
            all[c] = s!!; File(dir, "$c.wav").outputStream().use { Synth.wav(s, it) }
            val peak = s.maxOf { abs(it.toInt()) }
            assertTrue("$c is too quiet: $peak", peak > 9000); assertTrue("$c clips", peak < 32700); assertTrue("$c ends with a click", abs(s.last().toInt()) < 50)
            assertTrue("$c has a constant offset", abs(s.average()) < 500)          // a low thud that dies away leaves a little
            val from = s.indexOfFirst { abs(it.toInt()) > peak / 10 } / 48f; if (c != Cue.OPEN && c != Cue.CLOSE && c != Cue.FLIP && c != Cue.TRASH) assertTrue("$c starts late: $from ms", from < 4)
        }
        val l = all.entries.toList(); for (i in l.indices) for (j in 0 until i) assertFalse("${l[i].key} = ${l[j].key}", l[i].value.contentEquals(l[j].value))
    }
}
