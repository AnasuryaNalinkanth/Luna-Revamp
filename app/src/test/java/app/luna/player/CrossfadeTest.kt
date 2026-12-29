package app.luna.player

import org.junit.Assert.assertEquals
import org.junit.Test

class CrossfadeTest {
    @Test
    fun loudnessStaysEven() {
        for (step in -1..11) {
            val out = fadeOut(step / 10f)
            val into = fadeIn(step / 10f)
            assertEquals(1f, out * out + into * into, 0.001f)
        }
        assertEquals(0f, fadeIn(0f), 0.001f)
        assertEquals(0f, fadeOut(1f), 0.001f)
    }

    @Test
    fun aFadeEndsWhereTheMusicDoes() {
        assertEquals(198_300, musicEnd(198_300.0, 200_000))
        assertEquals(190_000, musicEnd(170_000.0, 200_000))
        assertEquals(200_000, musicEnd(200_400.0, 200_000))
    }

    @Test
    fun shortSongsGetShorterBlends() {
        assertEquals(12_000, fadeFor(12, 200_000))
        assertEquals(7_000, fadeFor(12, 21_000))
    }
}
