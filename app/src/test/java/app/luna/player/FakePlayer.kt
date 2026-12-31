package app.luna.player

import android.os.Looper
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.MediaSource
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy

/** Plays nothing, but keeps a queue and a place in it like a real player, by Android's clock. Every song is [LENGTH_MS] long. */
@OptIn(UnstableApi::class)
class FakePlayer : SimpleBasePlayer(Looper.getMainLooper()) {
    private var items = listOf<MediaItemData>()
    private var index = 0
    private var at = 0L
    private var since = 0L
    private var wanted = false
    private var prepared = false
    private var speed = 1f
    private var loud = 1f
    private var repeat = REPEAT_MODE_OFF
    private var uid = 0

    /** What it lets others do, like a real player behind a connection. */
    var allowed: Player.Commands = Player.Commands.Builder().addAllCommands().build()
        set(value) {
            field = value
            invalidateState()
        }

    /** A call, for example. */
    var suppressed = false
        set(value) {
            moved { field = value }
            invalidateState()
        }

    private fun place() = if (wanted && prepared && !suppressed) at + ((SystemClock.elapsedRealtime() - since) * speed).toLong() else at

    private fun moved(change: () -> Unit): ListenableFuture<*> {
        at = place()
        since = SystemClock.elapsedRealtime()
        change()
        return Futures.immediateVoidFuture()
    }

    private fun data(item: MediaItem) = MediaItemData.Builder(uid++).setMediaItem(item).setDurationUs(LENGTH_MS * 1000).build()

    override fun getState(): State = State.Builder()
        .setAvailableCommands(allowed)
        .setPlaylist(items).setCurrentMediaItemIndex(if (items.isEmpty()) -1 else index)
        .setContentPositionMs { place() }
        .setPlayWhenReady(wanted, PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
        .setPlaybackSuppressionReason(if (suppressed) PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS else PLAYBACK_SUPPRESSION_REASON_NONE)
        .setPlaybackState(if (!prepared) STATE_IDLE else if (items.isEmpty()) STATE_ENDED else STATE_READY)
        .setPlaybackParameters(PlaybackParameters(speed)).setVolume(loud).setRepeatMode(repeat)
        .build()

    override fun handleSetPlayWhenReady(playWhenReady: Boolean) = moved { wanted = playWhenReady }
    override fun handlePrepare() = moved { prepared = true }
    override fun handleStop() = moved { prepared = false }
    override fun handleRelease() = moved { prepared = false }
    override fun handleSetRepeatMode(repeatMode: Int) = moved { repeat = repeatMode }
    override fun handleSetPlaybackParameters(playbackParameters: PlaybackParameters) = moved { speed = playbackParameters.speed }
    override fun handleSetVolume(volume: Float, volumeOperationType: Int) = moved { loud = volume }
    override fun handleSetMediaItems(mediaItems: List<MediaItem>, startIndex: Int, startPositionMs: Long) = moved { items = mediaItems.map(::data); go(startIndex, startPositionMs) }
    override fun handleAddMediaItems(index: Int, mediaItems: List<MediaItem>) = moved { items = items.take(index) + mediaItems.map(::data) + items.drop(index) }
    override fun handleRemoveMediaItems(fromIndex: Int, toIndex: Int) = moved { items = items.take(fromIndex) + items.drop(toIndex) }
    override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int) = moved { go(mediaItemIndex, positionMs) }

    private fun go(to: Int, ms: Long) {
        index = to.coerceAtLeast(0)
        at = ms.coerceAtLeast(0)
    }

    /** The same player for code that wants an [ExoPlayer]. Of what only that has, it can be given a source to play. */
    fun asExoPlayer(): ExoPlayer = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(ExoPlayer::class.java)) { _, method, args ->
        if (method.name == "setMediaSource") setMediaItem((args[0] as MediaSource).mediaItem)
        else try {
            javaClass.getMethod(method.name, *method.parameterTypes).invoke(this, *(args ?: emptyArray()))
        } catch (e: InvocationTargetException) {
            throw e.targetException
        }
    } as ExoPlayer

    companion object {
        const val LENGTH_MS = 200_000L
    }
}
