package app.luna.player

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.random.Random

/** Luna's night sky: true black, one purple and moonlight white. */
object Night {
    val purple = Color(0xFF6C3CE1)
    val deepPurple = Color(0xFF2D1B69)

    /** The purple, light enough to read as text and thin icons on black. */
    val lilac = Color(0xFFB49CFF)
    val moon = Color(0xFFF1EFF7)
    val quiet = Color(0xFFA09CAD)
    val card = Color(0xFF121016)
    val raised = Color(0xFF1D1A25)
    val warning = Color(0xFFFFB4A9)
}

@Composable
fun LunaTheme(content: @Composable () -> Unit) = MaterialTheme(
    colorScheme = darkColorScheme(
        primary = Night.purple, onPrimary = Color.White, primaryContainer = Night.deepPurple, onPrimaryContainer = Night.moon,
        secondaryContainer = Night.deepPurple, onSecondaryContainer = Night.moon,
        background = Color.Black, onBackground = Night.moon, surface = Color.Black, onSurface = Night.moon,
        surfaceVariant = Night.raised, onSurfaceVariant = Night.quiet, error = Night.warning,
        surfaceContainerLow = Night.card, surfaceContainer = Night.card, surfaceContainerHigh = Night.raised, surfaceContainerHighest = Night.raised,
        outline = Color(0xFF4A4458), outlineVariant = Color(0xFF2A2633),
    ),
    shapes = Shapes(small = RoundedCornerShape(8.dp), medium = RoundedCornerShape(12.dp), large = RoundedCornerShape(20.dp)),
    typography = Typography(
        headlineLarge = TextStyle(fontSize = 32.sp, lineHeight = 38.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.8).sp),
        headlineSmall = TextStyle(fontSize = 24.sp, lineHeight = 30.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.4).sp),
        titleLarge = TextStyle(fontSize = 20.sp, lineHeight = 26.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.2).sp),
        bodyLarge = TextStyle(fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.Medium),
        bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 19.sp),
        bodySmall = TextStyle(fontSize = 13.sp, lineHeight = 17.sp),
        labelLarge = TextStyle(fontSize = 14.sp, lineHeight = 18.sp, fontWeight = FontWeight.SemiBold),
    ),
    content = content,
)

/** The sky behind Home and the player: purple dusk fading to black, with a few still stars. */
@Composable
fun NightSky(modifier: Modifier = Modifier) {
    val stars = remember { Random(7).run { List(26) { Triple(nextFloat(), nextFloat(), nextFloat()) } } }
    Canvas(modifier.fillMaxSize()) {
        drawRect(Brush.verticalGradient(listOf(Night.deepPurple.copy(alpha = 0.85f), Color.Black)))
        stars.forEach { (x, y, glow) ->
            val fade = 1 - y // stars go out as the sky turns black
            drawCircle(Night.moon.copy(alpha = (0.15f + glow * 0.5f) * fade), (0.6f + glow).dp.toPx(), Offset(x * size.width, y * size.height))
        }
    }
}
