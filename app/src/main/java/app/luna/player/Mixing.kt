package app.luna.player

import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.os.Build
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sin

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

/** The [cover] of the current song, which slides the way you skip. While a song is mixed in, the old cover drifts off as grains instead. */
@Composable
fun MixingCover(ui: PlayerUi, modifier: Modifier, cover: @Composable (String?) -> Unit) {
    val mix = rememberMix(ui)?.takeIf { ValueAnimator.areAnimatorsEnabled() }
    SkipSwipe(ui, modifier, slides = mix == null) { song ->
        Box {
            // The layer above can be empty in its first frame, and the new cover would flash through it.
            var covered by remember(mix) { mutableStateOf(false) }
            LaunchedEffect(mix) {
                repeat(3) { withFrameNanos {} }
                covered = true
            }
            cover((if (mix == null) song else if (covered) mix.to else mix.from)?.artwork)
            if (mix != null) Swapping(mix) { cover(mix.from.artwork) }
        }
    }
}

@Composable
private fun Swapping(mix: Mixing, old: @Composable () -> Unit) {
    val context = LocalContext.current
    var progress by remember(mix) { mutableFloatStateOf(mix.progress()) }
    var grainy by remember { mutableStateOf(!tooSlow) }
    LaunchedEffect(mix) {
        val pace = Pace()
        while (true) withFrameNanos {
            progress = mix.progress()
            if (grainy && progress > 0 && pace.isSlow(it)) {
                tooSlow = true
                grainy = false
            }
        }
    }
    val covers by produceState<Pair<Bitmap, Bitmap>?>(null, mix) {
        value = coverBitmap(context, mix.from.artwork ?: return@produceState, 160, 160)?.let { from ->
            mix.to.artwork?.let { coverBitmap(context, it, 160, 160) }?.let { from to it }
        }
    }
    val mask = remember { Bitmap.createBitmap(MASK, MASK, Bitmap.Config.ARGB_8888) }
    val pixels = remember { IntArray(MASK * MASK) }
    Box(Modifier.drawWithCache {
        val grains = covers?.takeIf { grainy }?.let { (from, to) ->
            Grains(size.width, size.height, 3.dp.toPx(), { x, y -> from.at(x, y, size.width / size.height) }, { x, y -> to.at(x, y, size.width / size.height) })
        }
        onDrawWithContent {
            drawContent()
            grains?.place(progress)
            grains?.let { drawIntoCanvas { canvas -> it.draw(canvas.nativeCanvas) } }
        }
    }) {
        Box(Modifier.graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }.drawWithContent {
            drawContent()
            for (i in pixels.indices) pixels[i] = (gone(progress, (i % MASK + 0.5f) / MASK, (i / MASK + 0.5f) / MASK) * 255).toInt() shl 24
            mask.setPixels(pixels, 0, MASK, 0, 0, MASK, MASK)
            drawImage(mask.asImageBitmap(), dstSize = IntSize(size.width.toInt() + 1, size.height.toInt() + 1), blendMode = BlendMode.DstOut)
        }) { old() }
    }
}

/** Drawn small and stretched, because the wave between the covers is soft anyway. */
private const val MASK = 48

/** The colour under a place from 0 to 1 on a cover, which is cropped to [shape] like on screen. */
private fun Bitmap.at(x: Float, y: Float, shape: Float): Int {
    val own = width / height.toFloat()
    val u = (x - 0.5f) * minOf(1f, shape / own) + 0.5f
    val v = (y - 0.5f) * minOf(1f, own / shape) + 0.5f
    return getPixel((u * width).toInt().coerceIn(0, width - 1), (v * height).toInt().coerceIn(0, height - 1))
}

/** Set once this phone can't draw the grains smoothly. From then on a plain soft wave swaps the covers. Before Android 10 the graphics chip can't draw them at all. */
private var tooSlow = Build.VERSION.SDK_INT < 29

/** Tells from the time between frames when a phone falls behind. */
internal class Pace {
    private var last = 0L
    private var frames = 0
    private var total = 0L

    /** True when the last 30 frames came slower than 36 a second. One hiccup isn't enough. */
    fun isSlow(nanos: Long): Boolean {
        val took = nanos - last
        last = nanos
        if (took > 250_000_000) return false // the first frame, or Luna was in the background
        total += took
        if (++frames < 30) return false
        return (total > 30 * 28_000_000L).also { frames = 0; total = 0 }
    }
}

/** Counts from 0 to 1 over and over, for [lightAt]. */
@Composable
fun rememberLight() = rememberInfiniteTransition("light").animateFloat(0f, 1f, infiniteRepeatable(tween(2600, easing = LinearEasing)), "light")

/** One soft band of white light passing through a bar from left to right. It enters and leaves out of sight. */
fun DrawScope.lightAt(time: Float) {
    val half = size.width * 0.3f
    val centre = -half + time * (size.width + 2 * half)
    val strength = 0.75f + 0.15f * sin(4 * PI * time).toFloat()
    // A bell curve, because a straight fade shows an edge where it starts.
    val stops = Array(13) { it / 12f to Color.White.copy(alpha = strength * exp(-((it - 6) / 2.4f).pow(2))) }
    drawRect(Brush.horizontalGradient(*stops, startX = centre - half, endX = centre + half))
}
