package app.luna.player

import org.junit.Assert.assertTrue
import org.junit.Test

class MixingTest {
    private fun burned(progress: Float) = IntArray(BURN_SIZE * BURN_SIZE).also { burn(progress, it, ::holeAt) }.count { it ushr 24 == 255 } / (BURN_SIZE * BURN_SIZE).toFloat()

    @Test
    fun `the old cover is whole at the start and gone at the end`() {
        assertTrue(burned(0f) == 0f)
        assertTrue(burned(0.5f) in 0.25f..0.75f)
        assertTrue(burned(1f) == 1f)
    }
}
