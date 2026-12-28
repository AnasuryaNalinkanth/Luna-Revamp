package app.luna.player

import android.app.PendingIntent
import android.content.Intent
import android.net.ConnectivityManager
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionParameters.AudioOffloadPreferences
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.io.File

/** Keeps music playing, with its notification, after the app is closed. The player's playlist is Luna's queue. */
@OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService() {
    private val scope = MainScope()
    private val oneAtATime = Dispatchers.IO.limitedParallelism(1)
    private lateinit var queueFile: QueueFile
    private lateinit var player: ExoPlayer
    private var session: MediaSession? = null
    private var filling: Job? = null

    /** The song was just chosen by the listener and has not made a sound yet. */
    private var justChosen = false
    private var failuresInARow = 0

    override fun onCreate() {
        super.onCreate()
        // Finished downloads play from the phone. Anything else streams, and streaming never touches the saved files.
        val songs = CacheDataSource.Factory()
            .setCache(Downloads.cache)
            .setUpstreamDataSourceFactory(YouTubeDataSource.Factory())
            .setCacheWriteDataSinkFactory(null)
            .setCacheKeyFactory { if (Downloads.isDone(it.uri)) it.uri.toString() else "stream" }
        player = ExoPlayer.Builder(this, ProgressiveMediaSource.Factory(songs))
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()
        // Lets supported phones decode on their low-power audio chip.
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setAudioOffloadPreferences(
                AudioOffloadPreferences.Builder().setAudioOffloadMode(AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_ENABLED).build(),
            ).build()

        queueFile = QueueFile(File(filesDir, "queue.json"))
        queueFile.load()?.let {
            player.setMediaItems(it.songs.map(Song::toMediaItem), it.index, it.positionMs)
            player.repeatMode = it.repeatMode
        }
        player.addListener(object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                justChosen = reason == Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED
                if (justChosen) failuresInARow = 0
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (!isPlaying) return
                justChosen = false
                failuresInARow = 0
                player.currentMediaItem?.let { BrokenSongs.markPlayed(it.mediaId) }
            }

            override fun onPlayerError(error: PlaybackException) {
                // A song the listener picked shows its error. Otherwise the music carries on with what is on the phone.
                val offline = isOffline()
                if (!offline) player.currentMediaItem?.let { BrokenSongs.markFailed(it.mediaId) }
                failuresInARow++
                if (justChosen || !player.playWhenReady) return
                if (offline) playNextDownloaded() else if (BrokenSongs.autoSkip.value) skipBroken()
            }

            override fun onEvents(player: Player, events: Player.Events) {
                if (events.containsAny(
                        Player.EVENT_TIMELINE_CHANGED,
                        Player.EVENT_MEDIA_ITEM_TRANSITION,
                        Player.EVENT_IS_PLAYING_CHANGED,
                        Player.EVENT_POSITION_DISCONTINUITY,
                        Player.EVENT_REPEAT_MODE_CHANGED,
                    )
                ) {
                    val queue = currentQueue()
                    scope.launch(oneAtATime) { queueFile.save(queue) }
                    addSimilarSongs()
                }
            }
        })

        val openApp = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        session = MediaSession.Builder(this, player).setSessionActivity(openApp).setCallback(Callback()).build()
    }

    // shortcut: if Android kills Luna mid-song, that song restarts from its last pause, skip or seek, save on a timer if it matters
    private fun currentQueue() = SavedQueue(
        List(player.mediaItemCount) { player.getMediaItemAt(it).toSong() },
        player.currentMediaItemIndex,
        player.currentPosition,
        player.repeatMode,
    )

    /** Keeps the music going: when the last song starts, similar ones are added after it. */
    private fun addSimilarSongs() {
        val last = player.currentMediaItem?.mediaId ?: return
        if (player.isPlaying && !player.hasNextMediaItem()) fillAfter(last)
    }

    private fun fillAfter(last: String) {
        if (filling?.isActive == true) return
        filling = scope.launch {
            try {
                val similar = YouTube.similarSongs(last)
                if (player.currentMediaItem?.mediaId != last || player.hasNextMediaItem()) return@launch
                addMissing(similar)
                if (!player.hasNextMediaItem()) addMissing(downloaded()) // YouTube knows nothing similar
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("LunaQueue", "No similar songs, using downloads: ${e.message}")
                if (player.currentMediaItem?.mediaId == last && !player.hasNextMediaItem()) addMissing(downloaded())
            }
        }
    }

    private fun queuedIds() = List(player.mediaItemCount) { player.getMediaItemAt(it).mediaId }

    private fun addMissing(songs: List<Song>) {
        val queued = queuedIds().toSet()
        player.addMediaItems(songs.distinctBy { it.id }.filter { it.id !in queued }.map(Song::toMediaItem))
    }

    private fun downloaded() = Downloads.songs.value.values.filter { it.state == SongDownload.State.DONE }.map { it.song }

    private fun isOffline() = getSystemService(ConnectivityManager::class.java).activeNetwork == null

    private fun skipBroken() {
        if (failuresInARow >= BrokenSongs.MAX_SKIPS) return
        val broken = player.currentMediaItem?.mediaId ?: return
        if (!player.hasNextMediaItem()) fillAfter(broken)
        scope.launch {
            filling?.join()
            // The listener may have retried, paused or picked something else while similar songs were loading.
            if (player.currentMediaItem?.mediaId != broken || player.playerError == null || !player.playWhenReady) return@launch
            if (!player.hasNextMediaItem()) return@launch
            player.seekToNextMediaItem()
            player.prepare()
        }
    }

    private fun playNextDownloaded() {
        val songs = downloaded()
        val ids = songs.map { it.id }.toSet()
        fun next() = nextDownloaded(queuedIds(), player.currentMediaItemIndex, ids)
        if (next() == null) addMissing(songs)
        player.seekToDefaultPosition(next() ?: return)
        player.prepare()
    }

    private class Callback : MediaSession.Callback {
        /** Songs arrive from the screen without their address, so it is put back from the ID. */
        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
        ): ListenableFuture<MutableList<MediaItem>> =
            Futures.immediateFuture(mediaItems.mapTo(mutableListOf()) { it.buildUpon().setUri(songUri(it.mediaId)).build() })
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo) = session

    override fun onDestroy() {
        scope.cancel()
        queueFile.save(currentQueue())
        session?.release()
        session = null
        player.release()
        super.onDestroy()
    }
}

/** The first song after [current] that can play without internet. */
internal fun nextDownloaded(queue: List<String>, current: Int, downloaded: Set<String>): Int? =
    (current + 1..queue.lastIndex).firstOrNull { queue[it] in downloaded }
