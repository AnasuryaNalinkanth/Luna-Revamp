package app.luna.player

import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.ComposeShader
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.Shader
import android.os.Build
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

/** One song going into the next. [progress] asks the player itself, which may only know something new 4 times a second. Main thread only. */
class Mixing(val from: Song, val to: Song, val lengthMs: Float, val progress: () -> Float) {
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

/** The current song's cover, which slides the way you skip. While a song is mixed in, the old cover drifts off as grains instead, unless the listener turned that off. */
@Composable
fun MixingCover(ui: PlayerUi, width: Dp, height: Dp, modifier: Modifier) {
    val context = LocalContext.current
    val (across, down) = with(LocalDensity.current) { width.toPx() to height.toPx() }
    val pixels = maxOf(across, down).roundToInt()
    val grain = with(LocalDensity.current) { 4.5.dp.toPx() }
    val animated = Settings.now.collectAsStateWithLifecycle().value.mixAnimation && ValueAnimator.areAnimatorsEnabled()
    val mix = rememberMix(ui)?.takeIf { animated }

    // Loads the next cover early, so a mix doesn't start with loading it.
    val next = ui.queue.getOrNull(ui.index + 1)?.artwork
    LaunchedEffect(next, pixels, animated) { if (next != null && animated) coverBitmap(context, next, pixels, pixels, onChip = true) }

    // Out here, because everything inside SkipSwipe is made again when the queue moves on during the mix.
    var progress by remember(mix) { mutableFloatStateOf(mix?.progress() ?: 0f) }
    val old by produceState<Bitmap?>(null, mix, pixels) {
        value = null
        value = mix?.from?.artwork?.let { coverBitmap(context, it, pixels, pixels, onChip = true) }
    }
    val grains by produceState<Grains?>(null, mix, across, down) {
        value = null
        if (mix == null || pace.share == 0f) return@produceState
        val from = coverBitmap(context, mix.from.artwork ?: return@produceState, pixels, 160) ?: return@produceState
        val to = coverBitmap(context, mix.to.artwork ?: return@produceState, pixels, 160) ?: return@produceState
        value = withContext(Dispatchers.Default) { Grains(across, down, grain, { x, y -> from.at(x, y, across / down) }, { x, y -> to.at(x, y, across / down) }) }
    }
    if (mix != null) LaunchedEffect(mix) {
        val glide = Glide(mix.lengthMs)
        // Drawing takes time from lining up the players, which goes on after the mix.
        while (progress < 1) withFrameNanos {
            progress = glide.frame(it, mix.progress())
            if (progress > 0 && progress < 1) pace.frame(it)
        }
    }

    SkipSwipe(ui, modifier, slides = mix == null) { song ->
        Box(Modifier.clipToBounds().drawWithContent {
            drawContent()
            if (mix != null && progress < 1) drawIntoCanvas {
                old?.let { old -> it.nativeCanvas.drawLeaving(old, size.width, size.height, progress) }
                grains?.let { grains ->
                    grains.place(progress, pace.share)
                    grains.draw(it.nativeCanvas)
                }
            }
        }) {
            // The new cover waits until the old one is there to be drawn over it, or it would flash.
            Cover((if (mix == null) song else if (old == null) mix.from else mix.to)?.artwork, width, shape = RectangleShape, height = height)
        }
    }
}

/** Scales and crops a cover to fill the space, like on screen. */
private fun Bitmap.filling(across: Float, down: Float) = Matrix().apply {
    val scale = maxOf(across / width, down / height)
    setScale(scale, scale)
    postTranslate((across - width * scale) / 2, (down - height * scale) / 2)
}

/** Draws the old cover where the wave hasn't been yet, straight onto the new one. */
private fun Canvas.drawLeaving(old: Bitmap, across: Float, down: Float, progress: Float) {
    val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    // Before Android 10 the graphics chip can't do the wave or the grains, so there it just fades.
    if (Build.VERSION.SDK_INT < 29) {
        paint.alpha = ((1 - progress.coerceIn(0f, 1f)) * 255).toInt()
        return drawBitmap(old, old.filling(across, down), paint)
    }
    // Small and stretched, because the wave is soft anyway. A new one each frame, because a shader may keep showing the old pixels of a changed picture.
    val pixels = IntArray(MASK * MASK) { ((1 - gone(progress, maskWave[it])) * 255).toInt() shl 24 }
    val mask = BitmapShader(Bitmap.createBitmap(pixels, MASK, MASK, Bitmap.Config.ARGB_8888), Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
    mask.setLocalMatrix(Matrix().apply { setScale(across / MASK, down / MASK) })
    val cover = BitmapShader(old, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
    cover.setLocalMatrix(old.filling(across, down))
    paint.shader = ComposeShader(cover, mask, PorterDuff.Mode.DST_IN)
    drawRect(0f, 0f, across, down, paint)
}

private const val MASK = 48
private val maskWave = FloatArray(MASK * MASK) { wave((it % MASK + 0.5f) / MASK, (it / MASK + 0.5f) / MASK) }

/** The colour under a place from 0 to 1 on a cover, which is cropped to [shape] like on screen. */
private fun Bitmap.at(x: Float, y: Float, shape: Float): Int {
    val own = width / height.toFloat()
    val u = (x - 0.5f) * minOf(1f, shape / own) + 0.5f
    val v = (y - 0.5f) * minOf(1f, own / shape) + 0.5f
    return getPixel((u * width).toInt().coerceIn(0, width - 1), (v * height).toInt().coerceIn(0, height - 1))
}

/** Moves a mix's progress a little every frame, by the screen's clock. What the player reports comes in steps, so it only corrects that. */
internal class Glide(private val lengthMs: Float) {
    private var shown = 0f
    private var reported = Float.NaN
    private var reportedAt = 0L
    private var behind = 0f
    private var last = 0L

    fun frame(nanos: Long, report: Float): Float {
        val passed = (nanos - last) / 1e6f / lengthMs
        last = nanos
        val first = reported.isNaN()
        if (report != reported) {
            // Only a new report says where the sound is now. Until the next one it gets older.
            reported = report
            reportedAt = nanos
            behind = if (first) 0f else report - shown - passed
            if (first || abs(behind) * lengthMs > 500) { // just opened, or somebody jumped to another place
                shown = report
                behind = 0f
                return shown
            }
        }
        if (nanos - reportedAt > 400_000_000) return shown // the sound has stopped
        val catchUp = behind * 0.1f
        behind -= catchUp
        shown += (passed + catchUp).coerceAtLeast(0f)
        return shown
    }
}

/** One for every mix, so the next one starts with what this phone can do. Main thread only. */
private val pace = Pace(if (Build.VERSION.SDK_INT < 29) 0f else 1f)

/** How big a [share] of the grains to draw. It starts low, grows while frames are on time, and halves for good when they aren't. */
internal class Pace(private var most: Float = 1f) {
    var share = most * 0.35f
        private set
    private var aim = share
    private var last = 0L
    private var frames = 0
    private var late = 0

    fun frame(nanos: Long) {
        if (nanos - last > 21_000_000) late++
        last = nanos
        share = if (abs(aim - share) < 0.01f) aim else share + (aim - share) * 0.1f // so grains don't pop in
        if (++frames < 15) return
        if (late >= 5) { // one hiccup isn't enough
            most = (aim / 2).takeIf { it > 0.1f } ?: 0f
            share = most
            aim = most
        } else aim = minOf(most, aim + 0.25f)
        frames = 0
        late = 0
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
