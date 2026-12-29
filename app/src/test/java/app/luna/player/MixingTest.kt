package app.luna.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MixingTest {
    @Test
    fun `both covers are clean before and after a mix`() {
        val grains = Grains(1080f, 1210f, 8f, { _, _ -> 0 }, { _, _ -> 0 })
        for ((progress, old) in listOf(0f to 0f, 1f to 1f)) {
            for (i in 0..100) assertEquals(old, gone(progress, i % 10 / 9f, i / 100f))
            grains.place(progress)
            assertEquals(0, grains.count)
        }
        grains.place(0.5f)
        assertTrue("${grains.count} grains", grains.count in 5_000..40_000)
    }

    @Test
    fun `only a phone that stays slow loses the grains`() {
        fun slow(vararg milliseconds: Long): Boolean {
            val pace = Pace()
            var now = 9_000_000_000
            return milliseconds.any { now += it * 1_000_000; pace.isSlow(now) }
        }
        assertFalse(slow(*LongArray(90) { 16 }))
        assertFalse(slow(*LongArray(90) { if (it == 40) 200 else 16 }))
        assertTrue(slow(*LongArray(90) { 40 }))
    }
}
