package app.luna.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.LibraryMusic
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

/** Lies over the bottom of every page: what is playing, and the tabs. Without a [ui] there are only tabs. */
@Composable
fun Dock(ui: PlayerUi?, tab: Int, onTab: (Int) -> Unit, onOpen: () -> Unit, modifier: Modifier) {
    val chosen = Settings.now.collectAsStateWithLifecycle().value.miniPlayer
    val short = LocalConfiguration.current.screenHeightDp < 480
    // The tall ones would cover most of a phone on its side.
    val style = if (short && (chosen == MiniStyle.COVER || chosen == MiniStyle.BIG)) MiniStyle.CARD else chosen
    val playing = ui?.takeIf { it.song != null }
    val back = if (style == MiniStyle.PANEL) {
        Modifier.clip(RoundedCornerShape(topStart = Corner.large, topEnd = Corner.large)).background(Night.raised).pointerInput(Unit) {} // no taps through to the page
    } else {
        Modifier.background(Brush.verticalGradient(0f to Color.Transparent, 0.3f to Night.sky)).padding(top = Space.section)
    }
    Box(
        modifier.fillMaxWidth().then(back).windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.displayCutout).only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom)),
        Alignment.Center,
    ) {
        if (style == MiniStyle.BAR) {
            Row(
                Modifier.padding(start = Space.edge, end = Space.edge, bottom = Space.small).widthIn(max = 560.dp).clip(CircleShape).background(Night.raised).padding(start = Space.medium),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (playing != null) MiniDisc(playing, onOpen)
                Tabs(tab, short, onTab)
            }
        } else {
            Column(Modifier.widthIn(max = 560.dp)) {
                AnimatedVisibility(playing != null, enter = slideInVertically(tween(260)) { it / 2 } + fadeIn(tween(200)), exit = fadeOut(tween(120))) {
                    if (playing != null) MiniPlayer(playing, style, onOpen)
                }
                Tabs(tab, short, onTab)
            }
        }
    }
}

private class Tab(val name: String, val icon: ImageVector, val chosen: ImageVector)

private val tabs = listOf(
    Tab("Home", Icons.Outlined.Home, Icons.Rounded.Home), Tab("Search", Icons.Outlined.Search, Icons.Rounded.Search),
    Tab("Library", Icons.Outlined.LibraryMusic, Icons.Rounded.LibraryMusic),
)

@Composable
private fun Tabs(current: Int, short: Boolean, onTab: (Int) -> Unit) = Row(Modifier.fillMaxWidth().padding(horizontal = Space.medium, vertical = Space.tiny)) {
    tabs.forEachIndexed { index, tab ->
        val chosen = index == current
        val fill by animateColorAsState(if (chosen) Night.deepPurple else Color.Transparent, tween(200), label = "tab")
        val ink = if (chosen) Night.moon else Night.quiet
        val icon = @Composable { Box(Modifier.size(60.dp, 32.dp).background(fill, CircleShape), Alignment.Center) { Icon(if (chosen) tab.chosen else tab.icon, null, Modifier.size(24.dp), if (chosen) Night.lilac else ink) } }
        val name = @Composable { Text(tab.name, color = ink, maxLines = 1, style = MaterialTheme.typography.labelMedium) }
        val area = Modifier.weight(1f).clip(RoundedCornerShape(Corner.medium)).selectable(chosen, role = Role.Tab) { onTab(index) }.padding(vertical = Space.small)
        if (short) {
            Row(area, Arrangement.spacedBy(Space.small, Alignment.CenterHorizontally), Alignment.CenterVertically) { icon(); name() }
        } else {
            Column(area, Arrangement.spacedBy(Space.tiny), Alignment.CenterHorizontally) { icon(); name() }
        }
    }
}

/** Every style does the same: swipe it sideways to skip, tap it or swipe it up to open the player. */
@Composable
private fun MiniPlayer(ui: PlayerUi, style: MiniStyle, onOpen: () -> Unit) {
    val song = ui.song ?: return
    val tint = rememberTint(song.artwork)
    val card = Modifier.padding(horizontal = Space.edge)
    when (style) {
        MiniStyle.PANEL -> Column(Modifier.opens(onOpen)) {
            Row(Modifier.padding(start = Space.edge, end = Space.medium, top = Space.large, bottom = Space.large), verticalAlignment = Alignment.CenterVertically) {
                Playing(ui, ROW_COVER, Corner.small, nightTint, Modifier.weight(1f))
                Buttons(ui, Night.moon) { PlayPause(ui, 52.dp, Night.purple, Night.moon) }
            }
            Line(ui, Night.lilac, Night.deepPurple, Modifier.padding(horizontal = Space.edge))
        }
        MiniStyle.SLIM -> Row(card.clip(CircleShape).background(tint.raised).opens(onOpen).height(60.dp).padding(start = Space.small, end = Space.small), verticalAlignment = Alignment.CenterVertically) {
            Playing(ui, 44.dp, 22.dp, tint, Modifier.weight(1f))
            Buttons(ui, tint.moon) { PlayPause(ui, 48.dp, Color.Transparent, tint.moon) }
        }
        MiniStyle.COVER -> BoxWithConstraints(card.clip(RoundedCornerShape(Corner.large)).background(tint.sky).opens(onOpen)) {
            // Before Android 12 the blur does nothing, and the layer of colour alone keeps the text readable.
            Crossfade(song.artwork, Modifier.matchParentSize().takesOff(Corner.large, true).blur(12.dp), tween(300), "cover") { Cover(it, this.maxWidth, shape = RectangleShape, height = 108.dp) }
            Box(Modifier.matchParentSize().background(tint.sky.copy(alpha = 0.62f)))
            Column(Modifier.padding(top = Space.large, bottom = Space.large)) {
                Row(Modifier.padding(start = Space.tiny, end = Space.small), verticalAlignment = Alignment.CenterVertically) {
                    Playing(ui, 0.dp, 0.dp, tint.copy(quiet = tint.moon), Modifier.weight(1f), MaterialTheme.typography.titleLarge)
                    Buttons(ui, tint.moon) { PlayPause(ui, 52.dp, tint.moon, tint.sky) }
                }
                Line(ui, tint.moon, tint.moon.copy(alpha = 0.3f), Modifier.padding(start = Space.large, end = Space.large, top = Space.medium))
            }
        }
        MiniStyle.BIG -> Row(card.clip(RoundedCornerShape(Corner.large)).background(Night.raised).opens(onOpen).padding(Space.medium)) {
            SkipSwipe(ui, Modifier.clip(RoundedCornerShape(Corner.small))) { Cover(it?.artwork, 104.dp, Modifier.takesOff(Corner.small, it == ui.song), shape = RectangleShape) }
            Column(Modifier.weight(1f).padding(start = Space.tiny)) {
                Playing(ui, 0.dp, 0.dp, nightTint, Modifier)
                Line(ui, Night.lilac, Night.deepPurple, Modifier.padding(start = Space.medium, end = Space.tiny, top = Space.small, bottom = Space.tiny))
                Row(Modifier.fillMaxWidth(), Arrangement.SpaceEvenly, Alignment.CenterVertically) { Buttons(ui, Night.moon, always = true) { PlayPause(ui, 48.dp, Night.purple, Night.moon) } }
            }
        }
        else -> Row(card.clip(RoundedCornerShape(Corner.large)).background(tint.raised).opens(onOpen).padding(Space.medium), verticalAlignment = Alignment.CenterVertically) {
            Playing(ui, 48.dp, Corner.small, tint, Modifier.weight(1f))
            Buttons(ui, tint.moon) {
                Box {
                    Ring(ui, tint.quiet, tint.moon.copy(alpha = 0.15f), Modifier.matchParentSize())
                    PlayPause(ui, 48.dp, Color.Transparent, tint.moon)
                }
            }
        }
    }
}

/** For the one bar: the cover is the play button. Too small for a title, so holding it opens the player. */
@Composable
private fun MiniDisc(ui: PlayerUi, onOpen: () -> Unit) {
    rememberTint(ui.song?.artwork) // so the player opens in the right colours
    val mixing = isMixing(ui)
    Box(Modifier.swipesUp(onOpen).size(60.dp), Alignment.Center) {
        Ring(ui, if (ui.error != null) Night.warning else Night.lilac, Night.deepPurple, Modifier.matchParentSize())
        SkipSwipe(ui, Modifier.clip(CircleShape)) {
            Box(contentAlignment = Alignment.Center) {
                Cover(it?.artwork, 48.dp, Modifier.takesOff(24.dp, it == ui.song), shape = CircleShape)
                // No room to write it, so only screen readers say it.
                Box(Modifier.semantics(mergeDescendants = true) { if (mixing) stateDescription = "Mix in progress" }) { PlayPause(ui, 48.dp, Night.sky.copy(alpha = 0.5f), Night.moon, onHold = onOpen) }
            }
        }
    }
}

@Composable
private fun Modifier.opens(onOpen: () -> Unit) = fillMaxWidth().swipesUp(onOpen).clickable(onClickLabel = "Open player", onClick = onOpen)

@Composable
private fun Modifier.swipesUp(onOpen: () -> Unit): Modifier {
    var lifted by remember { mutableFloatStateOf(0f) }
    val far = with(LocalDensity.current) { 32.dp.toPx() }
    return draggable(
        rememberDraggableState { lifted += it }, Orientation.Vertical, onDragStarted = { lifted = 0f },
        onDragStopped = { speed -> if (lifted < -far || (lifted < 0 && speed < -1000)) onOpen() },
    )
}

/** The cover, unless [cover] is 0, and the names. */
@Composable
private fun Playing(ui: PlayerUi, cover: Dp, corner: Dp, tint: Tint, modifier: Modifier, title: TextStyle = MaterialTheme.typography.bodyLarge) = SkipSwipe(ui, modifier.clipToBounds()) { song ->
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        if (cover > 0.dp) Cover(song?.artwork, cover, Modifier.takesOff(corner, song == ui.song), shape = RoundedCornerShape(corner))
        if (song != null) Column(Modifier.padding(start = Space.medium, end = Space.small), Arrangement.spacedBy(Space.tiny)) {
            Text(song.title, Modifier.basicMarquee(), maxLines = 1, style = title, color = tint.moon)
            val failed = ui.error != null && song == ui.song
            Text(
                if (failed) errorText(song) else if (isMixing(ui)) "Mix in progress..." else song.artist, maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodySmall, color = if (failed) Night.warning else tint.quiet,
            )
        }
    }
}

/** Narrow phones need the room for the title. There, Previous is a swipe. */
@Composable
private fun Buttons(ui: PlayerUi, ink: Color, always: Boolean = false, play: @Composable () -> Unit) {
    if (always || LocalConfiguration.current.screenWidthDp >= 360) IconAction(Icons.Rounded.SkipPrevious, "Previous", ui::previous, tint = ink, size = 30.dp)
    play()
    IconAction(Icons.Rounded.SkipNext, "Next", ui::next, tint = ink, size = 30.dp)
}

/** How far the song is, 0 to 1. Only [Line] and [Ring] read it, so the ticking redraws nothing else. */
@Composable
private fun progress(ui: PlayerUi): Float {
    val position = rememberPosition(ui)
    val duration = ui.player.duration
    return if (duration > 0) (position.toFloat() / duration).coerceIn(0f, 1f) else 0f
}

@Composable
private fun Line(ui: PlayerUi, ink: Color, track: Color, modifier: Modifier) {
    val done = progress(ui)
    Box(modifier.fillMaxWidth().height(3.dp).clip(CircleShape).background(track).drawBehind { drawRect(ink, size = Size(size.width * done, size.height)) })
}

@Composable
private fun Ring(ui: PlayerUi, ink: Color, track: Color, modifier: Modifier) {
    val done = progress(ui)
    Box(modifier.drawBehind {
        val stroke = Stroke(3.dp.toPx(), cap = StrokeCap.Round)
        val corner = Offset(stroke.width / 2, stroke.width / 2)
        val inside = Size(size.width - stroke.width, size.height - stroke.width)
        drawArc(track, 0f, 360f, false, corner, inside, style = stroke)
        if (done > 0) drawArc(ink, -90f, 360 * done, false, corner, inside, style = stroke)
    })
}

/** Picks a style from small sketches. The real one, at the bottom of the screen, changes with it. */
@Composable
fun MiniStyles(chosen: MiniStyle, onChoose: (MiniStyle) -> Unit) = Column(Modifier.padding(horizontal = Space.edge), Arrangement.spacedBy(Space.large)) {
    MiniStyle.entries.chunked(3).forEach { row ->
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(Space.medium)) {
            row.forEach { style ->
                Column(
                    Modifier.weight(1f).clip(RoundedCornerShape(Corner.medium)).selectable(style == chosen, role = Role.RadioButton) { onChoose(style) },
                    Arrangement.spacedBy(Space.small), Alignment.CenterHorizontally,
                ) {
                    Box(
                        Modifier.fillMaxWidth().height(92.dp).clip(RoundedCornerShape(Corner.medium)).background(Night.deepPurple)
                            .border(2.dp, if (style == chosen) Night.moon else Color.Transparent, RoundedCornerShape(Corner.medium)).drawBehind { sketch(style) },
                    )
                    Text(style.title, Modifier.padding(bottom = Space.tiny), color = if (style == chosen) Night.moon else Night.quiet, style = MaterialTheme.typography.labelLarge)
                }
            }
        }
    }
}

private fun DrawScope.sketch(style: MiniStyle) {
    val unit = 1.dp.toPx()
    val wide = size.width / unit
    fun box(x: Float, y: Float, w: Float, h: Float, corner: Float, color: Color) =
        drawRoundRect(color, Offset(x * unit, y * unit), Size(w * unit, h * unit), CornerRadius(corner * unit))
    fun tabs(from: Float, y: Float) = repeat(3) { box(from + (wide - from) * (it + 0.5f) / 3 - 7, y, 14f, 7f, 3.5f, if (it == 0) Night.lilac else Night.quiet.copy(alpha = 0.5f)) }
    fun names(x: Float, y: Float) { box(x, y, 24f, 4f, 2f, Night.moon); box(x, y + 7, 15f, 3f, 1.5f, Night.quiet) }
    if (style != MiniStyle.BAR) { if (style == MiniStyle.PANEL) box(0f, 34f, wide, 70f, 12f, Night.raised); tabs(0f, 76f) }
    when (style) {
        MiniStyle.CARD -> { box(8f, 42f, wide - 16, 26f, 7f, Night.purple); box(13f, 47f, 16f, 16f, 4f, Night.moon); names(34f, 49f); drawCircle(Night.moon, 6.5f * unit, Offset((wide - 20) * unit, 55 * unit), style = Stroke(2 * unit)) }
        MiniStyle.PANEL -> { box(12f, 42f, 20f, 20f, 5f, Night.moon); names(38f, 47f); box(wide - 30, 43f, 18f, 18f, 5f, Night.purple); box(12f, 68f, wide - 24, 2f, 1f, Night.quiet) }
        MiniStyle.SLIM -> { box(8f, 48f, wide - 16, 20f, 10f, Night.purple); box(12f, 51f, 14f, 14f, 7f, Night.moon); names(31f, 51f) }
        MiniStyle.COVER -> { box(8f, 32f, wide - 16, 36f, 9f, Night.lilac); box(15f, 40f, 28f, 5f, 2.5f, Night.sky); box(wide - 31, 37f, 16f, 16f, 5f, Night.moon); box(15f, 60f, wide - 30, 2f, 1f, Night.sky) }
        MiniStyle.BAR -> { box(8f, 60f, wide - 16, 24f, 12f, Night.raised); box(12f, 63f, 18f, 18f, 9f, Night.moon); repeat(3) { box(38 + (wide - 50) * (it + 0.5f) / 3 - 6, 69f, 12f, 6f, 3f, if (it == 0) Night.lilac else Night.quiet.copy(alpha = 0.5f)) } }
        MiniStyle.BIG -> { box(8f, 22f, wide - 16, 46f, 10f, Night.raised); box(14f, 28f, 34f, 34f, 7f, Night.moon); names(54f, 30f); box(54f, 48f, 13f, 13f, 4f, Night.purple) }
    }
}
