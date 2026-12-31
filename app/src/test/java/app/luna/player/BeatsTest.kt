package app.luna.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.pow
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
        DoubleArray(24) { if ((it - 3 * kick) % 6 == 0) loud else 0.1 },
        DoubleArray(24) { if (it == 3 * kick) loud else 0.0 },
    )

    @Test
    fun stretchesPutOneAnotherRight() {
        // Bars start 1000 ms in and every 2000 ms after. The third stretch took the hats between the beats for the beat.
        settle(listOf(heard(0.0, 4), heard(0.0, 0), heard(250.0, 3), heard(0.0, 0), heard(0.0, 4)), 15_000.0).forEach {
            assertEquals(1000.0, it.firstMs.mod(2000.0), 0.01)
            assertTrue(it.strength >= STEADY)
        }
    }

    /** Real songs as heard, one bpm/firstMs for every 15 s. Live bands, so their tempo moves. */
    private fun trusted(heard: String) = heard.split(' ').mapIndexed { i, it ->
        val (bpm, first) = it.split('/').map(String::toDouble)
        Stretch(Beats(60_000 / bpm, first - i * 15_000, 2.0), DoubleArray(24) { if (it % 6 == 0) 2.0 else 0.1 }, DoubleArray(24))
    }.let { settle(it, 15_000.0) }.mapIndexedNotNull { i, it -> i.takeIf { _ -> it.strength >= STEADY } }

    @Test
    fun aBandDoesNotHaveToKeepPerfectTime() {
        val dancingQueen = trusted(
            "100.5/857 100.4/15167 100.4/31891 100.8/46087 100.7/60365 100.5/77027 100.6/91349 101.1/105703 100.8/122301 100.6/136569 " +
                "101.0/150901 101.0/165156 100.9/181786 101.4/196084",
        )
        assertEquals((0..13).toList(), dancingQueen)
        val gimme = trusted(
            "119.1/717 118.5/15272 119.0/30504 119.1/46643 120.5/61789 120.9/76749 119.3/90658 119.1/106748 119.2/120868 119.6/136986 " +
                "119.8/151039 119.6/167056 119.6/181112 119.8/195167 119.5/212080 120.7/226243 120.7/240167 121.6/255132",
        )
        assertEquals((0..13) + (15..17), gimme)
    }

    @Test
    fun staysOnTheBeatOfABandToTheEndOfASong() {
        // About 104 BPM, moving up and down by 1% like a band without a click. The drums only start after 20 seconds.
        val times = generateSequence(300.0) { it + 577 * (1 + 0.01 * sin(it / 15_000)) }.takeWhile { it < 148_000 }.toList()
        val random = Random(3)
        val sound = FloatArray(rate * 150) { 0.02f * random.nextFloat() }
        times.forEachIndexed { beat, ms ->
            if (ms > 20_000) for (i in 0 until 1500) sound[(ms / 1000 * rate).toInt() + i] += ((if (beat % 4 == 0) 0.8 else 0.5) * exp(-i / 300.0) * sin(2 * PI * 60 * i / rate)).toFloat()
        }
        val wave = wave(Sound(sound, rate, 0.0))
        // Everywhere a mix of 16 seconds could be, up to the very end.
        for (from in 20_000..131_000 step 3000) {
            val beats = wave.beatsAt(from + 8000.0)
            val worst = times.filter { it > from && it < from + 16_000 }.maxOf { ms -> abs((ms - beats.firstMs + beats.periodMs / 2).mod(beats.periodMs) - beats.periodMs / 2) }
            assertTrue("$worst ms off in the mix from $from", worst < 40)
        }
        assertTrue("the beat carries on into the quiet start", wave.beatsAt(5000.0).strength >= STEADY)
    }

    @Test
    fun beatsThatDoNotCarryOnAreNotTrusted() {
        val firsts = listOf(0.0, 90.0, 200.0, 40.0, 130.0, 20.0)
        settle(firsts.map { heard(it, 0) }, 15_000.0).forEach { assertEquals(0.0, it.strength, 0.0) }
        // As loud between the beats as on them, so either could be the beat.
        val even = Stretch(Beats(500.0, 0.0, 2.0), DoubleArray(24) { if (it % 3 == 0) 1.0 else 0.1 }, DoubleArray(24))
        settle(List(6) { even }, 15_000.0).forEach { assertEquals(0.0, it.strength, 0.0) }
    }

    /** Drums as loud as [beat] says on each equal part of a beat, from 250 ms on. With a [snare], that plays on every other beat instead of the kick. A quiet hat is on every part. */
    private fun pattern(bpm: Double, vararg beat: Double, snare: Boolean = true): FloatArray {
        val random = java.util.Random(3)
        val sound = FloatArray(rate * 80)
        for (part in 0 until ((80 - 0.25) * bpm / 60 * beat.size).toInt()) {
            val at = ((0.25 + part * 60 / bpm / beat.size) * rate).toInt()
            val loud = beat[part % beat.size]
            for (i in 0 until minOf(3000, sound.size - at)) {
                val turn = 2 * PI * i / rate
                val drum = if (snare && part % (2 * beat.size) == beat.size) 0.4 * sin(190 * turn) + 0.35 * random.nextGaussian() else sin(65 * turn)
                sound[at + i] += (loud * exp(-i / 770.0) * drum + 0.08 * exp(-i / 165.0) * random.nextGaussian()).toFloat()
            }
        }
        return sound
    }

    /** How far these beats are from the ones of [pattern] around 40 seconds, in beats. */
    private fun Beats.off(bpm: Double) = ((firstMs + ((40_000 - firstMs) / periodMs).toInt() * periodMs - 250) * bpm / 60_000).let { abs(it - Math.rint(it)) }

    private val rolling = listOf(doubleArrayOf(0.6, 0.0, 0.6), doubleArrayOf(0.4, 0.0, 0.7)) // the drum before the beat is as loud as the one on it, or louder

    @Test
    fun rollingDrumsKeepTheirBeat() {
        for (bpm in listOf(75.0, 90.0, 100.0, 125.0, 130.0, 150.0)) for (drums in rolling) {
            val beats = wave(Sound(pattern(bpm, *drums), rate, 0.0)).beatsAt(40_000.0)
            assertTrue("$bpm ${drums.toList()} $beats", beats.strength >= STEADY && abs(beats.bpm - bpm) < 1 && beats.off(bpm) < 0.05)
        }
    }

    /** These drums heard in the whole song at once, with a model that says bars start [lateMs] after they do. */
    private fun settled(bpm: Double, sound: FloatArray, lateMs: Double?) = List(5) { findBeats(sound.copyOf(rate * 30), rate)!! }.let { heard ->
        val bar = 240_000 / bpm
        // The stretches are the same sound, so they are whole bars apart.
        settle(heard, 8 * bar) { _ -> lateMs?.let { FloatArray(3 * Hearing.BAR_FRAMES) { frame -> if (abs((frame * Hearing.BAR_FRAME_MS - 250 - it + bar / 2).mod(bar) - bar / 2) < 15) 4f else -8f } } }.first()
    }

    @Test
    fun rollingDrumsWithoutASnareNeedTheModel() {
        for (bpm in listOf(90.0, 125.0, 130.0)) for (drums in rolling) {
            val sound = pattern(bpm, *drums, snare = false)
            assertTrue("could be either at $bpm", wave(Sound(sound, rate, 0.0)).bars.none { it.strength >= STEADY })
            val beats = settled(bpm, sound, 0.0)
            assertTrue("$bpm $beats", beats.strength >= STEADY && beats.off(bpm) < 0.05)
        }
    }

    @Test
    fun straightDrumsNeverMoveByAThird() {
        val straight = listOf(doubleArrayOf(0.6, 0.3), doubleArrayOf(0.6, 0.0, 0.0, 0.5), doubleArrayOf(0.6, 0.5, 0.0, 0.0), doubleArrayOf(0.6, 0.2, 0.4, 0.2))
        for (bpm in listOf(90.0, 125.0, 140.0)) for (drums in straight) for (snare in listOf(true, false)) {
            val sound = pattern(bpm, *drums, snare = snare)
            val usual = findBeats(sound.copyOf(rate * 30), rate)!!.beats
            for (late in listOf(null, 20_000 / bpm, -20_000 / bpm)) {
                val halves = (settled(bpm, sound, late).firstMs - usual.firstMs) * 2 / usual.periodMs
                assertEquals("$bpm ${drums.toList()} $snare $late", Math.rint(halves), halves, 0.01)
            }
        }
    }

    @Test
    fun aSongOfNoiseHasNoBeat() {
        for (seed in 1..5) {
            val random = Random(seed)
            val wave = wave(Sound(FloatArray(rate * 180) { random.nextFloat() - 0.5f }, rate, 0.0))
            assertTrue("seed $seed", wave.bars.none { it.strength >= STEADY })
        }
    }

    @Test
    fun hearsWhichKeysGoTogether() {
        /** Four chords, each given by its notes counted from C. */
        fun key(vararg chords: List<Int>) = findKey(FloatArray(rate * 32) { i ->
            chords[i / (rate * 2) % chords.size].sumOf { sin(2 * PI * 261.63 * 2.0.pow(it / 12.0) * i / rate) }.toFloat() / 10
        }, rate)
        fun List<Int>.up(by: Int) = map { it + by }
        val (major, minor) = listOf(0, 4, 7) to listOf(0, 3, 7)
        val c = key(major, major.up(5), major.up(7), major)
        assertEquals(0, c)
        assertEquals("A minor has the same notes", c, key(minor.up(-3), minor.up(2), major.up(-5), minor.up(-3)))
        assertEquals("G major is one step on", 1, key(major.up(7), major.up(0), major.up(2), major.up(7)))
        assertEquals(null, findKey(FloatArray(rate * 10), rate))
    }

    @Test
    fun aModelPicksTheFirstBeatOfTheBarOverTheKickDrum() {
        // Bars start 1000 ms in and every 2000 ms after that, on half beat 4. The kick drum is on half beat 0.
        val starts = FloatArray(3 * Hearing.BAR_FRAMES) { if (it % 100 == 50) 1f else 0f }
        val asked = mutableListOf<Int>()
        val beats = settle(List(9) { heard(0.0, 0) }, 16_000.0) { i -> starts.also { asked += i } }
        assertTrue("asks at most four times, not $asked", asked.size in 2..4)
        beats.forEachIndexed { i, it -> assertEquals(1000.0, (it.firstMs - i * 16_000).mod(2000.0), 0.01) }
        // Half a beat off the drums is never a bar, whatever the model says.
        settle(List(5) { heard(0.0, 0) }, 16_000.0) { FloatArray(3 * Hearing.BAR_FRAMES) { if (it % 100 == 12) 1f else 0f } }
            .forEach { assertEquals(0.0, it.firstMs.mod(500.0), 0.01) }
    }
}
