package app.luna.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MixTest {
    private fun song(bpm: Double, strength: Double = 3.0): Wave {
        val period = 60_000 / bpm
        val bars = List(12) { i -> Beats(period, 250 + Math.ceil(i * 15_000 / period / 4) * 4 * period, strength) }
        return Wave(200_000, 700.0, 198_000.0, ByteArray(0), ByteArray(0), ByteArray(0), bars)
    }

    private fun offBar(ms: Double, bpm: Double) = (ms - 250).mod(240_000 / bpm).let { minOf(it, 240_000 / bpm - it) }

    @Test
    fun closeTemposPlayTogetherForEightBars() {
        val mix = autoMix(song(120.0), song(126.0))!!
        assertEquals(CustomMix.Preset.BLEND, mix.preset)
        assertEquals(8, mix.bars)
        assertEquals(1.05f, mix.speed, 0.001f)
        assertEquals(0.0, offBar(mix.outMs, 120.0), 0.01)
        assertEquals(0.0, offBar(mix.inMs, 126.0), 0.01)
        assertEquals(1f, autoMix(song(170.0), song(85.0))!!.speed, 0.001f)
    }

    @Test
    fun farTemposAreCutOnTheBar() {
        val mix = autoMix(song(100.0), song(125.0))!!
        assertEquals(CustomMix.Preset.SLAM, mix.preset)
        assertEquals(1f, mix.speed)
        assertEquals(0.0, offBar(mix.outMs + mix.lengthMs, 100.0), 0.01)
        assertTrue(mix.outMs + mix.lengthMs <= 198_000)
        // Nothing of the new song is lost: its first bar after the silence is the first thing heard.
        assertEquals(250 + 1920.0, mix.inMs + mix.lengthMs, 0.01)
    }

    @Test
    fun songsWithoutAClearBeatOnlyFade() = assertNull(autoMix(song(120.0), song(120.0, strength = 1.2)))

    @Test
    fun leavesOutSilence() {
        val rate = 11000
        val sound = FloatArray(rate * 20) { if (it in rate * 2 until rate * 15) 0.5f else 0f }
        assertEquals(102_000.0 to 115_000.0, loudPart(Sound(sound, rate, 100_000.0)))
    }
}
