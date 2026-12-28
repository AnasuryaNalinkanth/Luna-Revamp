package app.luna.player

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TintTest {
    private fun contrast(a: Color, b: Color): Float {
        val (light, dark) = listOf(a.luminance(), b.luminance()).sortedDescending()
        return (light + 0.05f) / (dark + 0.05f)
    }

    private fun cover(colors: List<Color>) = IntArray(300) { colors[it % colors.size].toArgb() }

    @Test
    fun `text is readable whatever the cover's colour`() {
        for (hue in 0 until 360 step 5) for (light in listOf(0.2f, 0.5f, 0.9f)) {
            val tint = tintOf(cover(listOf(Color.hsl(hue.toFloat(), 1f, light))))
            assertTrue("moon on accent, hue $hue", contrast(tint.moon, tint.accent) >= 4.5f)
            assertTrue("quiet on sky, hue $hue", contrast(tint.quiet, tint.sky) >= 4.5f)
            assertTrue("quiet on raised, hue $hue", contrast(tint.quiet, tint.raised) >= 4.5f)
        }
    }

    @Test
    fun `covers without colour get Luna's own`() {
        assertEquals(nightTint, tintOf(cover(listOf(Color.White, Color.Black, Color.Gray))))
        assertEquals(nightTint, tintOf(intArrayOf()))
    }

    @Test
    fun `a red and blue cover is not purple`() {
        val accent = tintOf(cover(listOf(Color.Red, Color.Red, Color.Blue))).accent
        assertTrue(accent.red > accent.blue * 2)
    }
}
