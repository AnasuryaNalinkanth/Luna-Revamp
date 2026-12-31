package app.luna.player

import android.text.format.DateFormat
import android.text.format.DateUtils
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.Player
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlayerScreen(ui: PlayerUi, onClose: () -> Unit) {
    val song = ui.song ?: return
    val luna = LocalLuna.current
    var queueOpen by remember { mutableStateOf(false) }
    val flight = LocalFlight.current
    DisposableEffect(flight) { onDispose { flight.pulled = 0f } }
    val tint = rememberTint(song.artwork)
    var lyricsOpen by rememberSaveable { mutableStateOf(false) }
    BackHandler(onBack = onClose)
    BackHandler(lyricsOpen) { lyricsOpen = false }

    Box(
        Modifier.fillMaxSize().slidesUp(flight).background(tint.sky).draggable(
            rememberDraggableState { flight.pulled = (flight.pulled + it).coerceAtLeast(0f) }, Orientation.Vertical,
            onDragStopped = { speed -> if (flight.pulled > CLOSE_AFTER || speed > 2000) onClose() else flight.pulled = 0f },
        ),
    ) {
        BoxWithConstraints {
            val sideways = maxWidth > maxHeight
            val lyrics = Modifier.statusBarsPadding().padding(top = TOP_BUTTONS)
            val small = lyricsOpen && maxHeight < 700.dp // leaves room for more than a line or two
            if (sideways) {
                Row(verticalAlignment = Alignment.Bottom) {
                    if (lyricsOpen) LyricsView(ui, song, tint, Modifier.weight(1f).fillMaxHeight().windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Left)).then(lyrics).navigationBarsPadding())
                    else PlayerCover(ui, tint.sky, Modifier.weight(1f).zIndex(1f))
                    Column(Modifier.weight(1f).windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Right)).navigationBarsPadding()) { Controls(ui, song, tint, true, lyricsOpen, { lyricsOpen = it }) { queueOpen = true } }
                }
            } else {
                Column(Modifier.navigationBarsPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
                    if (lyricsOpen) LyricsView(ui, song, tint, Modifier.weight(1f).fillMaxWidth().then(lyrics))
                    else PlayerCover(ui, tint.sky, Modifier.weight(1f).zIndex(1f))
                    Controls(ui, song, tint, small, lyricsOpen, { lyricsOpen = it }) { queueOpen = true }
                }
            }
            // On its side, the right half belongs to the controls.
            Row(
                Modifier.fillMaxWidth(if (sideways) 0.5f else 1f).graphicsLayer { alpha = (flight.progress.value * 2 - 1).coerceAtLeast(0f) }.windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Left)).statusBarsPadding().padding(horizontal = Space.edge, vertical = Space.small),
                Arrangement.spacedBy(Space.small),
            ) {
                IconAction(Icons.Rounded.KeyboardArrowDown, "Close player", onClose, Modifier.glass(), Color.White, 30.dp)
                Spacer(Modifier.weight(1f))
                SleepButton()
                IconAction(Icons.Rounded.MoreVert, "Options for ${song.title}", { luna.showMenu(SongMenu(song)) }, Modifier.glass(), Color.White)
            }
        }
    }
    if (queueOpen) ModalBottomSheet({ queueOpen = false }, containerColor = Night.card) {
        Box {
            Column { Queue(ui) }
            Box(Modifier.align(Alignment.TopCenter)) { Messages(luna.messages) } // the bottom can be off the screen
        }
    }
}

/** Everything under the cover, or beside it when the phone is on its side. [compact] fits it into a small phone's width. */
@Composable
private fun Controls(ui: PlayerUi, song: Song, tint: Tint, compact: Boolean, lyricsOpen: Boolean, onLyrics: (Boolean) -> Unit, onQueue: () -> Unit) {
    val luna = LocalLuna.current
    Column(Modifier.widthIn(max = 560.dp)) {
        Row(Modifier.padding(start = Space.edge, end = Space.small), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(song.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.headlineLarge, color = tint.moon)
                val artist = song.artistId?.let { Collection(it, song.artist, "Artist", null, Collection.Kind.ARTIST) }
                Text(song.artist, Modifier.clickable(artist != null, "Go to artist") { artist?.let { luna.open(Page.Details(it)) } }.padding(vertical = Space.tiny), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge, color = tint.quiet)
            }
            DownloadButton(song, tint)
            LikeButton(song, tint)
        }
        if (ui.error != null) Text(errorText(song), Modifier.padding(start = Space.edge, end = Space.edge, top = Space.medium), color = Night.warning, style = MaterialTheme.typography.bodyMedium)
        SeekBar(ui, tint, Modifier.padding(top = if (compact) 0.dp else Space.small))
        Row(Modifier.fillMaxWidth().padding(horizontal = Space.small).padding(top = if (compact) Space.tiny else Space.large), Arrangement.SpaceBetween, Alignment.CenterVertically) {
            IconAction(Icons.Rounded.Shuffle, "Shuffle what's next", ui::shuffleUpcoming, tint = tint.quiet)
            IconAction(Icons.Rounded.SkipPrevious, "Previous", ui::previous, Modifier.size(60.dp), tint.moon, 44.dp)
            PlayPause(ui, if (compact) 64.dp else 88.dp, tint.accent, tint.moon)
            IconAction(Icons.Rounded.SkipNext, "Next", ui::next, Modifier.size(60.dp), tint.moon, 44.dp)
            IconAction(
                if (ui.repeat == Player.REPEAT_MODE_ONE) Icons.Rounded.RepeatOne else Icons.Rounded.Repeat,
                when (ui.repeat) { Player.REPEAT_MODE_OFF -> "Repeat is off"; Player.REPEAT_MODE_ALL -> "Repeating the queue"; else -> "Repeating this song" },
                ui::cycleRepeat, if (ui.repeat == Player.REPEAT_MODE_OFF) Modifier else Modifier.background(tint.raised, CircleShape),
                if (ui.repeat == Player.REPEAT_MODE_OFF) tint.quiet else tint.moon,
            )
        }
    }
    val height = if (compact) 60.dp else 68.dp
    Row(
        Modifier.padding(start = Space.edge, end = Space.edge, top = if (compact) Space.medium else Space.section, bottom = if (compact) Space.small else Space.medium).widthIn(max = 560.dp).fillMaxWidth().height(height),
        Arrangement.spacedBy(Space.small),
    ) {
        UpNext(ui, tint, compact, Modifier.weight(1f).fillMaxHeight(), onQueue)
        Box(
            Modifier.size(height).clip(CircleShape).background(if (lyricsOpen) tint.moon else tint.raised).toggleable(lyricsOpen, role = Role.Switch, onValueChange = onLyrics).semantics { contentDescription = "Lyrics" },
            Alignment.Center,
        ) { Icon(Icons.Rounded.Lyrics, null, tint = if (lyricsOpen) tint.sky else tint.moon) }
    }
}

/** Dark enough for white icons to show on any cover. */
private fun Modifier.glass() = clip(CircleShape).background(Color(0x80100820))

/** The next song, and the way into the queue. */
@Composable
private fun UpNext(ui: PlayerUi, tint: Tint, compact: Boolean, modifier: Modifier, onOpen: () -> Unit) {
    val next = when (ui.repeat) {
        Player.REPEAT_MODE_ONE -> ui.song
        Player.REPEAT_MODE_ALL -> ui.queue.getOrNull(ui.index + 1) ?: ui.queue.firstOrNull()
        else -> ui.queue.getOrNull(ui.index + 1)
    }
    Row(
        modifier.clip(CircleShape).background(tint.raised).clickable(onClickLabel = "Open queue", onClick = onOpen).padding(start = Space.small, end = Space.wide),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (next != null) Cover(next.artwork, if (compact) 44.dp else 52.dp, shape = CircleShape)
        Column(Modifier.weight(1f).padding(horizontal = Space.medium)) {
            Text(if (next == null) "Queue" else "Up next", style = MaterialTheme.typography.bodySmall, color = tint.quiet)
            Text(next?.title ?: "This is the last song", maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge, color = tint.moon)
        }
        Icon(Icons.AutoMirrored.Rounded.QueueMusic, null, tint = tint.moon)
    }
}

/** The row of buttons over the top of the player, 48 high with 8 above and below. */
private val TOP_BUTTONS = 64.dp

/** How far down, in pixels, the player must be pulled to close. */
private const val CLOSE_AFTER = 300f

/** The cover runs edge to edge and fades into the screen. */
@Composable
private fun PlayerCover(ui: PlayerUi, sky: Color, modifier: Modifier) = BoxWithConstraints(modifier.fillMaxWidth(), Alignment.TopCenter) {
    val width = maxWidth
    val height = minOf(maxHeight, width * 1.12f) // taller would cut too much off a square cover's sides
    // Fades into the page's colour. Fading the cover itself would need a layer of its own, which costs more than all the rest.
    val flight = LocalFlight.current
    MixingCover(ui, width, height, Modifier.lands(flight).drawWithCache {
        val fade = Brush.verticalGradient(0f to sky.copy(alpha = 0f), 1f to sky, startY = size.height * 0.68f)
        onDrawWithContent {
            drawContent()
            drawRect(fade, Offset(0f, size.height * 0.68f), alpha = flight.progress.value)
        }
    })
}

/**
 * Shows the current song, follows a sideways swipe and skips when it goes far enough. It only asks the player to skip
 * and draws whichever song the player then says is current, so a skip that can't happen just springs back.
 */
@Composable
fun SkipSwipe(ui: PlayerUi, modifier: Modifier, slides: Boolean = true, content: @Composable (Song?) -> Unit) {
    val offset = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val far = with(LocalDensity.current) { 48.dp.toPx() }
    AnimatedContent(
        ui.index to ui.song,
        Modifier.draggable(
            // Undispatched, so the offset is up to date when the finger lifts.
            rememberDraggableState { scope.launch(start = CoroutineStart.UNDISPATCHED) { offset.snapTo(offset.value + it) } }, Orientation.Horizontal,
            onDragStopped = { speed ->
                val moved = offset.value
                if (moved < -far || (moved < 0 && speed < -1500)) ui.next()
                if (moved > far || (moved > 0 && speed > 1500)) ui.player.seekToPreviousMediaItem()
                offset.animateTo(0f)
            },
        ).then(modifier).graphicsLayer { translationX = offset.value },
        transitionSpec = {
            if (!slides) return@AnimatedContent EnterTransition.None togetherWith ExitTransition.None
            val direction = if (targetState.first >= initialState.first) 1 else -1
            (slideInHorizontally(tween(280)) { it * direction } + fadeIn(tween(200))) togetherWith (slideOutHorizontally(tween(280)) { -it * direction } + fadeOut(tween(200)))
        },
        contentKey = { it.second?.id }, label = "song",
    ) { (_, song) -> content(song) }
}

/** A circle while paused and a rounded square while playing, so the shape alone says which. */
@Composable
fun PlayPause(ui: PlayerUi, size: Dp, fill: Color, ink: Color, onHold: (() -> Unit)? = null) {
    val corner by animateDpAsState(if (ui.playing) size * 0.3f else size / 2, spring(stiffness = Spring.StiffnessMediumLow), label = "shape")
    val label = if (ui.playing || ui.loading) "Pause" else if (ui.error != null) "Try again" else "Play"
    Box(
        Modifier.size(size).clip(RoundedCornerShape(corner)).background(fill)
            .combinedClickable(onClickLabel = label, role = Role.Button, onLongClickLabel = if (onHold != null) "Open player" else null, onLongClick = onHold, onClick = ui::toggle).semantics { contentDescription = label },
        Alignment.Center,
    ) {
        if (ui.loading) {
            CircularProgressIndicator(Modifier.size(size * 0.45f), ink, 3.dp)
        } else {
            AnimatedContent(ui.playing, transitionSpec = { (scaleIn(tween(160), 0.6f) + fadeIn(tween(160))) togetherWith (scaleOut(tween(120), 0.6f) + fadeOut(tween(120))) }, label = "play") {
                Icon(if (it) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, null, Modifier.size(size * 0.55f), ink)
            }
        }
    }
}

@Composable
private fun LikeButton(song: Song, tint: Tint) {
    val liked = Library.liked.collectAsStateWithLifecycle().value.any { it.id == song.id }
    val pop by animateFloatAsState(if (liked) 1.12f else 1f, spring(Spring.DampingRatioMediumBouncy), label = "like")
    IconAction(
        if (liked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder, if (liked) "Remove from liked songs" else "Like",
        { Library.setLiked(song, !liked) }, Modifier.graphicsLayer { scaleX = pop; scaleY = pop }, tint.moon, 28.dp,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SleepButton() {
    val stop by SleepTimer.stop.collectAsStateWithLifecycle()
    var open by remember { mutableStateOf(false) }
    val context = LocalContext.current
    Row(
        Modifier.glass().clickable(onClickLabel = if (stop != null) "Turn off" else null, role = Role.Button) { if (stop != null) SleepTimer.stop.value = null else open = true }.defaultMinSize(48.dp, 48.dp).padding(horizontal = Space.medium),
        Arrangement.Center, Alignment.CenterVertically,
    ) {
        Icon(Icons.Rounded.Bedtime, "Sleep timer", tint = Color.White)
        stop?.let {
            Text(if (it is SleepTimer.At) "Until " + DateFormat.getTimeFormat(context).format(it.clockMs) else "Until this song ends", Modifier.padding(horizontal = Space.small), Color.White, style = MaterialTheme.typography.labelLarge)
            Icon(Icons.Rounded.Close, null, Modifier.size(18.dp), Color.White)
        }
    }
    if (open) ModalBottomSheet({ open = false }, containerColor = Night.card) {
        Text("Stop the music", Modifier.padding(start = Space.edge, bottom = Space.small), style = MaterialTheme.typography.titleLarge)
        Column(Modifier.verticalScroll(rememberScrollState()).navigationBarsPadding()) {
            ActionRow(Icons.Rounded.MusicNote, "At the end of this song") { SleepTimer.stop.value = SleepTimer.SongEnd; open = false }
            listOf(15, 30, 45, 60, 90).forEach { minutes ->
                ActionRow(Icons.Rounded.Bedtime, "In $minutes minutes") { SleepTimer.stop.value = SleepTimer.At(System.currentTimeMillis() + minutes * 60_000L); open = false }
            }
        }
    }
}

@Composable
private fun DownloadButton(song: Song, tint: Tint) {
    val context = LocalContext.current
    val download = Downloads.songs.collectAsStateWithLifecycle().value[song.id]
    when (download?.state) {
        null, SongDownload.State.FAILED -> IconAction(Icons.Rounded.Download, if (download == null) "Download" else "Download failed, try again", { Downloads.add(context, song) }, tint = if (download == null) tint.moon else Night.warning)
        SongDownload.State.DONE -> IconAction(Icons.Rounded.DownloadDone, "Downloaded", {}, tint = tint.moon)
        else -> Box(Modifier.size(48.dp), Alignment.Center) { CircularProgressIndicator({ download.percent / 100f }, Modifier.size(24.dp), tint.moon, 3.dp, tint.raised) }
    }
}

/** Kept separate so the ticking position redraws only this part. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SeekBar(ui: PlayerUi, tint: Tint, modifier: Modifier) {
    val position = rememberPosition(ui)
    var dragged by remember { mutableStateOf<Float?>(null) }
    val duration = ui.player.duration.takeIf { it > 0 } // unknown until the song loads
    val at = dragged?.let { (it * (duration ?: 0)).toLong() } ?: position
    val thick by animateDpAsState(if (dragged == null) 14.dp else 22.dp, label = "bar")
    val mixing = isMixing(ui)
    val light = if (mixing) rememberLight() else null
    Column(modifier) {
        val slider = remember { SliderState() }
        slider.value = dragged ?: if (duration == null) 0f else (position.toFloat() / duration).coerceIn(0f, 1f)
        Slider(
            slider, modifier = Modifier.padding(horizontal = Space.edge),
            onValueChange = { dragged = it },
            enabled = duration != null,
            onValueChangeFinished = {
                dragged?.let { ui.player.seekTo((it * (duration ?: 0)).toLong()) }
                dragged = null
            },
            thumb = {},
            track = {
                Canvas(Modifier.fillMaxWidth().height(thick).clip(CircleShape).background(tint.raised)) {
                    // Starts outside the bar, so its round end is whole even in the first seconds.
                    drawRoundRect(tint.bar, Offset(-size.height, 0f), Size(size.height + size.width * it.value, size.height), CornerRadius(size.height / 2))
                    if (light != null) lightAt(light.value)
                }
            },
        )
        Row(Modifier.fillMaxWidth().padding(horizontal = Space.edge), Arrangement.SpaceBetween) {
            Text(DateUtils.formatElapsedTime(at / 1000), style = MaterialTheme.typography.bodySmall, color = tint.quiet)
            if (mixing) Text("Mixing in", style = MaterialTheme.typography.labelLarge, color = tint.moon)
            Text(duration?.let { DateUtils.formatElapsedTime(it / 1000) } ?: "", style = MaterialTheme.typography.bodySmall, color = tint.quiet)
        }
    }
}

@Composable
private fun Queue(ui: PlayerUi) {
    val list = rememberLazyListState(ui.index)
    val reorder = rememberReorder(ui.queue, list)
    Text("Queue", Modifier.padding(start = Space.edge, bottom = Space.medium), style = MaterialTheme.typography.titleLarge)
    LazyColumn(state = list, contentPadding = WindowInsets.navigationBars.asPaddingValues()) {
        reorderable(reorder, ui::move) { index, song ->
            SongRow(song, { ui.playAt(index) }, Modifier.weight(1f), SongMenu(song, queueIndex = index), index == ui.index)
        }
    }
}
