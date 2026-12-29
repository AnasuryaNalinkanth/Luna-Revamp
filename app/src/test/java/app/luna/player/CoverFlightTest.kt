package app.luna.player

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import org.junit.Assert.assertEquals
import org.junit.Test

class CoverFlightTest {
    private val small = Rect(Offset(30f, 700f), Size(48f, 48f))

    @Test
    fun startsAsTheSmallCoverAndEndsAsTheBigOne() {
        for (big in listOf(Rect(0f, 0f, 400f, 448f), Rect(0f, 20f, 445f, 400f))) {
            val start = step(small, big, 0f)
            assertEquals(small.center, start.center)
            assertEquals(48f, start.shown.maxDimension * start.scale, 0.01f)
            assertEquals(48f, maxOf(big.width, big.height) * start.scale, 0.01f) // the whole cover fits in it
            val end = step(small, big, 1f)
            assertEquals(1f, end.scale, 0f)
            assertEquals(big.center, end.center)
            assertEquals(big.size, end.shown)
        }
    }
}
