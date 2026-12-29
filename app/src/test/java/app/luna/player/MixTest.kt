package app.luna.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MixTest {
    /** [loud] says how loud each bar is, from 0 to 100. The first bar starts at 250 ms. */
    private fun song(bpm: Double, strength: Double = 3.0, bass: (Int) -> Int = { 80 }, loud: (Int) -> Int = { 80 }, sung: (Double) -> Boolean = { false }): Wave {
        val period = 60_000 / bpm
        val bars = List(41) { i -> Beats(period, 250 + Math.ceil(i * 5000 / period / 4) * 4 * period, strength) }
        fun part(level: (Int) -> Int) = ByteArray(8000) { if (it < 10 || it >= 7920) 0 else level(((it * 25 - 250) / (period * 4)).toInt()).toByte() }
        return Wave(200_000, 250.0, 198_000.0, part(bass), part(loud), part(loud), bars, voice = ByteArray(205) { if (sung(it * 0.975)) 50 else 0 })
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
        assertEquals(CustomMix.Preset.ECHO, mix.preset)
        assertEquals(1f, mix.speed)
        assertEquals(0.0, offBar(mix.outMs + mix.lengthMs / 2, 100.0), 0.01)
        assertTrue(mix.outMs + mix.lengthMs <= 198_000)
        assertEquals("the new song starts from its first bar", 250.0, mix.inMs + mix.lengthMs / 2, 0.01)
    }

    @Test
    fun aMixStartsWhereTheOldSongChanges() {
        // 120 BPM has two seconds a bar, so the music ends in bar 98. The drums leave at bar 86.
        val mix = autoMix(song(120.0, loud = { if (it < 86) 80 else 40 }), song(120.0))!!
        assertEquals(86.0, (mix.outMs - 250) / 2000, 0.01)
    }

    @Test
    fun theNewSongGetsLouderAsTheBassChangesOver() {
        fun atSwap(bar: Int): Double {
            val new = song(120.0, bass = { if (it < bar) 0 else 80 }, loud = { if (it < bar) 30 else 80 })
            val mix = autoMix(song(120.0), new)!!
            assertEquals(CustomMix.Preset.BLEND, mix.preset)
            return (mix.inMs + mix.lengthMs / 2 - 250) / 2000
        }
        assertEquals(2.0, atSwap(2), 0.01)
        assertEquals(8.0, atSwap(8), 0.01)
    }

    @Test
    fun withoutNewBassTheOldBassStays() =
        assertEquals(CustomMix.Preset.FADE, autoMix(song(120.0), song(120.0, bass = { if (it < 30) 0 else 80 }))!!.preset)

    @Test
    fun songsWithoutAClearBeatOnlyFade() = assertNull(autoMix(song(120.0), song(120.0, strength = 0.0)))

    @Test
    fun leavesOutSilence() {
        val rate = 11000
        val sound = FloatArray(rate * 20) { if (it in rate * 2 until rate * 15) 0.5f else 0f }
        assertEquals(102_000.0 to 115_000.0, loudPart(Sound(sound, rate, 100_000.0)))
    }

    @Test
    fun twoVoicesDontSingAtOnce() {
        val plain = autoMix(song(120.0), song(120.0))!!
        // One of them singing is fine, and moves nothing.
        assertEquals(plain, autoMix(song(120.0, sung = { true }), song(120.0)))
        // The old song is sung to its end, and the new one from 14 seconds in, so the mix has to be over by then.
        val new = song(120.0, sung = { it > 14 })
        val mix = autoMix(song(120.0, sung = { true }), new)!!
        assertEquals(CustomMix.Preset.BLEND, mix.preset)
        assertTrue("ends at ${mix.inMs + mix.lengthMs}", !new.sings(mix.inMs + mix.lengthMs / 2, mix.inMs + mix.lengthMs))
        // Nowhere to go, so the old song stops first.
        assertEquals(CustomMix.Preset.ECHO, autoMix(song(120.0, sung = { true }), song(120.0, sung = { true }))!!.preset)
    }

    @Test
    fun aLateChoiceStartsAMixThatCanStillBeReached() {
        // Both end at 198 s, and eight bars at 120 BPM take 16.
        val (old, new) = song(120.0) to song(120.0)
        assertEquals(CustomMix.Preset.BLEND, autoMix(old, new, 175_000.0)!!.preset)
        assertTrue(autoMix(old, new, 175_000.0)!!.outMs >= 175_000)
        val cut = autoMix(old, new, 186_000.0)!!
        assertEquals(CustomMix.Preset.ECHO, cut.preset)
        assertTrue(cut.outMs >= 186_000)
        assertNull(autoMix(old, new, 196_000.0))
    }
}
