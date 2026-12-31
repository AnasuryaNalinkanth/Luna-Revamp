package app.luna.player

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.random.Random

/** Luna's night: the darkest purple, moonlight white, and one calm purple that only the play button has. */
object Night {
    val purple = Color(0xFF5B4A94)

    /** [purple], light enough to show without anything on it, such as in a bar or a sound wave. */
    val dawn = Color(0xFF8170B7)
    val deepPurple = Color(0xFF33245A)

    /** The purple, light enough to read as text and thin icons on the sky and on [dusk]. */
    val lilac = Color(0xFFB9A8EC)

    /** Where the sky begins at the top of Home. */
    val dusk = Color(0xFF1B1433)
    val moon = Color(0xFFF7F2FF)
    val quiet = Color(0xFFB0A6C8)

    /** Behind everything. The window has the same colour in colors.xml, so launching doesn't flash. */
    val sky = Color(0xFF0B0616)
    val card = Color(0xFF151022)
    val raised = Color(0xFF1F1832)
    val warning = Color(0xFFFFB4A9)
}

/** Every gap and padding in Luna. SPACING.md says which one goes where, and SpacingTest checks that screens use them. */
object Space {
    /** Between lines of text that belong together. */
    val tiny = 4.dp
    /** Between small things of the same kind. Also above and below a row in a list. */
    val small = 8.dp
    /** Between a picture and its text, between cards, and inside a card. */
    val medium = 12.dp
    /** Between different parts of one block. */
    val large = 16.dp
    /** From the side of the screen to anything on it. */
    val edge = 20.dp
    /** Between blocks. */
    val wide = 24.dp
    /** Above the title of a new section. */
    val section = 32.dp
}

/** How round things are, by size. Something inside a card is rounder by the card's padding less: 20 - 12 = 8. */
object Corner {
    val small = 8.dp
    val medium = 12.dp
    val large = 20.dp
}

// Each file holds every weight, so the weight has to be asked for by name.
@OptIn(ExperimentalTextApi::class)
private fun family(file: Int) = FontFamily(
    listOf(FontWeight.Normal, FontWeight.Medium, FontWeight.SemiBold, FontWeight.Bold).map {
        Font(file, it, variationSettings = FontVariation.Settings(FontVariation.weight(it.weight)))
    },
)

private val display = family(R.font.funnel_display)
private val text = family(R.font.funnel_sans)

@Composable
fun LunaTheme(content: @Composable () -> Unit) = MaterialTheme(
    colorScheme = darkColorScheme(
        primary = Night.lilac, onPrimary = Night.sky, primaryContainer = Night.deepPurple, onPrimaryContainer = Night.moon,
        secondaryContainer = Night.deepPurple, onSecondaryContainer = Night.moon,
        background = Night.sky, onBackground = Night.moon, surface = Night.sky, onSurface = Night.moon,
        surfaceVariant = Night.raised, onSurfaceVariant = Night.quiet, error = Night.warning,
        surfaceContainerLow = Night.card, surfaceContainer = Night.card, surfaceContainerHigh = Night.raised, surfaceContainerHighest = Night.raised,
        outline = Color(0xFF5D5375), outlineVariant = Color(0xFF2C2440),
    ),
    shapes = Shapes(small = RoundedCornerShape(Corner.small), medium = RoundedCornerShape(Corner.medium), large = RoundedCornerShape(Corner.large)),
    typography = Typography().run {
        copy(
            headlineLarge = TextStyle(fontFamily = display, fontSize = 32.sp, lineHeight = 38.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.7).sp),
            headlineSmall = TextStyle(fontFamily = display, fontSize = 26.sp, lineHeight = 32.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.4).sp),
            titleLarge = TextStyle(fontFamily = display, fontSize = 21.sp, lineHeight = 26.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.2).sp),
            titleMedium = titleMedium.copy(fontFamily = text, fontWeight = FontWeight.SemiBold),
            bodyLarge = TextStyle(fontFamily = text, fontSize = 16.sp, lineHeight = 21.sp, fontWeight = FontWeight.SemiBold),
            bodyMedium = TextStyle(fontFamily = text, fontSize = 15.sp, lineHeight = 20.sp),
            bodySmall = TextStyle(fontFamily = text, fontSize = 14.sp, lineHeight = 18.sp),
            labelLarge = TextStyle(fontFamily = text, fontSize = 15.sp, lineHeight = 19.sp, fontWeight = FontWeight.SemiBold),
            labelMedium = labelMedium.copy(fontFamily = text),
            labelSmall = labelSmall.copy(fontFamily = text),
        )
    },
    content = content,
)

/** The top of Home: a quiet dusk with a few still stars, gone before the first covers so that every page ends in the same colour. */
@Composable
fun NightSky(modifier: Modifier = Modifier) {
    val stars = remember { Random(7).run { List(26) { Triple(nextFloat(), nextFloat(), nextFloat()) } } }
    Canvas(modifier.fillMaxWidth()) {
        drawRect(Brush.verticalGradient(listOf(Night.dusk.copy(alpha = 0.85f).compositeOver(Night.sky), Night.sky)))
        stars.forEach { (x, y, glow) ->
            drawCircle(Night.moon, (0.6f + glow).dp.toPx(), Offset(x * size.width, y * size.height), alpha = (0.15f + glow * 0.5f) * (1 - y))
        }
    }
}
