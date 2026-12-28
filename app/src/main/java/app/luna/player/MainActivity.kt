package app.luna.player

import android.content.ComponentName
import android.content.Context
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private val LunaColors = darkColorScheme(
    primary = Color(0xFF6C3CE1),
    onPrimary = Color.White,
    background = Color.Black,
    surface = Color.Black,
    surfaceContainer = Color(0xFF121212),
)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) Downloads.resume(this)
        setContent { MaterialTheme(LunaColors) { Surface(Modifier.fillMaxSize()) { TestScreen() } } }
    }
}

/** Plain on purpose: these screens only prove that the parts work. The real design comes later. */
@Composable
private fun TestScreen() {
    val player = rememberPlayer()
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val downloads by Downloads.songs.collectAsStateWithLifecycle()
    val busy = downloads.values.any { it.state == SongDownload.State.DOWNLOADING }
    LaunchedEffect(busy) {
        while (busy) {
            delay(500)
            Downloads.refresh()
        }
    }

    // Focusable so focus returns here, not to the search box, when the app comes back to the front.
    Column(Modifier.safeDrawingPadding().focusable()) {
        PrimaryTabRow(tab) {
            listOf("Search", "Queue", "Downloads").forEachIndexed { index, name ->
                Tab(tab == index, { tab = index }, text = { Text(name) })
            }
        }
        Box(Modifier.weight(1f)) {
            // Search stays in place so its results are still there after a look at the queue.
            val results = remember { mutableStateOf(emptyList<Song>()) }
            val query = rememberSaveable { mutableStateOf("") }
            when (tab) {
                0 -> SearchTab(player, downloads, query, results)
                1 -> player?.let { QueueTab(it, downloads) }
                else -> DownloadsTab(player, downloads.values.toList())
            }
        }
        player?.let { PlayerBar(it) }
    }
}

@Composable
private fun SearchTab(
    player: Player?,
    downloads: Map<String, SongDownload>,
    queryState: MutableState<String>,
    results: MutableState<List<Song>>,
) {
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    var query by queryState
    var message by remember { mutableStateOf<String?>(null) }
    var searching by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        try {
            YouTube.prewarm()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Only a head start. A real problem shows up when searching or playing.
        }
    }

    fun search() {
        if (query.isBlank() || searching) return
        focus.clearFocus() // also keeps the keyboard closed when returning to the app
        scope.launch {
            searching = true
            message = null
            try {
                results.value = YouTube.searchSongs(query)
                if (results.value.isEmpty()) message = "No songs found"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message = "Search failed: ${e.message}"
            }
            searching = false
        }
    }

    Column {
        OutlinedTextField(
            query, { query = it }, Modifier.fillMaxWidth().padding(16.dp),
            label = { Text("Search songs") }, singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { search() }),
        )
        if (searching) LinearProgressIndicator(Modifier.fillMaxWidth())
        message?.let { Text(it, Modifier.padding(16.dp)) }
        LazyColumn {
            // Playing one result starts a queue of similar songs, not the other search results.
            items(results.value) { song ->
                SongRow(song, downloads[song.id], player, onClick = { player?.playSongs(listOf(song), 0) })
            }
        }
    }
}

@Composable
private fun QueueTab(player: Player, downloads: Map<String, SongDownload>) {
    var songs by remember { mutableStateOf(player.queue()) }
    var current by remember { mutableIntStateOf(player.currentMediaItemIndex) }
    var repeat by remember { mutableIntStateOf(player.repeatMode) }
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) {
                if (events.contains(Player.EVENT_TIMELINE_CHANGED)) songs = player.queue()
                current = player.currentMediaItemIndex
                repeat = player.repeatMode
            }
        }
        player.addListener(listener)
        onDispose { player.removeListener(listener) }
    }

    Column {
        Row(Modifier.padding(horizontal = 8.dp)) {
            TextButton({ player.shuffleUpcoming() }, enabled = songs.size - current > 2) { Text("Shuffle") }
            TextButton({
                player.repeatMode = when (repeat) {
                    Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
                    Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
                    else -> Player.REPEAT_MODE_OFF
                }
            }) {
                Text("Repeat: " + when (repeat) { Player.REPEAT_MODE_OFF -> "off"; Player.REPEAT_MODE_ALL -> "all"; else -> "one" })
            }
            val autoSkip by BrokenSongs.autoSkip.collectAsStateWithLifecycle()
            TextButton({ BrokenSongs.setAutoSkip(!autoSkip) }) { Text("Skip broken: " + if (autoSkip) "on" else "off") }
        }
        if (songs.isEmpty()) Text("Nothing queued yet", Modifier.padding(16.dp))
        LazyColumn {
            itemsIndexed(songs) { index, song ->
                SongRow(
                    song, downloads[song.id], player,
                    onClick = {
                        player.seekToDefaultPosition(index)
                        player.prepare()
                        player.play()
                    },
                    playing = index == current,
                    queueActions = buildList {
                        if (index > 0) add("Move up" to { player.moveMediaItem(index, index - 1) })
                        if (index < songs.lastIndex) add("Move down" to { player.moveMediaItem(index, index + 1) })
                        add("Remove from queue" to { player.removeMediaItem(index) })
                    },
                )
            }
        }
    }
}

@Composable
private fun DownloadsTab(player: Player?, downloads: List<SongDownload>) {
    if (downloads.isEmpty()) Text("No downloads yet", Modifier.padding(16.dp))
    val done = downloads.filter { it.state == SongDownload.State.DONE }.map { it.song }
    LazyColumn {
        items(downloads, key = { it.song.id }) { download ->
            SongRow(
                download.song, download, player,
                onClick = done.indexOf(download.song).takeIf { it >= 0 }?.let { { player?.playSongs(done, it) } },
            )
        }
    }
}

@Composable
private fun SongRow(
    song: Song,
    download: SongDownload?,
    player: Player?,
    onClick: (() -> Unit)?,
    playing: Boolean = false,
    queueActions: List<Pair<String, () -> Unit>> = emptyList(),
) {
    val context = LocalContext.current
    var open by remember { mutableStateOf(false) }
    var fixing by remember { mutableStateOf(false) }
    val fixes by BrokenSongs.fixes.collectAsStateWithLifecycle()
    val failed by BrokenSongs.failed.collectAsStateWithLifecycle()
    val problem = failed[song.id]?.let { "Didn't play: $it" } ?: if (song.id in fixes) "Fixed" else null
    val status = when (download?.state) {
        null -> null
        SongDownload.State.WAITING -> if (download.percent > 0) "Paused at ${download.percent}%" else "Waiting to download"
        SongDownload.State.DOWNLOADING -> "Downloading ${download.percent}%"
        SongDownload.State.DONE -> "Downloaded"
        SongDownload.State.FAILED -> "Download failed"
    }
    val actions = queueActions + buildList {
        if (player != null && queueActions.isEmpty()) {
            add("Play next" to { player.addMediaItem(player.currentMediaItemIndex + 1, song.toMediaItem()) })
            add("Add to queue" to { player.addMediaItem(song.toMediaItem()) })
        }
        when (download?.state) {
            null -> add("Download" to { Downloads.add(context, song) })
            SongDownload.State.FAILED -> {
                add("Retry download" to { Downloads.add(context, song) })
                add("Remove download" to { Downloads.remove(context, song.id) })
            }
            SongDownload.State.DONE -> add("Remove download" to { Downloads.remove(context, song.id) })
            else -> add("Cancel download" to { Downloads.remove(context, song.id) })
        }
        add("Fix song" to { fixing = true })
        if (song.id in fixes) add("Use original version" to { applyFix(context, player, song, download, null) })
    }
    if (fixing) {
        FixDialog(song, fixes[song.id], onDismiss = { fixing = false }) {
            fixing = false
            applyFix(context, player, song, download, it.id)
        }
    }
    ListItem(
        headlineContent = {
            Text(
                song.title, maxLines = 1, overflow = TextOverflow.Ellipsis,
                color = if (playing) MaterialTheme.colorScheme.primary else Color.Unspecified,
            )
        },
        supportingContent = { Text(listOfNotNull(problem, song.artist, status).joinToString(" · "), maxLines = 1, overflow = TextOverflow.Ellipsis) },
        trailingContent = {
            Box {
                TextButton({ open = true }, Modifier.semantics { contentDescription = "Options for ${song.title}" }) { Text("⋮") }
                DropdownMenu(open, { open = false }) {
                    actions.forEach { (name, action) ->
                        DropdownMenuItem({ Text(name) }, {
                            open = false
                            action()
                        })
                    }
                }
            }
        },
        modifier = if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier,
    )
}

/** Other versions of a song to play in its place. The listener picks, because a wrong guess could be a cover or a live take. */
@Composable
private fun FixDialog(song: Song, currentFix: String?, onDismiss: () -> Unit, onPick: (Song) -> Unit) {
    var versions by remember { mutableStateOf<List<Song>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(song.id) {
        try {
            versions = YouTube.searchSongs("${song.title} ${song.artist}").filter { it.id != song.id && it.id != currentFix }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = "Search failed: ${e.message}"
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onDismiss) { Text("Cancel") } },
        title = { Text("Play another version") },
        text = {
            val found = versions
            when {
                error != null -> Text(error!!)
                found == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                found.isEmpty() -> Text("No other versions found")
                else -> LazyColumn {
                    items(found) { version ->
                        ListItem(
                            headlineContent = { Text(version.title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                            supportingContent = { Text(version.artist, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            modifier = Modifier.clickable { onPick(version) },
                        )
                    }
                }
            }
        },
    )
}

/** Saves the fix, then rebuilds everything that still has the old address: the queue and any download. */
private fun applyFix(context: Context, player: Player?, song: Song, download: SongDownload?, videoId: String?) {
    BrokenSongs.fix(song.id, videoId)
    if (player != null) {
        val playing = player.currentMediaItem?.mediaId == song.id
        for (index in 0 until player.mediaItemCount) {
            if (player.getMediaItemAt(index).mediaId == song.id) player.replaceMediaItem(index, song.toMediaItem())
        }
        if (playing) {
            player.prepare()
            player.play()
        }
    }
    if (download != null) {
        Downloads.remove(context, song.id)
        Downloads.add(context, song)
    }
}

private fun Player.queue() = List(mediaItemCount) { getMediaItemAt(it).toSong() }

/** Starts a fresh queue. Shuffle and repeat belonged to the old one. */
private fun Player.playSongs(songs: List<Song>, index: Int) {
    repeatMode = Player.REPEAT_MODE_OFF
    setMediaItems(songs.map(Song::toMediaItem), index, 0)
    prepare()
    play()
}

/** Reorders the queue itself, so what the queue shows is what plays. */
private fun Player.shuffleUpcoming() {
    val next = currentMediaItemIndex + 1
    replaceMediaItems(next, mediaItemCount, (next until mediaItemCount).map(::getMediaItemAt).shuffled())
}

@Composable
private fun rememberPlayer(): Player? {
    val context = LocalContext.current
    var player by remember { mutableStateOf<Player?>(null) }
    DisposableEffect(Unit) {
        val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
        val future = MediaController.Builder(context, token).buildAsync()
        future.addListener({ player = runCatching { future.get() }.getOrNull() }, context.mainExecutor)
        onDispose { MediaController.releaseFuture(future) }
    }
    return player
}

@Composable
private fun PlayerBar(player: Player) {
    var title by remember { mutableStateOf(player.mediaMetadata.title) }
    var playing by remember { mutableStateOf(player.isPlaying) }
    var state by remember { mutableIntStateOf(player.playbackState) }
    var error by remember { mutableStateOf<PlaybackException?>(player.playerError) }
    val failed by BrokenSongs.failed.collectAsStateWithLifecycle()

    DisposableEffect(player) {
        var waitingSince = 0L
        val listener = object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) {
                title = player.mediaMetadata.title
                playing = player.isPlaying
                error = player.playerError
                if (state != player.playbackState) {
                    state = player.playbackState
                    if (state == Player.STATE_BUFFERING) waitingSince = SystemClock.elapsedRealtime()
                }
                if (playing && waitingSince > 0) {
                    Log.i("LunaPlayer", "sound after ${SystemClock.elapsedRealtime() - waitingSince} ms")
                    waitingSince = 0
                }
            }
        }
        player.addListener(listener)
        onDispose { player.removeListener(listener) }
    }
    if (title == null) return

    Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.fillMaxWidth().padding(16.dp)) {
            Text(title.toString(), maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (error != null) {
                val reason = failed[player.currentMediaItem?.mediaId]
                Text(reason?.let { "Couldn't play this song: $it" } ?: "No internet connection", color = MaterialTheme.colorScheme.error)
            }
            SeekBar(player, playing)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                TextButton({ player.seekToPrevious() }) { Text("Previous") }
                Button({
                    if (playing) {
                        player.pause()
                    } else {
                        if (state == Player.STATE_IDLE) player.prepare() // after an error, or a queue restored at launch
                        if (state == Player.STATE_ENDED) player.seekToDefaultPosition()
                        player.play()
                    }
                }) {
                    Text(if (error != null) "Retry" else if (playing) "Pause" else if (state == Player.STATE_BUFFERING) "Loading" else "Play")
                }
                TextButton({ player.seekToNext() }) { Text("Next") }
            }
        }
    }
}

/** Kept separate so the ticking position redraws only the slider. */
@Composable
private fun SeekBar(player: Player, playing: Boolean) {
    var position by remember { mutableLongStateOf(player.currentPosition) }
    var dragged by remember { mutableStateOf<Float?>(null) }
    LaunchedEffect(player, playing) {
        do {
            position = player.currentPosition
            delay(500)
        } while (playing)
    }
    val duration = player.duration.takeIf { it > 0 } ?: Long.MAX_VALUE // unknown until the song loads
    Slider(
        value = dragged ?: (position.toFloat() / duration).coerceIn(0f, 1f),
        onValueChange = { dragged = it },
        enabled = duration != Long.MAX_VALUE,
        onValueChangeFinished = {
            dragged?.let { position = (it * duration).toLong(); player.seekTo(position) }
            dragged = null
        },
    )
}
