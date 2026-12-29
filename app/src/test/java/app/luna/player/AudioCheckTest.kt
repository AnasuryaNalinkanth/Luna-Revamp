package app.luna.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

/** Every fault is put into a change of songs that is fine without it, and has to be found where it was put. */
class AudioCheckTest {
    private val rate = 48000
    private val songs = Song("a", "Old", "A") to Song("b", "New", "B")
    private val mix = CustomMix(60_000.0, 5_000.0, 500.0, 1f, 2, CustomMix.Volume.FADE)

    private fun tone(hz: Double, seconds: Double, loud: Double) = ShortArray((seconds * rate).toInt() * 2) { (sin(2 * PI * hz * (it / 2) / rate) * loud * 32767).toInt().toShort() }

    /** The clip starts 3 s in and the mix 6 s in, lasting 4 s. The main player comes back at 11 s. */
    private fun change(late: Int = 0, back: Int = 0, silentFrom: Int = 0, silentMs: Int = 0) = Change(0, songs.first, songs.second, mix, (0..14_000 step 10).map { ms ->
        val clip = ms - 3000 + late
        val new = ms >= 6100
        val swapped = ((ms - 4000) / 40f).coerceIn(0f, 1f)
        val returned = ((ms - 11_000) / 40f).coerceIn(0f, 1f)
        val quiet = ms in silentFrom until silentFrom + silentMs
        Moment(
            // Positions come in whole milliseconds that wobble a little.
            1234 + ms, new, if (new) 5000 + (ms - 6000) + late + back + ms / 10 % 3 else 54_000 + ms, if (ms < 5000) 1 - swapped else returned,
            if (ms < 3000 || returned == 1f) -1 else if (quiet) silentFrom - 3000 else clip, if (quiet) 1f else swapped - returned,
        )
    })

    private fun check(change: Change, clip: ShortArray = tone(440.0, 11.0, 0.5)): List<Finding> {
        val song = tone(440.0, 14.2, 0.5)
        val pieces = pieces(change)
        val sounds = mapOf(Piece.Source.OLD to Placed(Stereo(song, rate), 54_000.0), Piece.Source.MIX to Placed(Stereo(clip, rate), 0.0), Piece.Source.NEW to Placed(Stereo(song, rate), 5_000.0))
        return joins(change) + faults(change, pieces, heard(change, pieces, sounds, rate), rate, sounds)
    }

    private fun List<Finding>.only(kind: Finding.Kind): Finding {
        assertEquals(map { "${it.kind} ${it.ms} ${it.about}" }.toString(), listOf(kind), map { it.kind })
        return single()
    }

    @Test
    fun aGoodChangeHasNothingToFind() = assertEquals(emptyList<String>(), check(change()).map { "${it.kind} ${it.ms} ${it.about}" })

    @Test
    fun soundPlayedTwiceOrLeftOutIsFound() {
        val twice = check(change(late = -120)).only(Finding.Kind.REPEAT)
        assertEquals(120.0, twice.lengthMs, 3.0)
        assertEquals(4000.0, twice.ms, 50.0)
        val missing = check(change(back = 80)).only(Finding.Kind.SKIP)
        assertEquals(80.0, missing.lengthMs, 3.0)
        assertEquals(11_000.0, missing.ms, 50.0)
    }

    @Test
    fun aPlayerThatStandsStillIsSilence() {
        val found = check(change(silentFrom = 7000, silentMs = 300)).filter { it.kind == Finding.Kind.SILENCE }
        assertEquals(1, found.size)
        assertTrue(found[0].sure)
        assertEquals(7000.0, found[0].ms, 40.0)
        assertEquals(300.0, found[0].lengthMs, 60.0)
    }

    @Test
    fun silenceInTheSongItselfIsNotBlamedOnThePlayers() {
        val clip = tone(440.0, 11.0, 0.5)
        clip.fill(0, 5 * rate * 2, (5.3 * rate).toInt() * 2)
        val found = check(change(), clip).only(Finding.Kind.SILENCE)
        assertTrue(!found.sure)
        assertEquals(8000.0, found.ms, 15.0)
    }

    @Test
    fun aClickIsFoundAndADrumIsNot() {
        val clip = tone(440.0, 11.0, 0.3)
        for (i in 5 * rate until 5 * rate + 30) for (side in 0..1) clip[i * 2 + side] = (clip[i * 2 + side] + 6000).toShort()
        assertEquals(8000.0, check(change(), clip).only(Finding.Kind.CLICK).ms, 2.0)
        val drum = tone(440.0, 11.0, 0.3)
        val noise = java.util.Random(1)
        for (i in 0 until rate / 10) for (side in 0..1) drum[(5 * rate + i) * 2 + side] = (drum[(5 * rate + i) * 2 + side] + noise.nextGaussian() * 5000 * Math.exp(-i / 1000.0)).toInt().toShort()
        assertEquals(emptyList<Finding>(), check(change(), drum))
    }

    @Test
    fun twoSongsOverTheLimitAreFound() {
        // An ordinary crossfade: the helper plays the end of the old song while the main player is on the new one.
        val fade = Change(0, songs.first, songs.second, null, (0..10_000 step 10).map { ms ->
            val progress = (ms - 3000) / 4000f
            Moment(ms, ms >= 3000, if (ms < 3000) 50_000 + ms else ms - 3000, if (ms < 3000) 0f else fadeIn(progress), if (ms < 7000) 50_000 + ms else -1, if (ms < 3000) 1f else fadeOut(progress))
        })
        val pieces = pieces(fade)
        fun check(loud: Double) = tone(440.0, 11.0, loud).let { Placed(Stereo(it, rate), 50_000.0) to Placed(Stereo(it, rate), 0.0) }
            .let { (old, new) -> faults(fade, pieces, heard(fade, pieces, mapOf(Piece.Source.OLD to old, Piece.Source.NEW to new), rate), rate, mapOf(Piece.Source.OLD to old, Piece.Source.NEW to new)) }
        assertEquals(5000.0, check(0.95).only(Finding.Kind.TOO_LOUD).run { ms + lengthMs / 2 }, 300.0)
        assertEquals(emptyList<Finding>(), check(0.5))
    }

    @Test
    fun aSuddenDropInLoudnessIsFound() {
        val clip = tone(440.0, 11.0, 0.5)
        for (i in 5 * rate * 2 until clip.size) clip[i] = (clip[i] / 5).toShort()
        val found = check(change(), clip).filter { it.kind == Finding.Kind.JUMP }
        assertEquals(8000.0, found.first().ms, 100.0)
        assertTrue(found.first().about, "14 dB quieter" in found.first().about)
    }

    @Test
    fun beatsThatLandApartAreMeasured() {
        fun drums(lateMs: Double) = ShortArray(16 * rate * 2) {
            val ms = (it / 2) * 1000.0 / rate - lateMs
            val into = ms.mod(500.0)
            (sin(2 * PI * 80 * into / 1000) * Math.exp(-into / 60) * 20000 + sin(2 * PI * 3000 * into / 1000) * Math.exp(-into / 10) * 6000).toInt().toShort()
        }
        for (late in listOf(0.0, 12.0, 36.0, 60.0, 130.0, -90.0)) assertEquals(late, apart(drums(200.0), drums(200.0 + late), rate, 500.0)!!, 8.0)
        assertNull(apart(tone(440.0, 16.0, 0.5), tone(300.0, 16.0, 0.5), rate, 500.0))
    }

    @Test
    fun momentsNobodyNotedAreNotSilence() {
        val whole = change()
        // The player's own clock is a little behind after such a moment.
        val moments = whole.moments.filterNot { it.ms - 1234 in 7000..7900 }.map { if (it.ms - 1234 > 7900 && it.helper >= 0) Moment(it.ms, it.new, it.main, it.mainVolume, it.helper - 40, it.helperVolume) else it }
        val found = check(Change(0, whole.old, whole.new, whole.mix, moments))
        assertEquals(emptyList<Finding.Kind>(), found.map { it.kind }.filter { it == Finding.Kind.SILENCE })
    }
}
