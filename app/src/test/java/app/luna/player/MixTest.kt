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
        // The old song is sung to its end, so it stops where the singing starts in the new one, seven bars in.
        val mix = autoMix(song(120.0, sung = { true }), song(120.0, sung = { it > 14 }))!!
        assertEquals(CustomMix.Preset.ECHO, mix.preset)
        assertEquals(7.0, (mix.inMs + mix.entryMs - 250) / 2000, 0.01)
        // Nowhere to go, so the old song stops first.
        assertEquals(CustomMix.Preset.ECHO, autoMix(song(120.0, sung = { true }), song(120.0, sung = { true }))!!.preset)
    }

    @Test
    fun aLateChoiceStartsAMixThatCanStillBeReached() {
        // Both end at 198 s, and eight bars at 120 BPM take 16.
        val (old, new) = song(120.0) to song(120.0)
        assertEquals(CustomMix.Preset.BLEND, autoMix(old, new, 175_000.0)!!.preset)
        assertTrue(autoMix(old, new, 175_000.0)!!.outMs >= 175_000)
        val short = autoMix(old, new, 186_000.0)!!
        assertEquals(CustomMix.Preset.BLEND to 4, short.preset to short.bars)
        assertTrue(short.outMs >= 186_000)
        val cut = autoMix(old, new, 192_000.0)!!
        assertEquals(CustomMix.Preset.ECHO, cut.preset)
        assertTrue(cut.outMs >= 192_000)
        assertNull(autoMix(old, new, 196_000.0))
    }

    /** The bar of the new song that has taken over halfway. */
    private fun CustomMix.takesOver(bpm: Double) = (inMs + lengthMs / 2 - 250) / (240_000 / bpm)

    @Test
    fun theNewSongTakesOverWhereItsSingingStarts() {
        // Eight bars at 130 BPM are 14.8 seconds. Drums start alone, and the bigger change in loudness is at bar 2.
        val new = song(130.0, loud = { if (it < 2) 60 else 80 }, sung = { it > 15 })
        val mix = autoMix(song(136.0), new)!!
        assertEquals(CustomMix.Preset.BLEND to 4, mix.preset to mix.bars)
        assertEquals(8.0, mix.takesOver(130.0), 0.01)
    }

    @Test
    fun singingIsNeverLeftOut() {
        // A big change at bar 14, but there has been singing since bar 6.
        val new = song(120.0, loud = { if (it < 14) 35 else 90 }, bass = { if (it < 14) 0 else 90 }, sung = { it > 12.3 })
        assertTrue(autoMix(song(120.0), new)!!.run { inMs <= 14_250 })
        // The singer is there from the start.
        val sung = song(120.0, loud = { if (it < 8) 60 else 90 }, sung = { true })
        assertTrue("${autoMix(song(120.0), sung)!!.inMs}", autoMix(song(120.0), sung)!!.inMs <= 2250)
    }

    @Test
    fun aQuietBeginningIsMostlyKept() {
        // Loud enough to count as music, with a big change after 28 seconds.
        val new = song(120.0, bass = { if (it < 14) 0 else 90 }, loud = { if (it < 14) 35 else 90 })
        assertTrue(autoMix(song(120.0), new)!!.inMs <= 10_250)
    }

    @Test
    fun noMoreThanTenQuietSecondsAreLeftOut() {
        val rate = 11000
        val sound = FloatArray(rate * 120) { if (it / rate in 20 until 100) 0.5f else if (it / rate in 5 until 115) 0.02f else 0f }
        assertEquals(15_000.0 to 105_000.0, loudPart(Sound(sound, rate, 0.0)))
    }

    @Test
    fun doubtMakesTheMixShorterAndThenACut() {
        fun Wave.inKey(key: Int) = Wave(lengthMs, startMs, endMs, bass, middle, treble, bars, key, voice)
        fun bars(old: Wave, new: Wave) = autoMix(old, new)!!.let { if (it.preset == CustomMix.Preset.ECHO) 0 else it.bars }
        assertEquals(8, bars(song(120.0).inKey(1), song(120.0).inKey(3)))
        assertEquals("keys that clash", 4, bars(song(120.0).inKey(1), song(120.0).inKey(7)))
        assertEquals("a faint beat", 4, bars(song(120.0), song(120.0, strength = 1.0)))
        assertEquals("both", 0, bars(song(120.0).inKey(1), song(120.0, strength = 1.0).inKey(7)))
        assertEquals("two faint beats", 0, bars(song(120.0, strength = 1.0), song(120.0, strength = 1.0)))
    }

    @Test
    fun songsThatEndSoftlyAreLeftWhole() {
        val plain = autoPlan(song(120.0), song(120.0, strength = 0.0))
        assertTrue(plain.mix == null && !plain.whole)
        val soft = autoPlan(song(120.0, loud = { if (it < 94) 80 else 10 }, bass = { if (it < 94) 80 else 10 }), song(120.0, strength = 0.0))
        assertTrue(soft.whole)
        assertEquals("to the last sound", 198_000.0, soft.endMs, 1.0)
        assertTrue(autoPlan(song(120.0), song(120.0, strength = 0.0, loud = { if (it < 6) 10 else 80 }, bass = { if (it < 6) 10 else 80 })).whole)
        assertTrue("two voices", autoPlan(song(120.0, sung = { true }), song(120.0, strength = 0.0, sung = { true })).whole)
    }
}
