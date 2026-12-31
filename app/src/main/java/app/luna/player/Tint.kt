package app.luna.player

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.colorspace.ColorSpaces
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.size.Scale
import coil3.toBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/** The colours of a screen that belongs to one cover. */
@Immutable
data class Tint(val sky: Color, val raised: Color, val accent: Color, val quiet: Color, val moon: Color, val bar: Color = accent)

val nightTint = Tint(Night.sky, Night.raised, Night.purple, Night.quiet, Night.moon, Night.dawn)

private const val SLICES = 24

/**
 * Takes only the hue from a cover. How light and how strong each colour is stays fixed, so text is as readable on a
 * white or neon cover as on a dark one. Covers without colour get Luna's own.
 */
internal fun tintOf(pixels: IntArray): Tint {
    val weights = FloatArray(SLICES)
    for (pixel in pixels) {
        val lab = Color(pixel).convert(ColorSpaces.Oklab)
        val strength = hypot(lab.green, lab.blue) // Oklab's a and b
        val slice = ((atan2(lab.blue, lab.green) / (2 * PI) + 1) * SLICES).toInt() % SLICES
        if (strength > 0.03f) weights[slice] += strength
    }
    // Averaging the hues instead would turn a red and blue cover purple, a colour it doesn't have.
    val best = weights.indices.maxBy { weights[it] }
    if (weights[best] <= pixels.size * 0.005f) return nightTint
    val hue = (best + 0.5) / SLICES * 2 * PI
    fun shade(light: Float, strength: Float) =
        Color(light, (strength * cos(hue)).toFloat(), (strength * sin(hue)).toFloat(), 1f, ColorSpaces.Oklab).convert(ColorSpaces.Srgb)
    return Tint(shade(0.17f, 0.035f), shade(0.27f, 0.05f), shade(0.48f, 0.13f), shade(0.8f, 0.04f), shade(0.97f, 0.01f))
}

private suspend fun coverTint(context: Context, url: String): Tint? {
    val bitmap = coverBitmap(context, url, 60, 32) ?: return null
    return withContext(Dispatchers.Default) {
        tintOf(IntArray(bitmap.width * bitmap.height).also { bitmap.getPixels(it, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height) })
    }
}

/** A cover as a picture of about [size]. One kept [onChip] draws without copying, but its colours can't be read. */
internal suspend fun coverBitmap(context: Context, url: String, download: Int, size: Int, onChip: Boolean = false): Bitmap? {
    // The small one loads fast. Offline there is only the size kept with downloads.
    for (pixels in listOf(download, KEPT_COVER)) {
        val request = ImageRequest.Builder(context).data(coverAt(url, pixels)).size(size).scale(Scale.FILL).allowHardware(onChip).build()
        val image = (SingletonImageLoader.get(context).execute(request) as? SuccessResult)?.image ?: continue
        return withContext(Dispatchers.Default) { image.toBitmap() }
    }
    return null
}

/** The last cover's colours, so the player opens in the ones the mini player already has. Only touched on the main thread. */
private var latest: Pair<String?, Tint> = null to nightTint

/** The colours for a cover, or Luna's own if the listener chose those, fading over when it changes. Skipping on cancels the last cover's work, so it can't arrive late and win. */
@Composable
fun rememberTint(url: String?): Tint {
    val context = LocalContext.current
    val fromCover = Settings.now.collectAsStateWithLifecycle().value.coverColours
    var tint by remember { mutableStateOf(if (fromCover && latest.first == url) latest.second else nightTint) }
    LaunchedEffect(url, fromCover) {
        tint = url?.takeIf { fromCover }?.let { coverTint(context, it) } ?: nightTint
        latest = url to tint
    }
    @Composable
    fun fade(to: Color) = animateColorAsState(to, tween(500), label = "tint").value
    return Tint(fade(tint.sky), fade(tint.raised), fade(tint.accent), fade(tint.quiet), fade(tint.moon), fade(tint.bar))
}
