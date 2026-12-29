package app.luna.player

import android.animation.ValueAnimator
import android.graphics.Bitmap
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.math.PI
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/** One song going into the next. [progress] asks the player itself, so it can't run ahead of the sound. Main thread only. */
class Mixing(val from: Song, val to: Song, val progress: () -> Float) {
    companion object {
        /** Null while songs play on their own. Only [Crossfade] sets it. */
        val now = MutableStateFlow<Mixing?>(null)
    }
}

/** The mix that is on, unless the listener has already gone to another song. */
@Composable
private fun rememberMix(ui: PlayerUi): Mixing? =
    Mixing.now.collectAsStateWithLifecycle().value?.takeIf { ui.song?.id == it.from.id || ui.song?.id == it.to.id }

/** True while both songs are heard. A made mix has a stretch of only the old song before that. */
@Composable
fun isMixing(ui: PlayerUi): Boolean {
    val mix = rememberMix(ui)
    fun heard() = mix != null && mix.progress().let { it > 0 && it < 1 }
    var mixing by remember(mix) { mutableStateOf(heard()) }
    LaunchedEffect(mix) {
        while (mix != null) {
            mixing = heard()
            delay(100)
        }
    }
    return mixing
}

/** The [cover] of the current song, which slides the way you skip. While a song is mixed in, the old cover burns away over it instead. */
@Composable
fun BurningCover(ui: PlayerUi, modifier: Modifier, cover: @Composable (String?) -> Unit) {
    val mix = rememberMix(ui)?.takeIf { ValueAnimator.areAnimatorsEnabled() }
    SkipSwipe(ui, modifier, slides = mix == null) { song ->
        Box {
            cover((mix?.to ?: song)?.artwork)
            if (mix != null) Burning(mix) { cover(mix.from.artwork) }
        }
    }
}

@Composable
private fun Burning(mix: Mixing, content: @Composable () -> Unit) {
    var progress by remember(mix) { mutableFloatStateOf(mix.progress()) }
    LaunchedEffect(mix) { while (true) withFrameNanos { progress = mix.progress() } }
    val hole = remember { Bitmap.createBitmap(BURN_SIZE, BURN_SIZE, Bitmap.Config.ARGB_8888) }
    val embers = remember { Bitmap.createBitmap(BURN_SIZE, BURN_SIZE, Bitmap.Config.ARGB_8888) }
    val pixels = remember { IntArray(BURN_SIZE * BURN_SIZE) }
    Box(Modifier.graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }.drawWithContent {
        drawContent()
        val all = IntSize(size.width.toInt() + 1, size.height.toInt() + 1)
        burn(progress, pixels, ::holeAt)
        hole.setPixels(pixels, 0, BURN_SIZE, 0, 0, BURN_SIZE, BURN_SIZE)
        burn(progress, pixels, ::emberAt)
        embers.setPixels(pixels, 0, BURN_SIZE, 0, 0, BURN_SIZE, BURN_SIZE)
        drawImage(embers.asImageBitmap(), dstSize = all, blendMode = BlendMode.SrcAtop)
        drawImage(hole.asImageBitmap(), dstSize = all, blendMode = BlendMode.DstOut)
    }) { content() }
}

/** Drawn small and stretched, which keeps it cheap and gives the edge its softness. It needs no shaders, so every Android has it. */
internal const val BURN_SIZE = 192

/** When each place catches fire, 0 to 1: patchy, and roughly from left to right like the progress bar. */
internal val burnsAt: FloatArray by lazy {
    val random = Random(7)
    val field = FloatArray(BURN_SIZE * BURN_SIZE) { it % BURN_SIZE / BURN_SIZE.toFloat() * 0.9f }
    var strength = 0.6f
    for (cells in listOf(4, 9, 20, 40)) {
        val grid = Array(cells + 2) { FloatArray(cells + 2) { random.nextFloat() } }
        for (i in field.indices) {
            val x = i % BURN_SIZE * cells / BURN_SIZE.toFloat()
            val y = i / BURN_SIZE * cells / BURN_SIZE.toFloat()
            fun ease(t: Float) = t * t * (3 - 2 * t)
            val (h, v) = ease(x % 1) to ease(y % 1)
            val (top, bottom) = grid[y.toInt()] to grid[y.toInt() + 1]
            fun FloatArray.at() = this[x.toInt()] * (1 - h) + this[x.toInt() + 1] * h
            field[i] += strength * (top.at() * (1 - v) + bottom.at() * v)
        }
        strength *= 0.38f
    }
    val (low, high) = field.min() to field.max()
    FloatArray(field.size) { (field[it] - low) / (high - low) }
}

/** Fills [pixels] with what [colour] says for how far ahead of the fire each place is. Below 0 it has burned. */
internal inline fun burn(progress: Float, pixels: IntArray, colour: (Float) -> Int) {
    // Starts before the first place and ends after the last, so nothing glows at 0 and nothing is left at 1.
    val fire = progress.coerceIn(0f, 1f) * (1 + GLOW + 2 * SOFT) - GLOW
    for (i in pixels.indices) pixels[i] = colour(burnsAt[i] - fire)
}

internal const val GLOW = 0.13f
internal const val SOFT = 0.02f

internal fun holeAt(ahead: Float) = ((-ahead / SOFT).coerceIn(0f, 1f) * 255).toInt() shl 24

/** White at the edge, then Luna's purple, then scorched dark. */
private val heat = IntArray(64) {
    val t = it / 63f
    when {
        t < 0.06f -> Night.moon
        t < 0.4f -> lerp(Night.moon, Night.purple, (t - 0.06f) / 0.34f)
        else -> lerp(Night.purple, Night.sky, ((t - 0.4f) / 0.25f).coerceAtMost(1f)).copy(alpha = 1 - (t - 0.4f) / 0.6f)
    }.toArgb()
}

private fun emberAt(ahead: Float) = if (ahead >= GLOW) 0 else heat[(ahead.coerceAtLeast(0f) / GLOW * 63).toInt()]

/** Counts from 0 to 1 over and over, for [glows]. */
@Composable
fun rememberGlow() = rememberInfiniteTransition("glow").animateFloat(0f, 1f, infiniteRepeatable(tween(2400, easing = LinearEasing)), "glow")

/** Pulsing white lights that run along a progress bar. */
fun DrawScope.glows(time: Float) = repeat(3) {
    val along = (time + it / 3f) % 1
    val pulse = 0.7f + 0.3f * sin(2 * PI * (time * 3 + it / 3f)).toFloat()
    val strength = pulse * sqrt(sin(PI * along)).toFloat() // none pops up or vanishes at the ends
    val radius = 22.dp.toPx() * pulse
    val centre = Offset(size.width * along, size.height / 2)
    val light = Brush.radialGradient(0f to Color.White.copy(alpha = strength), 0.2f to Color.White.copy(alpha = 0.8f * strength), 0.45f to Color.White.copy(alpha = 0.25f * strength), 1f to Color.Transparent, center = centre, radius = radius)
    drawCircle(light, radius, centre)
}
