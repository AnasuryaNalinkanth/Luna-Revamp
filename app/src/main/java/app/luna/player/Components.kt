package app.luna.player

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import android.util.LruCache
import coil3.compose.AsyncImage
import coil3.memory.MemoryCache
import coil3.request.ImageRequest
import coil3.request.crossfade
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

private val sizeInAddress = Regex("=(w\\d+-h\\d+|s\\d+)")

/** Where Coil has each cover that was shown last, in any size. A larger one starts from it instead of from nothing. */
private val shown = LruCache<String, MemoryCache.Key>(100)

/** YouTube Music serves covers at the size asked for in the address. */
internal fun coverAt(url: String, pixels: Int) = url.replace(sizeInAddress, "=w$pixels-h$pixels")

internal fun coverWidth(url: String) = sizeInAddress.find(url)?.value?.dropWhile { !it.isDigit() }?.takeWhile { it.isDigit() }?.toInt()

/** The cover in every list row. */
val ROW_COVER = 56.dp

/** Every cover in Luna: loaded at the size it is shown, with a moon while there is none. */
@Composable
fun Cover(url: String?, size: Dp, modifier: Modifier = Modifier, shape: Shape = RoundedCornerShape(Corner.small), height: Dp = size) {
    val pixels = with(LocalDensity.current) { maxOf(size, height).roundToPx() }
    Box(modifier.size(size, height).clip(shape).background(Night.raised), Alignment.Center) {
        Icon(Icons.Rounded.Bedtime, null, Modifier.size(size / 3), Night.deepPurple)
        if (url != null) {
            var unreachable by remember(url) { mutableStateOf(false) }
            val before = remember(url) { shown[coverAt(url, 0)] }
            AsyncImage(
                ImageRequest.Builder(LocalContext.current).data(coverAt(url, if (unreachable) KEPT_COVER else pixels)).placeholderMemoryCacheKey(before).crossfade(200).build(),
                null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop, onSuccess = { done -> done.result.memoryCacheKey?.let { shown.put(coverAt(url, 0), it) } }, onError = { unreachable = true },
            )
        }
    }
}

/** The listener's own picture, or a person when signed out. */
@Composable
fun Avatar(size: Dp) {
    val profile by Account.profile.collectAsStateWithLifecycle()
    Box(Modifier.size(size).clip(CircleShape).background(Night.raised), Alignment.Center) {
        Icon(Icons.Rounded.Person, null, Modifier.size(size * 0.65f), Night.moon)
        profile?.photo?.let { AsyncImage(coverAt(it, with(LocalDensity.current) { size.roundToPx() }), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
    }
}

@Composable
fun IconAction(icon: ImageVector, label: String, onClick: () -> Unit, modifier: Modifier = Modifier, tint: Color = Night.quiet, size: Dp = 24.dp, enabled: Boolean = true) =
    IconButton(onClick, modifier, enabled) { Icon(icon, label, Modifier.size(size), if (enabled) tint else tint.copy(alpha = 0.3f)) }

/** One of a few things to show, as a pill. */
@Composable
fun Choice(name: String, chosen: Boolean, onClick: () -> Unit) = FilterChip(
    chosen, onClick, { Text(name, style = MaterialTheme.typography.labelLarge) }, Modifier.height(44.dp), shape = CircleShape, border = null,
    colors = FilterChipDefaults.filterChipColors(
        containerColor = Night.raised, labelColor = Night.moon, selectedContainerColor = Night.moon, selectedLabelColor = Night.sky,
    ),
)

@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) =
    Text(text, modifier.padding(start = Space.edge, end = Space.edge, top = Space.section, bottom = Space.medium), style = MaterialTheme.typography.titleLarge)

/** One song in any list. Tapping plays it, holding it or tapping the dots opens its menu, and pulling it right queues it. */
@Composable
fun SongRow(song: Song, onClick: () -> Unit, modifier: Modifier = Modifier, menu: SongMenu = SongMenu(song), current: Boolean? = null, note: String? = null) {
    val luna = LocalLuna.current
    val downloads by Downloads.songs.collectAsStateWithLifecycle()
    val failed by BrokenSongs.failed.collectAsStateWithLifecycle()
    val download = downloads[song.id]
    val playing = current ?: (luna.player?.song?.id == song.id)
    PullToQueue(song, menu.queueIndex == null, modifier) { pull -> Row(
        pull.fillMaxWidth().combinedClickable(onLongClick = { luna.showMenu(menu) }, onClick = onClick)
            .padding(start = Space.edge, end = Space.small, top = Space.small, bottom = Space.small),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Cover(song.artwork, ROW_COVER)
        Column(Modifier.weight(1f).padding(horizontal = Space.medium), Arrangement.spacedBy(Space.tiny)) {
            Text(
                song.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge,
                color = if (playing) Night.lilac else Night.moon,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                val problem = failed[song.id]
                if (problem == null) DownloadMark(download)
                Text(
                    if (problem != null) "Didn't play: $problem" else listOfNotNull(note, song.artist).joinToString(" · "),
                    maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall,
                    color = if (problem != null) Night.warning else Night.quiet,
                )
            }
        }
        IconAction(Icons.Rounded.MoreVert, "Options for ${song.title}", { luna.showMenu(menu) })
    } }
}

@Composable
private fun PullToQueue(song: Song, enabled: Boolean, modifier: Modifier, row: @Composable (Modifier) -> Unit) {
    val luna = LocalLuna.current
    val scope = rememberCoroutineScope()
    val touch = LocalHapticFeedback.current
    val pulled = remember { Animatable(0f) }
    val enough = with(LocalDensity.current) { 72.dp.toPx() }
    val drag = rememberDraggableState { by ->
        val to = (pulled.value + by).coerceIn(0f, enough * 1.3f)
        if (pulled.value < enough && to >= enough) touch.performHapticFeedback(HapticFeedbackType.LongPress)
        scope.launch { pulled.snapTo(to) }
    }
    Box(modifier.fillMaxWidth().draggable(drag, Orientation.Horizontal, enabled, onDragStopped = {
        if (pulled.value >= enough) luna.queue(song)
        pulled.animateTo(0f)
    }), Alignment.CenterStart) {
        if (pulled.value > 0) Icon(Icons.AutoMirrored.Rounded.QueueMusic, null, Modifier.padding(start = Space.edge).alpha((pulled.value / enough).coerceAtMost(1f)), Night.lilac)
        row(Modifier.offset { IntOffset(pulled.value.roundToInt(), 0) })
    }
}

@Composable
private fun DownloadMark(download: SongDownload?) {
    val mark = Modifier.padding(end = Space.tiny).size(14.dp)
    when (download?.state) {
        null -> {}
        SongDownload.State.DONE -> Icon(Icons.Rounded.DownloadDone, "Downloaded", mark, Night.lilac)
        SongDownload.State.FAILED -> Icon(Icons.Rounded.ErrorOutline, "Download failed", mark, Night.warning)
        else -> CircularProgressIndicator({ download.percent / 100f }, mark, Night.lilac, 2.dp, Night.deepPurple)
    }
}

/** A sideways row of covers. */
@Composable
fun ShelfRow(shelf: Shelf, width: Dp = 148.dp) {
    val luna = LocalLuna.current
    if (shelf.items.isEmpty()) return
    SectionTitle(shelf.title)
    LazyRow(contentPadding = PaddingValues(horizontal = Space.edge), horizontalArrangement = Arrangement.spacedBy(Space.medium)) {
        items(shelf.items) { item ->
            MusicCard(item, width) {
                when (item) {
                    is Song -> luna.player?.play(listOf(item))
                    is Collection -> luna.open(Page.Details(item))
                }
            }
        }
    }
}

@Composable
fun MusicCard(item: MusicItem, width: Dp, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val luna = LocalLuna.current
    val large = width > 200.dp
    val corner = if (large) Corner.large else Corner.medium
    val round = item is Collection && item.kind == Collection.Kind.ARTIST
    Column(
        modifier.width(width).clip(RoundedCornerShape(corner, corner, 4.dp, 4.dp)) // off grid: rounder at the bottom would cut into the text
            .combinedClickable(onLongClick = { if (item is Song) luna.showMenu(SongMenu(item)) }, onClick = onClick),
        horizontalAlignment = if (round) Alignment.CenterHorizontally else Alignment.Start,
    ) {
        Cover(item.artwork, width, shape = if (round) CircleShape else RoundedCornerShape(corner))
        Text(
            item.title, Modifier.padding(top = Space.medium), maxLines = 1, overflow = TextOverflow.Ellipsis,
            style = if (large) MaterialTheme.typography.titleLarge else MaterialTheme.typography.labelLarge,
        )
        Text(
            item.subtitle, Modifier.padding(top = Space.tiny, bottom = Space.tiny), maxLines = 1, overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.bodySmall, color = Night.quiet,
        )
    }
}

fun LazyListScope.songs(songs: List<Song>, menu: (Song) -> SongMenu = { SongMenu(it) }) =
    itemsIndexed(songs, key = { _, song -> song.id }) { index, song ->
        val luna = LocalLuna.current
        SongRow(song, { luna.player?.play(songs, index) }, Modifier.animateItem(), menu(song))
    }

/** The big round Play with Shuffle beside it. */
@Composable
fun PlayButtons(songs: List<Song>, modifier: Modifier = Modifier, playlist: Long? = null) {
    val luna = LocalLuna.current
    Row(modifier, Arrangement.spacedBy(Space.medium), Alignment.CenterVertically) {
        FilledIconButton({ luna.player?.play(songs, playlist = playlist) }, Modifier.size(56.dp), songs.isNotEmpty(), colors = IconButtonDefaults.filledIconButtonColors(Night.purple, Night.moon)) {
            Icon(Icons.Rounded.PlayArrow, "Play all", Modifier.size(32.dp))
        }
        FilledTonalIconButton({ luna.player?.play(songs.shuffled(), playlist = playlist) }, Modifier.size(48.dp), songs.isNotEmpty()) {
            Icon(Icons.Rounded.Shuffle, "Shuffle all")
        }
    }
}

@Composable
fun Message(icon: ImageVector, title: String, text: String, modifier: Modifier = Modifier, action: String? = null, onAction: () -> Unit = {}) = Column(
    modifier.fillMaxWidth().padding(horizontal = Space.section, vertical = Space.section),
    Arrangement.spacedBy(Space.medium), Alignment.CenterHorizontally,
) {
    Icon(icon, null, Modifier.size(44.dp), Night.lilac)
    Text(title, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
    Text(text, style = MaterialTheme.typography.bodyMedium, color = Night.quiet, textAlign = TextAlign.Center)
    if (action != null) Button(onAction, Modifier.padding(top = Space.small)) { Text(action) }
}

sealed interface Loaded<out T> {
    data object Loading : Loaded<Nothing>
    data class Done<T>(val value: T) : Loaded<T>
    data class Failed(val offline: Boolean, val retry: () -> Unit) : Loaded<Nothing>
}

/** Loads something from YouTube once per [key], and keeps it until Luna closes so that going back is instant. */
@Composable
fun <T : Any> rememberLoaded(key: Any, load: suspend () -> T): Loaded<T> {
    var attempt by remember(key) { mutableIntStateOf(0) }
    @Suppress("UNCHECKED_CAST")
    val state = remember(key, attempt) { mutableStateOf(pages[key]?.let { Loaded.Done(it as T) } ?: Loaded.Loading) }
    LaunchedEffect(key, attempt) {
        if (state.value is Loaded.Done) return@LaunchedEffect
        state.value = try {
            Loaded.Done(load().also { pages[key] = it })
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Loaded.Failed(isConnectionFailure(e)) { attempt++ }
        }
    }
    return state.value
}

private val pages = mutableMapOf<Any, Any>() // main thread only

@Composable
fun LoadFailed(failure: Loaded.Failed, modifier: Modifier = Modifier) = Message(
    if (failure.offline) Icons.Rounded.CloudOff else Icons.Rounded.ErrorOutline,
    if (failure.offline) "You're offline" else "That didn't load",
    if (failure.offline) "Your downloads still play from the Library." else "YouTube Music didn't answer as expected.",
    modifier, "Try again", failure.retry,
)

/** Purple light passing over a placeholder. Only redraws, never lays out again. */
@Composable
fun Modifier.shimmer(shape: Shape = RoundedCornerShape(Corner.small)): Modifier {
    val glow = rememberInfiniteTransition().animateFloat(0.25f, 0.6f, infiniteRepeatable(tween(1100), RepeatMode.Reverse))
    return clip(shape).drawBehind { drawRect(Night.deepPurple, alpha = glow.value) }
}

@Composable
fun SongRowsPlaceholder(count: Int = 6) = Column {
    repeat(count) {
        Row(Modifier.padding(horizontal = Space.edge, vertical = Space.small), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(ROW_COVER).shimmer())
            Column(Modifier.padding(start = Space.medium), Arrangement.spacedBy(Space.small)) {
                Box(Modifier.size(170.dp, 14.dp).shimmer())
                Box(Modifier.size(110.dp, 12.dp).shimmer())
            }
        }
    }
}

@Composable
fun ShelvesPlaceholder() = Column {
    repeat(2) {
        Box(Modifier.padding(start = Space.edge, top = Space.section, bottom = Space.medium).size(150.dp, 20.dp).shimmer())
        Row(Modifier.padding(start = Space.edge), Arrangement.spacedBy(Space.medium)) {
            repeat(2) { Box(Modifier.size(148.dp).shimmer(RoundedCornerShape(Corner.medium))) }
        }
    }
}

@Composable
fun NameDialog(title: String, name: String, action: String, onDismiss: () -> Unit, onDone: (String) -> Unit) {
    var text by remember { mutableStateOf(name) }
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { DialogButton(action, text.isNotBlank()) { onDone(text.trim()); onDismiss() } },
        dismissButton = { DialogButton("Cancel", onClick = onDismiss) },
        title = { Text(title) },
        text = { OutlinedTextField(text, { text = it }, label = { Text("Name") }, singleLine = true) },
    )
}

/** In lilac, because Luna's purple is too dark to read as text. */
@Composable
fun DialogButton(text: String, enabled: Boolean = true, onClick: () -> Unit) =
    TextButton(onClick, enabled = enabled, colors = ButtonDefaults.textButtonColors(contentColor = Night.lilac)) { Text(text) }
