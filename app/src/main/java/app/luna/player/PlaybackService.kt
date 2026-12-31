package app.luna.player

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.media3.session.MediaButtonReceiver
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionParameters.AudioOffloadPreferences
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.io.File

/** Keeps music playing, with its notification, after the app is closed. The player's playlist is Luna's queue. */
@OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService() {
    private val scope = MainScope()
    private val oneAtATime = Dispatchers.IO.limitedParallelism(1)
    private lateinit var queueFile: QueueFile
    private lateinit var player: ExoPlayer
    private lateinit var crossfade: Crossfade
    private var session: MediaSession? = null
    private var filling: Job? = null

    /** The song was just chosen by the listener and has not made a sound yet. */
    private var justChosen = false
    private var failuresInARow = 0
    private var lastPlayed: String? = null
    private val current = MutableStateFlow<String?>(null)

    /** A song stopped by a lost connection carries on by itself until then. Later, sudden music would be a surprise. */
    private var resumeUntil = 0L
    private val internetBack = object : ConnectivityManager.NetworkCallback() {
        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
            if (!capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) return
            if (player.playerError != null && player.playWhenReady && SystemClock.elapsedRealtime() < resumeUntil) player.prepare()
        }
    }

    override fun onCreate() {
        super.onCreate()
        // Each retry can take 10 seconds, which is only silence when there is no internet to retry on.
        val retries = object : DefaultLoadErrorHandlingPolicy() {
            override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo) =
                loadErrorInfo.exception.let { if (hasInternet() && !isRefusal(it) && !needsAccount(it) && !isChanged(it)) super.getRetryDelayMsFor(loadErrorInfo) else C.TIME_UNSET }
        }
        val sources = ProgressiveMediaSource.Factory(songSource()).setLoadErrorHandlingPolicy(retries)
        player = ExoPlayer.Builder(this, sources)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .setRenderersFactory(FineRenderers(this))
            .build()
        // Lets supported phones decode on their low-power audio chip. Its clock is too coarse to blend songs by.
        scope.launch {
            combine(Settings.now, Library.playlists) { now, playlists -> now.transition == Transition.OFF && !now.checkAudio && playlists.none { it.mix.on } }.distinctUntilChanged().collect { offload ->
                val mode = if (offload) AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_ENABLED else AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_DISABLED
                player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                    .setAudioOffloadPreferences(AudioOffloadPreferences.Builder().setAudioOffloadMode(mode).build()).build()
            }
        }
        crossfade = Crossfade(this, player, sources, scope)
        scope.launch { crossfade.run() }
        scope.launch { combine(Settings.now, Loudness.known) { _, _ -> }.collect { crossfade.applyVolume() } }
        scope.launch { Settings.now.map { it.checkAudio }.distinctUntilChanged().collectLatest { if (it) crossfade.record() } }

        queueFile = QueueFile.of(this)
        queueFile.load()?.let {
            player.setMediaItems(it.songs.mapIndexed { i, song -> song.toMediaItem().from(it.playlists.getOrNull(i)).suggested(it.suggested.getOrElse(i) { false }) }, it.index, it.positionMs)
            player.repeatMode = it.repeatMode
        }
        player.addListener(object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                Log.i("LunaPlayer", "On to ${mediaItem?.mediaId}, ${listOf("again", "the last one ended", "skipped to", "chosen or queued").getOrNull(reason)}")
                justChosen = reason == Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED
                if (justChosen) failuresInARow = 0
                // Next on the lock screen only moves on, and would leave the last song's error up.
                if (player.playerError != null && player.playWhenReady) player.prepare()
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                val song = player.currentMediaItem?.mediaId
                if (isPlaying) Log.i("LunaPlayer", "Playing $song from ${player.currentPosition} ms")
                else Log.i("LunaPlayer", "Stopped $song at ${player.currentPosition} ms, player state ${player.playbackState}, suppressed ${player.playbackSuppressionReason}")
            }

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                if (playWhenReady) Log.i("LunaPlayer", "Asked to play ${player.currentMediaItem?.mediaId}, player state ${player.playbackState}")
                else Log.i("LunaPlayer", "Paused, ${listOf("asked to", "another app took the sound", "headphones unplugged", "by another device", "the sleep timer, at the end of the song").getOrNull(reason - 1)}")
                if (reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM) songEnded()
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_ENDED) songEnded() // the last one, which may end without a pause
            }

            private fun songEnded() = SleepTimer.stop.compareAndSet(SleepTimer.SongEnd, null)

            private fun onSongHeard() {
                justChosen = false
                failuresInARow = 0
                val song = player.currentMediaItem?.toSong() ?: return
                BrokenSongs.markPlayed(song.id)
                if (song.id != lastPlayed) Library.played(song)
                lastPlayed = song.id
            }

            override fun onPlayerError(error: PlaybackException) {
                // A song the listener picked shows its error. Otherwise the music carries on with what is on the phone.
                val refused = isRefusal(error)
                val changed = isChanged(error)
                val noConnection = isConnectionFailure(error) || !hasInternet()
                val answer = generateSequence<Throwable>(error) { it.cause }.firstNotNullOfOrNull { (it as? HttpDataSource.InvalidResponseCodeException)?.responseCode }
                Log.w("LunaPlayer", "Failed ${player.currentMediaItem?.mediaId}: ${error.errorCodeName}, answer $answer, refused $refused, changed $changed, no connection $noConnection", error)
                if (refused) BrokenSongs.clearFailed()
                else if (!noConnection && !changed) player.currentMediaItem?.let { BrokenSongs.markFailed(it.mediaId, error.cause?.message ?: error.errorCodeName) }
                failuresInARow++
                // Starting over from here plays the file YouTube has now. If that keeps happening, something else is wrong.
                if (changed && failuresInARow < BrokenSongs.MAX_SKIPS) return player.prepare()
                resumeUntil = if (hasInternet()) 0 else SystemClock.elapsedRealtime() + 60_000
                if (justChosen || !player.playWhenReady) return
                when {
                    refused -> playNextDownloaded()
                    // The internet left and came back while the loaded part played, so load the rest. Once, in case it only looks back.
                    noConnection && hasInternet() && failuresInARow == 1 -> player.prepare()
                    noConnection -> playNextDownloaded()
                    !Settings.now.value.autoSkip -> return
                    failuresInARow >= BrokenSongs.MAX_SKIPS -> playNextDownloaded()
                    else -> skipBroken()
                }
            }

            override fun onEvents(player: Player, events: Player.Events) {
                current.value = player.currentMediaItem?.mediaId
                if (events.contains(Player.EVENT_MEDIA_ITEM_TRANSITION)) crossfade.applyVolume()
                // Both, because playing carries on without a break when one song follows another.
                if (player.isPlaying && events.containsAny(Player.EVENT_IS_PLAYING_CHANGED, Player.EVENT_MEDIA_ITEM_TRANSITION)) onSongHeard()
                if (events.containsAny(
                        Player.EVENT_TIMELINE_CHANGED,
                        Player.EVENT_MEDIA_ITEM_TRANSITION,
                        Player.EVENT_IS_PLAYING_CHANGED,
                        Player.EVENT_POSITION_DISCONTINUITY,
                        Player.EVENT_REPEAT_MODE_CHANGED,
                    )
                ) {
                    saveQueue()
                    addSimilarSongs()
                    learnNextLoudness()
                }
            }
        })

        getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(internetBack, Handler(Looper.getMainLooper()))

        // Android can kill Luna without a word. Then the song carries on from at most half a minute back.
        scope.launch {
            while (true) {
                delay(30_000)
                if (player.isPlaying) saveQueue()
            }
        }

        scope.launch {
            SleepTimer.stop.collectLatest { stop ->
                player.pauseAtEndOfMediaItems = stop == SleepTimer.SongEnd
                if (stop !is SleepTimer.At) return@collectLatest
                delay(stop.clockMs - SLEEP_FADE_MS - System.currentTimeMillis())
                try {
                    while (true) {
                        val left = stop.clockMs - System.currentTimeMillis()
                        if (left <= 0) break
                        crossfade.sleep = (left.toFloat() / SLEEP_FADE_MS).coerceAtMost(1f)
                        delay(100)
                    }
                    player.pause()
                } finally {
                    crossfade.sleep = 1f // also when the listener turns the timer off meanwhile
                }
                SleepTimer.stop.value = null
            }
        }

        val openApp = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        setMediaNotificationProvider(DefaultMediaNotificationProvider(this).apply { setSmallIcon(R.drawable.ic_moon) })
        session = MediaSession.Builder(this, player).setSessionActivity(openApp).setCallback(Callback()).build()
        current.value = player.currentMediaItem?.mediaId
        scope.launch { likeButton(current).collect { session?.setMediaButtonPreferences(it) } }
    }

    private fun saveQueue() {
        val queue = currentQueue()
        scope.launch(oneAtATime) { queueFile.save(queue) }
    }

    private fun currentQueue() = SavedQueue(
        List(player.mediaItemCount) { player.getMediaItemAt(it).toSong() },
        player.currentMediaItemIndex,
        player.currentPosition,
        player.repeatMode,
        List(player.mediaItemCount) { player.getMediaItemAt(it).playlist },
        List(player.mediaItemCount) { player.getMediaItemAt(it).isSuggested },
    )

    /** Keeps the music going: when the last song starts, similar ones are added after it. */
    private fun addSimilarSongs() {
        val last = player.currentMediaItem?.mediaId ?: return
        if (player.isPlaying && !player.hasNextMediaItem()) fillAfter(last)
    }

    /** Only for a download, because streaming a song tells its loudness anyway. */
    private fun learnNextLoudness() {
        if (!player.isPlaying || !player.hasNextMediaItem()) return
        val next = player.getMediaItemAt(player.nextMediaItemIndex).mediaId
        if (Downloads.isDone(songUri(next)) && hasInternet()) scope.launch { Loudness.learnAhead(next, player.currentMediaItem?.mediaId) { YouTube.stream(it, Settings.now.value.streaming) } }
    }

    private fun fillAfter(last: String) {
        if (filling?.isActive == true) return
        filling = scope.launch {
            try {
                val similar = YouTube.similarSongs(last)
                if (player.currentMediaItem?.mediaId != last || player.hasNextMediaItem()) return@launch
                addMissing(AiArtists.allowed(similar))
                if (!player.hasNextMediaItem()) addMissing(downloaded()) // YouTube knows nothing similar
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("LunaQueue", "No similar songs, using downloads", e)
                if (player.currentMediaItem?.mediaId == last && !player.hasNextMediaItem()) addMissing(downloaded())
            }
        }
    }

    private fun queuedIds() = List(player.mediaItemCount) { player.getMediaItemAt(it).mediaId }

    private fun addMissing(songs: List<Song>) {
        val queued = queuedIds().toSet()
        player.addMediaItems(songs.distinctBy { it.id }.filter { it.id !in queued }.map { it.toMediaItem().suggested() })
    }

    private fun downloaded() = Downloads.songs.value.values.filter { it.state == SongDownload.State.DONE }.map { it.song }

    private fun skipBroken() {
        val broken = player.currentMediaItem?.mediaId ?: return
        if (!player.hasNextMediaItem()) fillAfter(broken)
        scope.launch {
            filling?.join()
            // The listener may have retried, paused or picked something else while similar songs were loading.
            if (player.currentMediaItem?.mediaId != broken || player.playerError == null || !player.playWhenReady) return@launch
            if (!player.hasNextMediaItem()) return@launch
            Log.i("LunaPlayer", "Skipping $broken, because it won't play")
            player.seekToNextMediaItem()
            player.prepare()
        }
    }

    /**
     * Android's own check that the network reaches the internet, not just that one is connected. The error alone is not
     * enough: when only some requests get through, the YouTube library can call a good song unavailable.
     */
    private fun hasInternet() = getSystemService(ConnectivityManager::class.java)
        .run { getNetworkCapabilities(activeNetwork) }?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true

    /** Headphones can start Luna before the downloads have been read. */
    private fun playNextDownloaded() {
        val stuck = player.currentMediaItem?.mediaId
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            Downloads.ready()
            if (player.currentMediaItem?.mediaId == stuck && player.playerError != null) seekToNextDownloaded()
        }
    }

    private fun seekToNextDownloaded() {
        val songs = downloaded()
        val ids = songs.map { it.id }.toSet()
        fun next() = nextDownloaded(queuedIds(), player.currentMediaItemIndex, ids)
        if (next() == null) addMissing(songs)
        val to = next()
        Log.i("LunaPlayer", if (to == null) "No download to play instead" else "Playing a download instead")
        player.seekToDefaultPosition(to ?: return)
        player.prepare()
    }

    private companion object {
        const val SLEEP_FADE_MS = 20_000L
    }

    internal class Callback : MediaSession.Callback {
        override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo): MediaSession.ConnectionResult {
            // Not from super.onConnect(), which gives a placeholder that allows nothing. The builder starts with the usual commands.
            val usual = MediaSession.ConnectionResult.AcceptedResultBuilder(session, controller)
            if (controller.isTrusted || session.isMediaNotificationController(controller)) {
                usual.setAvailableSessionCommands(MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS.buildUpon().add(LIKE).build())
            }
            return usual.build()
        }

        override fun onCustomCommand(session: MediaSession, controller: MediaSession.ControllerInfo, customCommand: SessionCommand, args: Bundle): ListenableFuture<SessionResult> {
            if (customCommand.customAction != LIKE.customAction) return super.onCustomCommand(session, controller, customCommand, args)
            val song = session.player.currentMediaItem?.toSong() ?: return Futures.immediateFuture(SessionResult(SessionError.ERROR_INVALID_STATE))
            Library.setLiked(song, Library.liked.value.none { it.id == song.id })
            return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
        }

        /** Songs arrive from the screen without their address, so it is put back from the ID. */
        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
        ): ListenableFuture<MutableList<MediaItem>> =
            Futures.immediateFuture(mediaItems.mapTo(mutableListOf()) { it.withAddress() })
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo) = session

    /** Luna was swiped away from recent apps. Home and the lock screen never come here. */
    override fun onTaskRemoved(rootIntent: Intent?) {
        if (Settings.now.value.runWhenClosed) super.onTaskRemoved(rootIntent) else pauseAllPlayersAndStopSelf()
    }

    override fun onDestroy() {
        getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(internetBack)
        scope.cancel()
        queueFile.save(currentQueue())
        session?.release()
        session = null
        crossfade.release()
        player.release()
        super.onDestroy()
    }
}

/**
 * Play on headphones or in a car starts Luna again after it was closed, and [PlaybackService] brings back the queue. Only
 * with something in it, because Android crashes a service that was started to play and doesn't.
 */
@OptIn(UnstableApi::class)
class PlayButtonReceiver : MediaButtonReceiver() {
    override fun shouldStartForegroundService(context: Context, intent: Intent) = QueueFile.of(context).load() != null
}

/** The first song after [current] that can play without internet. */
internal fun nextDownloaded(queue: List<String>, current: Int, downloaded: Set<String>): Int? =
    (current + 1..queue.lastIndex).firstOrNull { queue[it] in downloaded }
