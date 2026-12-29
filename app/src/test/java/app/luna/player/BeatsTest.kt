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
            val beats = findBeats(drums(bpm, first), rate)!!.beats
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
        val noise = findBeats(FloatArray(rate * 30) { random.nextFloat() - 0.5f }, rate)!!.beats
        println("noise strength ${noise.strength}")
        assertTrue(noise.strength < findBeats(drums(120.0, 0.0), rate)!!.beats.strength / 2)
        assertEquals(null, findBeats(FloatArray(rate * 30), rate))
    }

    /** A stretch at 120 BPM whose first beat is [firstMs] in, with a kick on half beat [kick] of its bar and something softer on every beat. */
    private fun heard(firstMs: Double, kick: Int, loud: Double = 1.0) = Stretch(
        Beats(500.0, firstMs, 1.0),
        DoubleArray(8) { if ((it - kick) % 2 == 0) loud else 0.1 },
        DoubleArray(8) { if (it == kick) loud else 0.0 },
    )

    @Test
    fun stretchesPutOneAnotherRight() {
        // Bars start 1000 ms in and every 2000 ms after. The third stretch took the hats between the beats for the beat.
        settle(listOf(heard(0.0, 4), heard(0.0, 0), heard(250.0, 3), heard(0.0, 0), heard(0.0, 4)), 15_000.0).forEach {
            assertEquals(1000.0, it.firstMs.mod(2000.0), 0.01)
            assertTrue(it.strength >= STEADY)
        }
    }

    @Test
    fun beatsThatDoNotCarryOnAreNotTrusted() {
        val firsts = listOf(0.0, 90.0, 200.0, 40.0, 130.0, 20.0)
        settle(firsts.map { heard(it, 0) }, 15_000.0).forEach { assertEquals(0.0, it.strength, 0.0) }
        // As loud between the beats as on them, so either could be the beat.
        val even = Stretch(Beats(500.0, 0.0, 2.0), DoubleArray(8) { 1.0 }, DoubleArray(8))
        settle(List(6) { even }, 15_000.0).forEach { assertEquals(0.0, it.strength, 0.0) }
    }

    @Test
    fun aSongOfNoiseHasNoBeat() {
        for (seed in 1..5) {
            val random = Random(seed)
            val wave = wave(Sound(FloatArray(rate * 180) { random.nextFloat() - 0.5f }, rate, 0.0))
            assertTrue("seed $seed", wave.bars.none { it.strength >= STEADY })
        }
    }
}
