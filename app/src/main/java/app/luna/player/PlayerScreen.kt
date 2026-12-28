package app.luna.player

import android.text.format.DateFormat
import android.text.format.DateUtils
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Spring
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
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.Player

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlayerScreen(ui: PlayerUi, onClose: () -> Unit) {
    val song = ui.song ?: return
    val luna = LocalLuna.current
    var queueOpen by remember { mutableStateOf(false) }
    var pulled by remember { mutableFloatStateOf(0f) }
    BackHandler(onBack = onClose)

    Box(
        Modifier.fillMaxSize().graphicsLayer { translationY = pulled }.background(Color.Black).draggable(
            rememberDraggableState { pulled = (pulled + it).coerceAtLeast(0f) }, Orientation.Vertical,
            onDragStopped = { speed -> if (pulled > CLOSE_AFTER || speed > 2000) onClose() else pulled = 0f },
        ),
    ) {
        NightSky()
        Column(Modifier.safeDrawingPadding().padding(horizontal = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                IconAction(Icons.Rounded.KeyboardArrowDown, "Close player", onClose, tint = Night.moon, size = 32.dp)
                IconAction(Icons.Rounded.MoreVert, "Options for ${song.title}", { luna.showMenu(SongMenu(song)) }, tint = Night.moon)
            }
            PlayerCover(ui, Modifier.weight(1f))
            Row(Modifier.fillMaxWidth().padding(top = 20.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(song.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.headlineSmall)
                    val artist = song.artistId?.let { Collection(it, song.artist, "Artist", null, Collection.Kind.ARTIST) }
                    Text(song.artist, Modifier.clickable(artist != null, "Go to artist") { artist?.let { luna.open(Page.Details(it)) } }.padding(vertical = 6.dp), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge, color = Night.quiet)
                }
                LikeButton(song)
            }
            if (ui.error != null) Text(errorText(song), Modifier.fillMaxWidth().padding(top = 10.dp), color = Night.warning, style = MaterialTheme.typography.bodyMedium)
            SeekBar(ui, Modifier.padding(top = 12.dp))
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                IconAction(Icons.Rounded.Shuffle, "Shuffle what's next", ui::shuffleUpcoming)
                IconAction(Icons.Rounded.SkipPrevious, "Previous", ui::previous, Modifier.size(56.dp), Night.moon, 40.dp)
                PlayPause(ui, 40.dp, Modifier.size(76.dp).background(Night.purple, CircleShape), Color.White)
                IconAction(Icons.Rounded.SkipNext, "Next", ui::next, Modifier.size(56.dp), Night.moon, 40.dp)
                IconAction(
                    if (ui.repeat == Player.REPEAT_MODE_ONE) Icons.Rounded.RepeatOne else Icons.Rounded.Repeat,
                    when (ui.repeat) { Player.REPEAT_MODE_OFF -> "Repeat is off"; Player.REPEAT_MODE_ALL -> "Repeating the queue"; else -> "Repeating this song" },
                    ui::cycleRepeat, tint = if (ui.repeat == Player.REPEAT_MODE_OFF) Night.quiet else Night.lilac,
                )
            }
            Row(Modifier.fillMaxWidth().padding(top = 20.dp, bottom = 12.dp), Arrangement.SpaceBetween) {
                DownloadButton(song)
                SleepButton()
                IconAction(Icons.AutoMirrored.Rounded.QueueMusic, "Queue", { queueOpen = true }, tint = Night.moon)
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

/** How far down, in pixels, the player must be pulled to close. */
private const val CLOSE_AFTER = 300f

/** The cover slides the way you skip, and swiping it skips. */
@Composable
private fun PlayerCover(ui: PlayerUi, modifier: Modifier) = BoxWithConstraints(modifier.fillMaxWidth(), Alignment.Center) {
    val size = minOf(maxWidth, maxHeight)
    var dragged by remember { mutableFloatStateOf(0f) }
    val scale by animateFloatAsState(if (ui.playing || ui.loading) 1f else 0.92f, spring(stiffness = Spring.StiffnessLow), label = "cover")
    AnimatedContent(
        ui.index to ui.song,
        Modifier.draggable(
            rememberDraggableState { dragged += it }, Orientation.Horizontal,
            onDragStarted = { dragged = 0f },
            onDragStopped = { if (dragged < -120) ui.next() else if (dragged > 120) ui.player.seekToPreviousMediaItem() },
        ).graphicsLayer { scaleX = scale; scaleY = scale },
        transitionSpec = {
            val direction = if (targetState.first >= initialState.first) 1 else -1
            (slideInHorizontally(tween(280)) { it * direction } + fadeIn(tween(200))) togetherWith (slideOutHorizontally(tween(280)) { -it * direction } + fadeOut(tween(200)))
        },
        contentKey = { it.second?.id }, label = "song",
    ) { (_, song) -> Cover(song?.artwork, size, shape = RoundedCornerShape(24.dp)) }
}

@Composable
fun PlayPause(ui: PlayerUi, size: Dp, modifier: Modifier, tint: Color) = IconButton(ui::toggle, modifier) {
    if (ui.loading) {
        CircularProgressIndicator(Modifier.size(size * 0.8f), tint, 3.dp)
    } else {
        AnimatedContent(ui.playing, transitionSpec = { (scaleIn(tween(160), 0.6f) + fadeIn(tween(160))) togetherWith (scaleOut(tween(120), 0.6f) + fadeOut(tween(120))) }, label = "play") {
            Icon(if (it) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, if (it) "Pause" else if (ui.error != null) "Try again" else "Play", Modifier.size(size), tint)
        }
    }
}

@Composable
private fun LikeButton(song: Song) {
    val liked = Library.liked.collectAsStateWithLifecycle().value.any { it.id == song.id }
    val pop by animateFloatAsState(if (liked) 1.12f else 1f, spring(Spring.DampingRatioMediumBouncy), label = "like")
    IconAction(
        if (liked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder, if (liked) "Remove from liked songs" else "Like",
        { Library.setLiked(song, !liked) }, Modifier.graphicsLayer { scaleX = pop; scaleY = pop }, if (liked) Night.lilac else Night.moon, 28.dp,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SleepButton() {
    val end by SleepTimer.endsAt.collectAsStateWithLifecycle()
    var open by remember { mutableStateOf(false) }
    val context = LocalContext.current
    TextButton({ open = true }) {
        Icon(Icons.Rounded.Bedtime, "Sleep timer", tint = if (end == null) Night.moon else Night.lilac)
        end?.let { Text("Until " + DateFormat.getTimeFormat(context).format(it), Modifier.padding(start = 8.dp), Night.lilac) }
    }
    if (open) ModalBottomSheet({ open = false }, containerColor = Night.card) {
        Text("Stop the music in", Modifier.padding(start = 24.dp, bottom = 8.dp), style = MaterialTheme.typography.titleLarge)
        Column(Modifier.verticalScroll(rememberScrollState()).navigationBarsPadding()) {
            listOf(15, 30, 45, 60, 90).forEach { minutes ->
                ActionRow(Icons.Rounded.Bedtime, "$minutes minutes") { SleepTimer.endsAt.value = System.currentTimeMillis() + minutes * 60_000L; open = false }
            }
            if (end != null) ActionRow(Icons.Rounded.Close, "Turn off") { SleepTimer.endsAt.value = null; open = false }
        }
    }
}

@Composable
private fun DownloadButton(song: Song) {
    val context = LocalContext.current
    val download = Downloads.songs.collectAsStateWithLifecycle().value[song.id]
    when (download?.state) {
        null, SongDownload.State.FAILED -> IconAction(Icons.Rounded.Download, if (download == null) "Download" else "Download failed, try again", { Downloads.add(context, song) }, tint = if (download == null) Night.moon else Night.warning)
        SongDownload.State.DONE -> IconAction(Icons.Rounded.DownloadDone, "Downloaded", {}, tint = Night.lilac)
        else -> Box(Modifier.size(48.dp), Alignment.Center) { CircularProgressIndicator({ download.percent / 100f }, Modifier.size(24.dp), Night.lilac, 3.dp, Night.deepPurple) }
    }
}

/** Kept separate so the ticking position redraws only this part. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SeekBar(ui: PlayerUi, modifier: Modifier) {
    val position = rememberPosition(ui)
    var dragged by remember { mutableStateOf<Float?>(null) }
    val duration = ui.player.duration.takeIf { it > 0 } // unknown until the song loads
    val at = dragged?.let { (it * (duration ?: 0)).toLong() } ?: position
    val colors = SliderDefaults.colors(thumbColor = Night.moon, activeTrackColor = Night.lilac, inactiveTrackColor = Night.moon.copy(alpha = 0.16f))
    Column(modifier) {
        val slider = remember { SliderState() }
        slider.value = dragged ?: if (duration == null) 0f else (position.toFloat() / duration).coerceIn(0f, 1f)
        Slider(
            slider,
            onValueChange = { dragged = it },
            enabled = duration != null,
            onValueChangeFinished = {
                dragged?.let { ui.player.seekTo((it * (duration ?: 0)).toLong()) }
                dragged = null
            },
            thumb = { Box(Modifier.size(14.dp).background(Night.moon, CircleShape)) },
            track = { SliderDefaults.Track(it, Modifier.height(4.dp), colors = colors, thumbTrackGapSize = 0.dp, drawStopIndicator = {}) },
        )
        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
            Text(DateUtils.formatElapsedTime(at / 1000), style = MaterialTheme.typography.bodySmall, color = Night.quiet)
            Text(duration?.let { DateUtils.formatElapsedTime(it / 1000) } ?: "", style = MaterialTheme.typography.bodySmall, color = Night.quiet)
        }
    }
}

/** The queue as it looks while a song is being dragged. The player is only told once the song is dropped. */
private class Reorder(songs: List<Song>) {
    /** Each song with its place in the real queue. */
    val order = mutableStateListOf<IndexedValue<Song>>().apply { addAll(songs.withIndex()) }
    var dragged by mutableStateOf<Int?>(null)
    var offset by mutableFloatStateOf(0f)

    fun drag(by: Float, list: LazyListState) {
        offset += by
        val shown = list.layoutInfo.visibleItemsInfo
        val own = shown.find { it.key == dragged } ?: return
        val middle = own.offset + offset + own.size / 2
        val over = shown.find { it.key != own.key && middle.toInt() in it.offset..it.offset + it.size } ?: return
        order.add(over.index, order.removeAt(own.index))
        offset += own.offset - over.offset
    }

    fun drop(player: Player) {
        val from = dragged ?: return
        dragged = null
        offset = 0f
        player.moveMediaItem(from, order.indexOfFirst { it.index == from })
    }
}

// shortcut: a song can only be dragged as far as the screen shows, scroll at the edges if long queues need it
@Composable
private fun Queue(ui: PlayerUi) {
    val list = rememberLazyListState(ui.index)
    val reorder = remember(ui.queue) { Reorder(ui.queue) }
    val now by rememberUpdatedState(reorder)
    Text("Queue", Modifier.padding(start = 20.dp, bottom = 12.dp), style = MaterialTheme.typography.titleLarge)
    LazyColumn(state = list, contentPadding = WindowInsets.navigationBars.asPaddingValues()) {
        items(reorder.order, key = { it.index }) { (index, song) ->
            val dragging = reorder.dragged == index
            Row(
                (if (dragging) Modifier.zIndex(1f).graphicsLayer { translationY = reorder.offset }.background(Night.raised) else Modifier.animateItem()),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SongRow(song, { ui.playAt(index) }, Modifier.weight(1f), SongMenu(song, queueIndex = index), index == ui.index)
                // The song's menu has Move up and Move down for screen readers.
                Icon(Icons.Rounded.DragHandle, null, Modifier.pointerInput(index) {
                    detectVerticalDragGestures({ now.dragged = index }, { now.drop(ui.player) }, { now.drop(ui.player) }) { _, by -> now.drag(by, list) }
                }.padding(12.dp), Night.quiet)
            }
        }
    }
}
