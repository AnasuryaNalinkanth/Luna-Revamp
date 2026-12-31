package app.luna.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sin

class CustomMixTest {
    private fun song(bpm: Double, first: Double = 250.0, seconds: Int = 200, strength: Double = 3.0): Wave {
        val period = 60_000 / bpm
        val bars = List(seconds / 5 + 1) { i -> Beats(period, first + Math.ceil(i * 5000 / period / 4) * 4 * period, strength) }
        return Wave(seconds * 1000L, 700.0, seconds * 1000.0 - 2000, ByteArray(0), ByteArray(0), ByteArray(0), bars)
    }

    private fun off(ms: Double, first: Double, every: Double) = (ms - first).mod(every).let { minOf(it, every - it) }

    @Test
    fun startsWithTheLastBarsOverTheFirst() {
        val mix = CustomMix.first(song(120.0), song(125.0))!!
        assertEquals(8, mix.bars)
        assertEquals(125.0 / 120, mix.speed.toDouble(), 0.001)
        assertEquals(480.0, mix.beatMs, 0.001)
        assertEquals(0.0, off(mix.outMs, 250.0, 2000.0), 0.01)
        assertEquals(0.0, off(mix.inMs, 250.0, 1920.0), 0.01)
        assertTrue(mix.outMs + mix.lengthMs * mix.speed <= 198_000)
        assertNull(CustomMix.first(song(120.0, seconds = 8), song(120.0)))
    }

    @Test
    fun anywhereYouDragLandsOnABeatInsideTheSongs() {
        val (old, new) = song(120.0) to song(125.0)
        for (bars in CustomMix.LENGTHS) for (out in listOf(-5e5, 0.0, 100_111.0, 5e5)) for (into in listOf(-5e5, 33_333.0, 5e5)) {
            val mix = CustomMix(out, into, 480.0, 1f, bars).fitted(old, new)
            assertEquals(0.0, off(mix.outMs, 250.0, 500.0), 0.01)
            assertEquals(0.0, off(mix.inMs, 250.0, 480.0), 0.01)
            assertTrue("$mix", mix.outMs >= AROUND_MS && mix.outMs + mix.lengthMs * mix.speed <= 200_000)
            assertTrue("$mix", mix.inMs >= -mix.lengthMs / 2 && mix.inMs + mix.lengthMs + AROUND_MS <= 200_000)
        }
    }

    @Test
    fun aBeatEarlierIsNeverLater() {
        val (old, new) = song(120.0) to song(120.0)
        val first = CustomMix(0.0, 0.0, 500.0, 1f).fitted(old, new, 0 to 0)
        assertNull("no room", first.movedByBeats(old, new, true, -4))
        var mix = first
        while (true) {
            val moved = mix.movedByBeats(old, new, true, -1) ?: break
            assertEquals(mix.outMs - 500, moved.outMs, 0.01)
            mix = moved
        }
        assertTrue("${mix.outMs}", mix.outMs - 500 < AROUND_MS)
        assertEquals(mix.outMs + 500, mix.movedByBeats(old, new, true, 1)!!.outMs, 0.01)
    }

    @Test
    fun saysWhenSongsDoNotSuit() {
        fun warning(old: Wave, new: Wave) = CustomMix.first(old, new)!!.warning(old, new)
        assertNull(warning(song(120.0), song(122.0)))
        assertNull(warning(song(85.0), song(170.0)))
        assertTrue(warning(song(120.0), song(130.0))!!.contains("8% faster"))
        assertTrue(warning(song(100.0), song(130.0))!!.contains("too far apart"))
        assertTrue(warning(song(100.0), song(100.0, strength = 0.0))!!.contains("isn't sure"))
    }

    @Test
    fun aSavedMixReadsBackTheSame() {
        val mix = CustomMix.first(song(120.0), song(125.0))!!.with(CustomMix.Preset.MELT)
        val handover = Handover(Handover.Style.CUSTOM, 6, mix)
        assertEquals(handover, lunaJson.decodeFromString<Handover>(lunaJson.encodeToString(handover)))
        assertEquals(CustomMix.Preset.MELT, mix.preset)
        assertNull(mix.copy(treble = CustomMix.Swap.HALFWAY).preset)
    }

    @Test
    fun anOlderMixKeepsItsBassAndTreble() {
        fun read(eq: String) = lunaJson.decodeFromString<CustomMix>(splitEq("""{"outMs":1.0,"inMs":2.0,"beatMs":500.0,"speed":1.0,"eq":"$eq","filter":"SWEEP"}""")).run { assertEquals(CustomMix.Filter.SWEEP, filter); bass to treble }
        val (none, halfway) = CustomMix.Swap.NONE to CustomMix.Swap.HALFWAY
        assertEquals(CustomMix.Swap.EARLY to none, read("BASS_START"))
        assertEquals(halfway to none, read("BASS_CENTRE"))
        assertEquals(CustomMix.Swap.LATE to none, read("BASS_END"))
        assertEquals(CustomMix.Swap.SLOW to none, read("BASS_SLOW"))
        assertEquals(none to halfway, read("TREBLE"))
        assertEquals(halfway to halfway, read("ALL"))
        assertEquals(none to none, read("NONE"))
    }

    @Test
    fun hearsTempoAndBarsOfAWholeSong() {
        val rate = 12000
        val notes = listOf(220.0, 277.0, 330.0, 196.0)
        // Drums at 100 BPM, with a new chord and a louder kick every four beats, the first on the second beat.
        val sound = FloatArray(rate * 80) {
            val beat = it * 100.0 / 60 / rate
            val into = (beat % 1) * 60 / 100 * rate
            val chord = notes[(((beat - 1) / 4).coerceAtLeast(0.0)).toInt() % 4]
            ((if (beat.toInt() % 4 == 1) 0.6 else 0.1) * exp(-into / 400) * sin(2 * PI * 60 * into / rate) + 0.15 * sin(2 * PI * chord * it / rate)).toFloat()
        }
        val wave = wave(Sound(sound, rate, 0.0))
        for (ms in 0..80_000 step 5000) {
            val beats = wave.beatsAt(ms.toDouble())
            assertEquals(100.0, beats.bpm, 0.4)
            val bar = beats.onBar(ms.toDouble(), 0, 0.0, 80_000.0)
            assertTrue("bar at $bar", off(bar, 600.0, 2400.0) < 30)
        }
        assertTrue(abs(wave.bass.size - 80 * 40) <= 1 && wave.bass.max() == 100.toByte())
    }

    @Test
    fun partsOfASongJoinWhereTheyStarted() {
        val sound = joined(listOf(Sound(floatArrayOf(1f, 2f, 3f), 1000, 0.0), Sound(floatArrayOf(3f, 4f, 5f, 6f), 1000, 2.0)), 5)
        assertEquals(listOf(1f, 2f, 3f, 4f, 5f), sound.samples.toList())
    }

    @Test
    fun aDraggedSongLocksOntoABar() {
        val (old, new) = song(120.0) to song(125.0)
        val start = CustomMix.first(old, new)!!
        for (pull in -40_000..40_000 step 777) {
            val mix = start.copy(outMs = start.outMs + pull, inMs = start.inMs + pull).fitted(old, new, 0 to 0)
            assertEquals(0.0, off(mix.outMs, 250.0, 2000.0), 0.01)
            assertEquals(0.0, off(mix.inMs, 250.0, 1920.0), 0.01)
        }
    }

    @Test
    fun songsThatNeverOverlapMeetOnABar() {
        val (old, new) = song(100.0) to song(125.0)
        for (preset in listOf(CustomMix.Preset.ECHO, CustomMix.Preset.SLAM)) for (bars in CustomMix.LENGTHS) {
            val before = CustomMix.first(old, new)!!
            val mix = before.with(preset).copy(bars = bars, inMs = 5000.0).fitted(old, new, before.beats(old, new))
            assertEquals(0.0, off(mix.outMs + mix.entryMs, 250.0, 2400.0), 0.01)
            assertEquals(0.0, off(mix.inMs + mix.entryMs, 250.0, 1920.0), 0.01)
            assertNull(mix.warning(old, new))
        }
        val auto = autoMix(old, new)!!
        assertEquals(auto.inMs, auto.fitted(old, new).inMs, 0.01)
    }

    @Test
    fun aSongMovedByABeatStaysThatWay() {
        val (old, new) = song(120.0) to song(125.0)
        val moved = CustomMix.first(old, new)!!.run { copy(outMs = outMs - 500) }.fitted(old, new)
        for (bars in CustomMix.LENGTHS) assertEquals(1500.0, (moved.copy(bars = bars).fitted(old, new).outMs - 250).mod(2000.0), 0.01)
    }

    @Test
    fun aMixSavedWithLateBeatsMovesOntoThem() {
        // Heard 103 and 28 ms too early, and the bars of the old song guessed a beat differently.
        val (old, new) = song(120.0) to song(125.0)
        val (oldNow, newNow) = song(120.0, 250.0 + 103 + 500) to song(125.0, 250.0 + 28)
        val nudged = CustomMix.first(old, new)!!.with(CustomMix.Preset.MELT).copy(bars = 4).run { copy(outMs = outMs - 20_500, inMs = inMs + 480) }.fitted(old, new)
        val mix = nudged.aligned(oldNow, newNow)
        assertEquals(nudged.outMs + 103, mix.outMs, 0.01)
        assertEquals(nudged.inMs + 28, mix.inMs, 0.01)
        assertEquals(nudged, mix.copy(outMs = nudged.outMs, inMs = nudged.inMs))
        assertEquals(mix, mix.aligned(oldNow, newNow))
    }

    @Test
    fun aMixIsLeftAloneWhenItsNewPlaceWouldBeAGuess() {
        val (old, new) = song(120.0) to song(125.0)
        val mix = CustomMix.first(old, new)!!
        assertEquals(mix, mix.aligned(song(120.0, 350.0, strength = 0.0), new)) // no beat to trust
        assertEquals(mix, mix.aligned(old, song(125.0, 350.0, strength = 0.0)))
        assertEquals(mix, mix.aligned(song(120.0, 450.0), new)) // too far to be the old fault
        assertEquals(mix, mix.aligned(song(116.0, 250.0), new)) // another tempo
    }

    @Test
    fun aSavedMixIsMovedOnlyOnce() {
        val (from, to) = Song("a", "A", "") to Song("b", "B", "")
        val (old, new) = song(120.0) to song(125.0)
        val custom = CustomMix.first(old, new)!!
        // As it was saved before: no word of having been aligned, and another pair beside it.
        val other = Handover(Handover.Style.FADE, 9)
        val json = lunaJson.encodeToString(PlaylistMix(true).with(from, to, Handover(Handover.Style.FADE, 6, custom)).with(to, from, other))
        assertTrue("aligned" !in json)
        val once = lunaJson.decodeFromString<PlaylistMix>(json).aligned(from, to, song(120.0, 300.0) to new)
        assertEquals(custom.outMs + 50, once.between(from, to).custom!!.outMs, 0.01)
        assertEquals(Handover.Style.FADE, once.between(from, to).style)
        assertEquals(other, once.between(to, from))
        val saved = lunaJson.decodeFromString<PlaylistMix>(lunaJson.encodeToString(once))
        assertEquals(once, saved.aligned(from, to, song(120.0, 350.0) to new))
        assertEquals(once, once.aligned(to, from, new to old)) // nothing made by hand there
    }

    @Test
    fun theClipLeavesTimeToLineUpTheNewSong() {
        // An echo cut at 100 BPM: the new song starts halfway through 4.8 seconds.
        val cut = CustomMix(100_000.0, -2400.0, 600.0, 1f, 2).with(CustomMix.Preset.ECHO)
        assertEquals(94_000.0, cut.startsMs, 0.01)
        assertEquals("from when the new song starts to the end of the clip", 12_000.0, cut.lengthMs + cut.inMs + cut.tailMs, 0.01)
        assertEquals("a long mix has time enough", AROUND_MS, cut.copy(inMs = 0.0, bars = 8).tailMs, 0.01)
    }
}
