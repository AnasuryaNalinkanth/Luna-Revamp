package app.luna.player

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Luna's night: deep violet, one bright purple and moonlight white. */
object Night {
    val purple = Color(0xFF6C3CE1)
    val deepPurple = Color(0xFF3D2475)

    /** The purple, light enough to read as text and thin icons on the sky. */
    val lilac = Color(0xFFBBA3FF)
    val moon = Color(0xFFF7F2FF)
    val quiet = Color(0xFFBFAEE6)

    /** Behind everything. The window has the same colour in colors.xml, so launching doesn't flash. */
    val sky = Color(0xFF150A2B)
    val card = Color(0xFF1E1039)
    val raised = Color(0xFF2A1850)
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
        primary = Night.purple, onPrimary = Color.White, primaryContainer = Night.deepPurple, onPrimaryContainer = Night.moon,
        secondaryContainer = Night.deepPurple, onSecondaryContainer = Night.moon,
        background = Night.sky, onBackground = Night.moon, surface = Night.sky, onSurface = Night.moon,
        surfaceVariant = Night.raised, onSurfaceVariant = Night.quiet, error = Night.warning,
        surfaceContainerLow = Night.card, surfaceContainer = Night.card, surfaceContainerHigh = Night.raised, surfaceContainerHighest = Night.raised,
        outline = Color(0xFF6A5798), outlineVariant = Color(0xFF3A2762),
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
