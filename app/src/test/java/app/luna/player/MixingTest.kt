package app.luna.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MixingTest {
    @Test
    fun `both covers are clean before and after a mix`() {
        val grains = Grains(1080f, 1210f, 12f, { _, _ -> 0 }, { _, _ -> 0 })
        for ((progress, old) in listOf(0f to 0f, 1f to 1f)) {
            for (i in 0..100) assertEquals(old, gone(progress, i / 100f))
            grains.place(progress, 1f)
            assertEquals(0, grains.count)
        }
        grains.place(0.5f, 1f)
        val all = grains.count
        assertTrue("$all grains", all in 2_000..8_000)
        grains.place(0.5f, 0.5f)
        assertTrue(grains.count < all * 0.6f)
    }

    @Test
    fun `a phone draws as many grains as it can keep up with`() {
        fun share(vararg milliseconds: Long): Float {
            val pace = Pace()
            var now = 9_000_000_000
            milliseconds.forEach { now += it * 1_000_000; pace.frame(now) }
            return pace.share
        }
        assertEquals(0.35f, Pace().share)
        assertEquals(1f, share(*LongArray(150) { 16 }))
        assertEquals(1f, share(*LongArray(150) { if (it == 40) 200 else 16 }))
        assertEquals(0f, share(*LongArray(150) { 40 }))
    }

    @Test
    fun `the grains glide although the player reports in steps`() {
        val glide = Glide(6000f)
        val frame = 1f / 60
        var last = glide.frame(1_000_000_000, 0f)
        for (n in 1..300) {
            val heard = (n * frame * 1000).toInt()
            val now = glide.frame(1_000_000_000 + (n * frame * 1e9).toLong(), (heard + 90) / 250 * 250 / 6000f) // up to 250 ms old
            val step = (now - last) * 6000
            assertTrue("frame $n moved $step ms", step in 2f..32f)
            assertEquals(heard.toFloat(), now * 6000, 200f)
            last = now
        }
        assertEquals(0.1f, glide.frame(6_016_000_000, 0.1f)) // a jump
        var still = 0f
        for (n in 1..60) still = glide.frame(6_016_000_000 + n * 16_000_000L, 0.1f)
        assertEquals(still, glide.frame(6_016_000_000 + 61 * 16_000_000L, 0.1f)) // the sound stopped
    }
}
