package app.luna.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sin
import kotlin.random.Random

class BeatsTest {
    private val rate = 11025

    /** Kick drums on the beat, quieter hats between them, a held chord and some noise. */
    private fun drums(bpm: Double, firstMs: Double, seconds: Int = 30): FloatArray {
        val random = Random(1)
        val sound = FloatArray(rate * seconds) { (0.1 * sin(2 * PI * 220 * it / rate) + 0.02 * random.nextDouble(-1.0, 1.0)).toFloat() }
        var half = 0
        while (true) {
            val at = ((firstMs / 1000 + half * 30 / bpm) * rate).toInt()
            if (at >= sound.size) return sound
            for (i in 0 until minOf(1500, sound.size - at)) {
                val fade = exp(-i / 300.0)
                sound[at + i] += (if (half % 2 == 0) 0.8 * fade * sin(2 * PI * 60 * i / rate) else 0.15 * fade * random.nextDouble(-1.0, 1.0)).toFloat()
            }
            half++
        }
    }

    @Test
    fun findsTempoAndWhereTheBeatsFall() {
        val wrong = mutableListOf<String>()
        for ((bpm, first) in listOf(84.0 to 100.0, 96.3 to 410.0, 120.0 to 0.0, 128.0 to 250.0, 150.7 to 33.0)) {
            val beats = findBeats(drums(bpm, first), rate)!!
            assertEquals("tempo of $bpm", bpm, beats.bpm, 0.15)
            val late = (beats.firstMs - first).mod(beats.periodMs)
            val off = if (late > beats.periodMs / 2) late - beats.periodMs else late
            println("$bpm -> ${beats.bpm}, off by $off ms, strength ${beats.strength}")
            if (abs(off) >= 15) wrong += "$bpm is $off ms off the beat"
        }
        assertEquals(emptyList<String>(), wrong)
    }

    @Test
    fun noiseHasNoStrongBeat() {
        val random = Random(2)
        val noise = findBeats(FloatArray(rate * 30) { random.nextFloat() - 0.5f }, rate)!!
        println("noise strength ${noise.strength}")
        assertTrue(noise.strength < findBeats(drums(120.0, 0.0), rate)!!.strength / 2)
        assertEquals(null, findBeats(FloatArray(rate * 30), rate))
    }
}
