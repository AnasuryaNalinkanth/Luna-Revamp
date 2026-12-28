package app.luna.player

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.MediaSource
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Blends the end of each song into the next. [main] owns the queue and moves on early, while a second player, which
 * knows nothing about the queue, plays out the old song's tail. If the helper fails, only the blend is lost.
 */
@OptIn(UnstableApi::class)
class Crossfade(context: Context, private val main: Player, sources: MediaSource.Factory) {
    private val lazyHelper = lazy { ExoPlayer.Builder(context, sources).build() }
    private val helper by lazyHelper // never made while crossfade is off

    /** The queue entry whose tail the helper has loaded. */
    private var loaded: Any? = null

    suspend fun run() {
        while (true) delay(step())
    }

    fun release() {
        if (lazyHelper.isInitialized()) helper.release()
    }

    /** Does what is due now, and returns how long to wait before looking again. */
    private suspend fun step(): Long {
        val now = Settings.now.value
        val length = main.duration
        if (now.transition != Transition.CROSSFADE || !main.isPlaying || main.repeatMode == Player.REPEAT_MODE_ONE || !main.hasNextMediaItem() ||
            length == C.TIME_UNSET
        ) {
            drop()
            return 500
        }
        val fade = fadeFor(now.crossfadeSeconds, length)
        val left = length - fade - main.currentPosition
        if (left > LOAD_AHEAD_MS) {
            drop()
            return (left - LOAD_AHEAD_MS).coerceAtMost(500)
        }
        val song = main.currentTimeline.getUidOfPeriod(main.currentPeriodIndex)
        if (loaded != song) {
            if (left < 500) return 500 // too late for this song, it ends normally
            helper.setMediaItem(main.currentMediaItem!!, length - fade)
            helper.prepare()
            loaded = song
        }
        if (left > 0) return left.coerceAtMost(250)
        if (left > -1000 && helper.playbackState == Player.STATE_READY) {
            if (left < -60) helper.seekTo(main.currentPosition) // a late start must not repeat what was just heard
            blend(fade)
        }
        return 250
    }

    private suspend fun blend(fade: Long) {
        try {
            helper.volume = 1f
            helper.play()
            main.volume = 0f
            main.seekToNextMediaItem()
            val next = main.currentMediaItem?.mediaId
            while (helper.playbackState != Player.STATE_ENDED && helper.playerError == null) {
                // Pausing, a phone call or picking another song ends the blend at once.
                if (!main.playWhenReady || main.playbackSuppressionReason != Player.PLAYBACK_SUPPRESSION_REASON_NONE || main.currentMediaItem?.mediaId != next) return
                helper.volume = fadeOut((helper.currentPosition - (helper.duration - fade)).toFloat() / fade)
                main.volume = fadeIn(main.currentPosition.toFloat() / fade)
                delay(30)
            }
        } finally {
            main.volume = 1f
            drop()
        }
    }

    private fun drop() {
        if (loaded == null) return
        helper.stop()
        helper.clearMediaItems()
        helper.pause()
        loaded = null
    }

    private companion object {
        const val LOAD_AHEAD_MS = 15_000L
    }
}

/** A short song gets a shorter blend, so the ones at its start and end cannot meet. */
internal fun fadeFor(seconds: Int, lengthMs: Long) = minOf(seconds * 1000L, lengthMs / 3)

/** Equal-power curves: the two squares always add up to one, so the blend does not dip in the middle. */
internal fun fadeIn(progress: Float) = sin(progress.coerceIn(0f, 1f) * PI / 2).toFloat()
internal fun fadeOut(progress: Float) = cos(progress.coerceIn(0f, 1f) * PI / 2).toFloat()
