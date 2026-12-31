package app.luna.player

import android.content.ComponentName
import androidx.core.content.ContextCompat
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import kotlinx.coroutines.delay

/** What the screens see of the player. It only mirrors: the queue belongs to the player in [PlaybackService]. */
class PlayerUi(val player: Player) {
    var queue by mutableStateOf(emptyList<Song>())
        private set
    var index by mutableIntStateOf(0)
        private set
    var playing by mutableStateOf(false)
        private set
    var loading by mutableStateOf(false)
        private set
    var repeat by mutableIntStateOf(Player.REPEAT_MODE_OFF)
        private set
    var error by mutableStateOf<PlaybackException?>(null)
        private set
    /** Goes up with every jump to another place, which a paused player says nothing else about. */
    var jumps by mutableIntStateOf(0)
        private set
    val song get() = queue.getOrNull(index)

    init {
        read(true)
    }

    fun read(queueChanged: Boolean, jumped: Boolean = false) {
        if (jumped) jumps++
        if (queueChanged) queue = List(player.mediaItemCount) { player.getMediaItemAt(it).toSong() }
        index = player.currentMediaItemIndex
        playing = player.isPlaying
        loading = player.playbackState == Player.STATE_BUFFERING && player.playWhenReady
        repeat = player.repeatMode
        error = player.playerError
    }

    /** Starts a fresh queue. Shuffle and repeat belonged to the old one. */
    fun play(songs: List<Song>, index: Int = 0, playlist: Long? = null) {
        player.repeatMode = Player.REPEAT_MODE_OFF
        player.setMediaItems(songs.map { it.toMediaItem().from(playlist) }, index, 0)
        player.prepare()
        start()
    }

    /** Plays the last minute of a song, to hear how it goes into the next one. */
    fun playEnd(songs: List<Song>, index: Int, playlist: Long) {
        play(songs, index, playlist)
        player.addListener(object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) {
                val chosen = player.currentMediaItem?.mediaId == songs[index].id
                if (chosen && player.duration == C.TIME_UNSET) return // not known until the song has loaded
                player.removeListener(this)
                if (chosen) player.seekTo((player.duration - 60_000).coerceAtLeast(0))
            }
        })
    }

    fun toggle() {
        if (playing || loading) return player.pause()
        if (player.playbackState == Player.STATE_IDLE) player.prepare() // after an error, or a queue restored at launch
        if (player.playbackState == Player.STATE_ENDED) player.seekToDefaultPosition()
        start()
    }

    /** A player that refuses says so only here. Without this, a tap that does nothing would leave no trace in a report. */
    private fun start() = if (player.isCommandAvailable(Player.COMMAND_PLAY_PAUSE)) player.play() else Log.w("LunaPlayer", "The player refused to play")

    fun playAt(index: Int) {
        player.seekToDefaultPosition(index)
        player.prepare()
        start()
    }

    fun next() {
        player.seekToNext()
        if (player.playbackState == Player.STATE_IDLE) player.prepare()
    }

    fun previous() {
        player.seekToPrevious()
        if (player.playbackState == Player.STATE_IDLE) player.prepare()
    }

    /** Reorders the queue itself, so what the queue shows is what plays. */
    fun shuffleUpcoming() {
        val next = player.currentMediaItemIndex + 1
        player.replaceMediaItems(next, player.mediaItemCount, (next until player.mediaItemCount).map(player::getMediaItemAt).shuffled())
    }

    /** A song the listener moved is theirs, so Luna no longer moves it to where it would mix better. */
    fun move(from: Int, to: Int) {
        player.moveMediaItem(from, to)
        val song = player.getMediaItemAt(to)
        if (song.isSuggested && to != player.currentMediaItemIndex) player.replaceMediaItem(to, song.suggested(false))
    }

    fun cycleRepeat() {
        player.repeatMode = when (repeat) {
            Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
            Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
            else -> Player.REPEAT_MODE_OFF
        }
    }

    /** After the songs the listener chose, but before the ones Luna added to keep the music going. */
    fun addToQueue(song: Song) {
        val at = (index + 1 until player.mediaItemCount).firstOrNull { player.getMediaItemAt(it).isSuggested }
        player.addMediaItem(at ?: player.mediaItemCount, song.toMediaItem())
    }

    fun playNext(song: Song) = player.addMediaItem(if (queue.isEmpty()) 0 else index + 1, song.toMediaItem())
}

@Composable
fun rememberPlayerUi(): PlayerUi? {
    val context = LocalContext.current
    var ui by remember { mutableStateOf<PlayerUi?>(null) }
    DisposableEffect(Unit) {
        val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
        val future = MediaController.Builder(context, token).buildAsync()
        future.addListener({
            val new = PlayerUi(runCatching { future.get() }.onFailure { Log.w("LunaPlayer", "No connection to the player", it) }.getOrNull() ?: return@addListener)
            new.player.addListener(object : Player.Listener {
                override fun onEvents(player: Player, events: Player.Events) = new.read(events.contains(Player.EVENT_TIMELINE_CHANGED), events.contains(Player.EVENT_POSITION_DISCONTINUITY))
            })
            ui = new
        }, ContextCompat.getMainExecutor(context)) // Android 8 has none of its own
        onDispose { MediaController.releaseFuture(future) }
    }
    return ui
}

/** Position in milliseconds. Read it as deep in the screen as possible, so only that part redraws. */
@Composable
fun rememberPosition(ui: PlayerUi): Long {
    var position by remember { mutableLongStateOf(ui.player.currentPosition) }
    LaunchedEffect(ui, ui.playing, ui.song?.id, ui.jumps) {
        do {
            position = ui.player.currentPosition
            delay(500)
        } while (ui.playing)
    }
    return position
}
