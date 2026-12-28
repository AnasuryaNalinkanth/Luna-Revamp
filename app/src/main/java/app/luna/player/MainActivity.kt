package app.luna.player

import android.content.ComponentName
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.metrolist.innertubex.pages.SongItem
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
        setContent { MaterialTheme(LunaColors) { Surface(Modifier.fillMaxSize()) { TestScreen() } } }
    }
}

/** Plain on purpose: this screen only proves that search and streaming work. The real design comes later. */
@Composable
private fun TestScreen() {
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    val player = rememberPlayer()
    var query by remember { mutableStateOf("") }
    var songs by remember { mutableStateOf(emptyList<SongItem>()) }
    var message by remember { mutableStateOf<String?>(null) }
    var searching by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) { runCatching { YouTube.prewarm() } }

    fun search() {
        if (query.isBlank() || searching) return
        focus.clearFocus() // also keeps the keyboard closed when returning to the app
        scope.launch {
            searching = true
            message = null
            try {
                songs = YouTube.searchSongs(query)
                if (songs.isEmpty()) message = "No songs found"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message = "Search failed: ${e.message}"
            }
            searching = false
        }
    }

    // Focusable so focus returns here, not to the search box, when the app comes back to the front.
    Column(Modifier.safeDrawingPadding().focusable()) {
        OutlinedTextField(
            query, { query = it }, Modifier.fillMaxWidth().padding(16.dp),
            label = { Text("Search songs") }, singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { search() }),
        )
        if (searching) LinearProgressIndicator(Modifier.fillMaxWidth())
        message?.let { Text(it, Modifier.padding(16.dp)) }
        LazyColumn(Modifier.weight(1f)) {
            itemsIndexed(songs) { index, song ->
                ListItem(
                    headlineContent = { Text(song.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    supportingContent = { Text(song.artists.joinToString { it.name }, maxLines = 1) },
                    modifier = Modifier.clickable(enabled = player != null) {
                        player?.run {
                            setMediaItems(songs.map(::mediaItem), index, 0)
                            prepare()
                            play()
                        }
                    },
                )
            }
        }
        player?.let { PlayerBar(it) }
    }
}

private fun mediaItem(song: SongItem) = MediaItem.Builder()
    .setMediaId(song.id)
    .setUri("luna:${song.id}")
    .setMediaMetadata(
        MediaMetadata.Builder().setTitle(song.title).setArtist(song.artists.joinToString { it.name }).build(),
    ).build()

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

    DisposableEffect(player) {
        var waitingSince = 0L
        val listener = object : Player.Listener {
            override fun onMediaMetadataChanged(mediaMetadata: MediaMetadata) { title = mediaMetadata.title }
            override fun onPlaybackStateChanged(playbackState: Int) {
                state = playbackState
                if (playbackState == Player.STATE_BUFFERING) waitingSince = SystemClock.elapsedRealtime()
            }
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                playing = isPlaying
                if (isPlaying && waitingSince > 0) {
                    Log.i("LunaPlayer", "sound after ${SystemClock.elapsedRealtime() - waitingSince} ms")
                    waitingSince = 0
                }
            }
            override fun onPlayerErrorChanged(e: PlaybackException?) { error = e }
        }
        player.addListener(listener)
        onDispose { player.removeListener(listener) }
    }
    if (title == null) return

    Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.fillMaxWidth().padding(16.dp)) {
            Text(title.toString(), maxLines = 1, overflow = TextOverflow.Ellipsis)
            error?.let { Text("Couldn't play this song: ${it.cause?.message ?: it.errorCodeName}", color = MaterialTheme.colorScheme.error) }
            SeekBar(player, playing)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                TextButton({ player.seekToPrevious() }) { Text("Previous") }
                Button({
                    if (error != null) player.prepare()
                    if (playing) player.pause() else player.play()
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
