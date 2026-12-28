package app.luna.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MixTest {
    private fun song(bpm: Double, strength: Double = 3.0) =
        Edges(700.0, 200_000.0, Beats(60_000 / bpm, 250.0, strength), Beats(60_000 / bpm, 165_100.0, strength))

    private fun fromBeat(ms: Double, period: Double) = ms.mod(period).let { minOf(it, period - it) }

    @Test
    fun startsOnABeatOfBothSongs() {
        val mix = planMix(song(120.0), song(122.0))!!
        assertEquals(0.0, fromBeat(mix.outMs - 165_100.0, 500.0), 1.0)
        assertEquals(0.0, fromBeat(mix.inMs - 250.0, 60_000 / 122.0), 1.0)
        assertEquals(122.0 / 120, mix.speed.toDouble(), 0.001)
        assertTrue(mix.inMs >= 700 && mix.outMs + mix.lengthMs * mix.speed <= 200_000)
    }

    @Test
    fun halfAndDoubleTempoFit() {
        assertEquals(1f, planMix(song(170.0), song(85.0))!!.speed, 0.001f)
        assertEquals(1f, planMix(song(85.0), song(170.0))!!.speed, 0.001f)
    }

    @Test
    fun songsThatDoNotSuitGetNoMix() {
        assertNull(planMix(song(100.0), song(120.0)))
        assertNull(planMix(song(120.0), song(120.0, strength = 1.2)))
    }

    @Test
    fun knowsWhichSongIsAhead() {
        val mix = Mix(1000, 0, 8000, 1f, 500.0)
        assertEquals(40.0, offBeat(mix, behind(mix, 2000, 1040)), 0.001)
        assertEquals(-40.0, offBeat(mix, behind(mix, 2040, 1000)), 0.001)
        assertEquals(40.0, offBeat(mix, behind(mix, 2000, 1540)), 0.001)
    }

    @Test
    fun countsMixesThatKeptTime() {
        assertEquals("2 of 3 stayed within 20 ms of the beat", summary(listOf(MixTime("a", 4), MixTime("b", 20), MixTime("c", 21))))
    }

    @Test
    fun leavesOutSilence() {
        val rate = 11000
        val sound = FloatArray(rate * 20) { if (it in rate * 2 until rate * 15) 0.5f else 0f }
        assertEquals(102_000.0 to 115_000.0, loudPart(Sound(sound, rate, 100_000.0)))
    }
}
