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
}
