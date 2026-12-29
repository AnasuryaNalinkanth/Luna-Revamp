package app.luna.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt

class RenderTest {
    private val rate = 48000
    private val around = rate * 3

    /** Both sides the same: a short click every [everyMs], the first at 0. */
    private fun clicks(everyMs: Double, seconds: Double) = ShortArray((seconds * rate).toInt() * 2) {
        val ms = (it / 2) * 1000.0 / rate
        val into = ms % everyMs
        if (into < 4) (sin(2 * PI * 1000 * into / 1000) * 20000).toInt().toShort() else 0
    }

    private fun tone(hz: Double, seconds: Double, loud: Double) = ShortArray((seconds * rate).toInt() * 2) { (sin(2 * PI * hz * (it / 2) / rate) * loud * 32767).toInt().toShort() }

    private fun level(sound: ShortArray, fromSecond: Double, seconds: Double): Double {
        val part = sound.copyOfRange((fromSecond * rate).toInt() * 2, ((fromSecond + seconds) * rate).toInt() * 2)
        return sqrt(part.sumOf { (it / 32768.0) * (it / 32768.0) } / part.size)
    }

    private fun starts(sound: ShortArray): List<Double> {
        val found = mutableListOf<Double>()
        for (i in sound.indices step 2) if (abs(sound[i].toInt()) > 3000 && (found.isEmpty() || i * 500.0 / rate - found.last() > 100)) found += i * 500.0 / rate
        return found
    }

    @Test
    fun aStretchedSongLandsOnTheOthersBeat() {
        val found = starts(stretch(Stereo(clicks(600.0, 19.2), rate), 600f / 560, rate))
        assertTrue("${found.size} clicks", found.size in 31..33)
        val off = found.mapIndexed { i, at -> abs(at - i * 560) }
        println("worst click ${off.max()} ms off")
        assertTrue("$off", off.max() < 12)
    }

    @Test
    fun onlyOneSongIsHeardOutsideTheMix() {
        val old = tone(1000.0, 11.0, 0.2)
        val new = ShortArray(11 * rate * 2)
        for (volume in CustomMix.Volume.entries) for (swap in CustomMix.Swap.entries) {
            val sound = render(old, new, around, rate, CustomMix(0.0, 0.0, 500.0, 1f, 4, volume, swap, swap, CustomMix.Filter.SWEEP))
            assertEquals(14 * rate * 2, sound.size)
            assertEquals("$volume before", 0.1414, level(sound, 1.0, 1.0), 0.002)
            assertEquals("$volume after", 0.0, level(sound, 11.1, 1.0), 0.0001)
        }
        for (filter in CustomMix.Filter.entries) {
            val sound = render(ShortArray(old.size), tone(1000.0, 11.0, 0.2), around, rate, CustomMix(0.0, 0.0, 500.0, 1f, 4, CustomMix.Volume.FADE, CustomMix.Swap.HALFWAY, CustomMix.Swap.HALFWAY, filter))
            assertEquals("$filter before", 0.0, level(sound, 0.0, 2.9), 0.0001)
            assertEquals("$filter after", 0.1414, level(sound, 11.2, 1.0), 0.002)
        }
    }

    @Test
    fun theBassSwapsHalfway() {
        val both = CustomMix(0.0, 0.0, 500.0, 1f, 4, CustomMix.Volume.OVERLAP, CustomMix.Swap.HALFWAY)
        val oldBass = render(tone(50.0, 11.0, 0.3), ShortArray(11 * rate * 2), around, rate, both)
        val newBass = render(ShortArray(11 * rate * 2), tone(50.0, 11.0, 0.3), around, rate, both)
        assertTrue(level(oldBass, 5.0, 1.0) > 0.2 && level(oldBass, 8.0, 1.0) < 0.02)
        assertTrue(level(newBass, 5.0, 1.0) < 0.02 && level(newBass, 8.0, 1.0) > 0.2)
    }

    @Test
    fun twoLoudSongsDoNotDistort() {
        val sound = render(tone(300.0, 11.0, 0.95), tone(300.0, 11.0, 0.95), around, rate, CustomMix(0.0, 0.0, 500.0, 1f, 4, CustomMix.Volume.OVERLAP))
        assertTrue(sound.maxOf { abs(it.toInt()) } <= 32600)
        assertEquals(0.95 / sqrt(2.0), level(sound, 1.0, 1.0), 0.01)
    }

    @Test
    fun theTempoEasesInAndTheMixStaysOnTheBeat() {
        // The old song beats every 600 ms and has to reach 560 ms.
        val mix = CustomMix(12_000.0, 0.0, 560.0, 600f / 560, 4)
        assertEquals(8, mix.rampSpeeds.size)
        assertTrue(mix.rampSpeeds.zipWithNext().all { (a, b) -> b > a } && mix.rampSpeeds.last() < mix.speed)
        val from = mix.startsMs - JOIN_MS
        val whole = clicks(600.0, 30.0)
        val sound = Stereo(whole.copyOfRange((from * rate / 1000).toInt() * 2, whole.size), rate)
        val out = paced(sound, mix, rate)
        assertEquals((mix.leadMs + mix.lengthMs) * rate / 1000, out.size / 2.0, 1.0)
        val beats = starts(out).filter { it > mix.leadMs - 100 }
        assertTrue("${beats.size}", beats.size in 15..17)
        beats.forEachIndexed { i, at -> assertEquals(mix.leadMs + i * 560, at, 14.0) }
        assertTrue(CustomMix(12_000.0, 0.0, 560.0, 1f).rampSpeeds.isEmpty())
    }

    @Test
    fun theTempoEasesWithoutClicks() {
        val bends = listOf(0.94f, 1.02f, 1.06f).associateWith { speed ->
            val mix = CustomMix(12_000.0, 0.0, 500.0, speed, 4)
            val out = paced(Stereo(tone(220.0, 30.0, 0.5), rate), mix, rate)
            // A clean tone curves by 14 at most from one sample to the next. A click is a sharp corner.
            (2 until out.size / 2).maxOf { abs(out[it * 2] - 2 * out[it * 2 - 2] + out[it * 2 - 4]) }
        }
        assertTrue("$bends", bends.values.all { it < 100 })
    }

    @Test
    fun theLastBeatEchoesAwayOnTheBeat() {
        val mix = CustomMix(0.0, 0.0, 500.0, 1f, 2).with(CustomMix.Preset.ECHO)
        val sound = render(clicks(500.0, 7.0), ShortArray(7 * rate * 2), around, rate, mix)
        val echoes = starts(ShortArray(sound.size) { (sound[it] * 6).coerceIn(-32768, 32767).toShort() }).filter { it > 4_900 }
        assertEquals(listOf(5000.0, 5500.0, 6000.0), echoes.take(3).map { Math.round(it / 100) * 100.0 })
        val loud = (0..3).map { level(sound, 5.0 + it / 2.0, 0.1) }
        assertTrue("$loud", loud.zipWithNext().all { (a, b) -> b < a * 0.7 } && loud[0] > 0.02)
        assertEquals(0.0, level(sound, 7.0, 1.0), 0.0001)
    }
}
