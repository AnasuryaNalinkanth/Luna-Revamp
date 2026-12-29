package app.luna.player

import androidx.compose.animation.core.Animatable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.toSize
import androidx.compose.ui.util.lerp

/**
 * Opens and closes the player. Its page slides up while its cover grows out of the mini player's. Everything here is read
 * only while drawing, so neither of them is laid out again on the way.
 */
class CoverFlight(open: Boolean) {
    /** 0 is the mini player and 1 the full one. */
    val progress = Animatable(if (open) 1f else 0f)

    /** The mini player's cover on the screen. Null when there is none to grow out of. */
    internal var from by mutableStateOf<Rect?>(null)
    internal var corner by mutableFloatStateOf(0f)

    /** How far a finger has pulled the player down. */
    internal var pulled by mutableFloatStateOf(0f)

    /** The player's own cover, in its page. */
    internal var to by mutableStateOf(Rect.Zero)
    internal var page: LayoutCoordinates? = null

    internal fun pageTop(height: Float) = lerp(height, pulled, progress.value)
}

val LocalFlight = staticCompositionLocalOf<CoverFlight> { error("Only inside App") }

/** Where the flight starts. Goes around the mini player's cover, which stays hidden while it is in the air. */
@Composable
internal fun Modifier.takesOff(corner: Dp, current: Boolean): Modifier {
    val flight = LocalFlight.current
    if (!current) return this // another song's cover, on its way out
    DisposableEffect(flight) { onDispose { flight.from = null } }
    val round = with(LocalDensity.current) { corner.toPx() }
    return onGloballyPositioned {
        flight.from = Rect(it.positionInRoot(), it.size.toSize())
        flight.corner = round
    }.graphicsLayer {
        alpha = if (flight.progress.value > 0) 0f else 1f
    }
}

/** The page the cover lands on. */
internal fun Modifier.slidesUp(flight: CoverFlight) = graphicsLayer { translationY = flight.pageTop(size.height) }.onPlaced { flight.page = it } // inside the layer, so places in it don't move along

/** The player's cover, drawn as large as it is by now. */
internal fun Modifier.lands(flight: CoverFlight) = onPlaced { cover -> flight.page?.let { flight.to = Rect(it.localPositionOf(cover), cover.size.toSize()) } }.graphicsLayer {
    val progress = flight.progress.value
    val from = flight.from
    if (progress >= 1 || from == null || size.minDimension == 0f) return@graphicsLayer
    val step = step(from, flight.to.translate(0f, flight.pulled), progress)
    transformOrigin = TransformOrigin(0f, 0f)
    scaleX = step.scale
    scaleY = step.scale
    translationX = step.center.x - size.width / 2 * step.scale - flight.to.left
    translationY = step.center.y - size.height / 2 * step.scale - flight.to.top - flight.pageTop(flight.page?.size?.height?.toFloat() ?: 0f)
    clip = true
    shape = Middle(step.shown, flight.corner * (1 - progress) / step.scale)
}

internal class InFlight(val scale: Float, val center: Offset, val shown: Size)

/**
 * Both ends crop a square cover to their own shape, so it is as large as their longer side. [InFlight.scale] takes the big
 * one to that size, and [InFlight.shown] is the part of it that is left, before scaling.
 */
internal fun step(from: Rect, to: Rect, progress: Float): InFlight {
    val scale = lerp(from.size.maxDimension, to.size.maxDimension, progress) / to.size.maxDimension
    val size = lerp(from.size, to.size, progress)
    return InFlight(scale, lerp(from.center, to.center, progress), Size(minOf(size.width / scale, to.width), minOf(size.height / scale, to.height)))
}

/** A rounded window in the middle. */
private class Middle(private val shown: Size, private val corner: Float) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density) =
        Outline.Rounded(RoundRect(Rect((size.width - shown.width) / 2, (size.height - shown.height) / 2, (size.width + shown.width) / 2, (size.height + shown.height) / 2), CornerRadius(corner)))
}
