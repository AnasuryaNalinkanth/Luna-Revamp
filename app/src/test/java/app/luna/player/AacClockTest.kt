package app.luna.player

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

/** With the times Android really gave for a song from YouTube. */
class AacClockTest {
    private val clock = AacClock(1640, 22050, -74_376)
    private val frame = 1024 * 1e6 / 22050

    @Test
    fun rightTimesStay() {
        for (time in listOf(-74_376L, -27_936, 18_503, 64_943)) assertEquals(time.toDouble(), clock.real(time).toDouble(), 2.0)
        assertEquals(5000 * frame - 74_376, clock.real((5000 * frame - 74_376).toLong()).toDouble(), 2.0)
    }

    @Test
    fun timesAfterAJumpAreMovedBack() {
        for ((time, number) in listOf(49_774_126L to 1075, 109_681_609L to 2365, 169_589_092L to 3655)) {
            assertEquals(number * frame - 74_376, clock.real(time).toDouble(), 2.0)
        }
    }

    @Test
    fun aClockThatStartsAtZeroIsMovedToo() = assertEquals(10 * frame - 74_376, AacClock(1640, 22050, 0).real((10 * frame).toLong()).toDouble(), 2.0)

    @Test
    fun soundFromBeforeTheSongIsLeftOut() {
        val whole = joined(listOf(Sound(floatArrayOf(9f, 9f, 1f, 2f), 1000, -2.0), Sound(floatArrayOf(3f, 4f), 1000, 2.0)), 4)
        assertArrayEquals(floatArrayOf(1f, 2f, 3f, 4f), whole.samples, 0f)
    }
}
