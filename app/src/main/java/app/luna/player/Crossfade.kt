package app.luna.player

import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.MediaSource
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Blends the end of each song into the next. [main] owns the queue and moves on early, while a second player, which
 * knows nothing about the queue, plays out the old song's tail. If the helper fails, only the blend is lost.
 */
@OptIn(UnstableApi::class)
class Crossfade(context: Context, private val main: Player, sources: MediaSource.Factory, private val listener: Listener) {
    private val lazyHelper = lazy { ExoPlayer.Builder(context, sources).build() }
    private val helper by lazyHelper // never made while crossfade is off

    /** The queue entry, the song after it and the place the helper is ready to play from. */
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
        val item = main.currentMediaItem
        if (!main.isPlaying || main.repeatMode == Player.REPEAT_MODE_ONE || !main.hasNextMediaItem() ||
            length == C.TIME_UNSET || item == null
        ) {
            drop()
            return 500
        }
        val next = main.getMediaItemAt(main.nextMediaItemIndex)
        val handover = handover(item, next, now)
        if (handover.style == Handover.Style.NONE) {
            drop()
            return 500
        }
        var mix: Mix? = null
        if (handover.style == Handover.Style.AUTO) {
            val old = listener.edges(item.mediaId)
            val new = listener.edges(next.mediaId)
            mix = if (old != null && new != null) planMix(old, new)?.takeIf { it.outMs + it.lengthMs * it.speed <= length } else null
        }
        val fade = fadeFor(handover.seconds, length)
        val start = mix?.outMs ?: (length - fade)
        val left = start - main.currentPosition
        if (left > LOAD_AHEAD_MS) {
            drop()
            return (left - LOAD_AHEAD_MS).coerceAtMost(500)
        }
        val plan = Triple(main.currentTimeline.getUidOfPeriod(main.currentPeriodIndex), next.mediaId, start)
        if (loaded != plan) {
            if (left < 500) return 500 // too late for this song, it ends normally
            helper.setMediaItem(item, start)
            helper.setPlaybackSpeed(mix?.speed ?: 1f)
            helper.prepare()
            loaded = plan
        }
        if (left > 0) return left.coerceAtMost(250)
        if (left > -1000 && helper.playbackState == Player.STATE_READY) {
            if (left < -60) helper.seekTo(main.currentPosition) // a late start must not repeat what was just heard
            blend(start, mix?.lengthMs ?: fade, mix, handover)
        }
        return 250
    }

    /** A playlist's own mix comes before the setting, because the listener made it for those songs. */
    private fun handover(old: MediaItem, new: MediaItem, now: Settings.Values): Handover {
        val playlist = old.playlist?.takeIf { it == new.playlist }?.let { id -> Library.playlists.value.find { it.id == id } }
        if (playlist?.mix?.on == true) return playlist.mix.between(old.toSong(), new.toSong())
        val album = old.toSong().albumId
        return when (now.transition) {
            Transition.OFF -> Handover(Handover.Style.NONE)
            Transition.CROSSFADE -> Handover(Handover.Style.FADE, now.crossfadeSeconds)
            // Albums already flow the way they were made to.
            Transition.MIX -> Handover(if (album != null && album == new.toSong().albumId) Handover.Style.NONE else Handover.Style.AUTO, now.crossfadeSeconds)
        }
    }

    private suspend fun blend(start: Long, fade: Long, mix: Mix?, handover: Handover) {
        try {
            helper.volume = 1f
            helper.play()
            main.volume = 0f
            val from = mix?.inMs ?: 0
            main.seekTo(main.nextMediaItemIndex, from)
            val next = main.currentMediaItem?.mediaId
            val readings = mutableListOf<Double>()
            var wait = 0
            var catchUpEnds = Long.MAX_VALUE
            val offs = mutableListOf<Double>()
            var fadeFrom = if (mix == null) 0f else -1f // a mix fades in only once the beats have met
            while (helper.playbackState != Player.STATE_ENDED && helper.playerError == null) {
                // Pausing, a phone call or picking another song ends the blend at once.
                if (!main.playWhenReady || main.playbackSuppressionReason != Player.PLAYBACK_SUPPRESSION_REASON_NONE || main.currentMediaItem?.mediaId != next) return
                val gone = (helper.currentPosition - start) / (mix?.speed ?: 1f) / fade
                if (gone >= 1) {
                    if (offs.isNotEmpty()) MixTiming.add(MixTime("${helper.mediaMetadata.title} into ${main.mediaMetadata.title}", offs.maxOf { abs(it) }.roundToInt()))
                    return
                }
                if (SystemClock.elapsedRealtime() >= catchUpEnds) {
                    main.setPlaybackSpeed(1f)
                    catchUpEnds = Long.MAX_VALUE
                    wait = 15 // sound already on its way still has the old speed
                }
                if (mix != null && main.isPlaying && catchUpEnds == Long.MAX_VALUE && wait-- <= 0) readings += behind(mix, helper.currentPosition, main.currentPosition)
                if (mix != null && readings.size == READINGS) {
                    // Averaged, because on some devices the position a player reports moves in steps of up to a quarter of a second.
                    val off = offBeat(mix, readings.average())
                    readings.clear()
                    Log.d("LunaMix", "${off.toInt()} ms off the beat, ${(gone * 100).toInt()}% through")
                    if (fadeFrom >= 0) {
                        helper.setPlaybackSpeed(mix.speed * (1 + (off / 1000).coerceIn(-0.03, 0.03).toFloat()))
                    } else if (abs(off) <= CLOSE_MS || gone > 0.4f) {
                        fadeFrom = gone
                    } else {
                        // The new song always starts a little late. Nobody hears it yet, so it can catch up in one quick go.
                        main.setPlaybackSpeed(1 - (off / CATCH_UP_MS).toFloat())
                        catchUpEnds = SystemClock.elapsedRealtime() + CATCH_UP_MS.toLong()
                    }
                    if (fadeFrom >= 0) offs += off
                }
                if (fadeFrom >= 0) {
                    helper.volume = handover.volumes((gone - fadeFrom) / (1 - fadeFrom)).first
                    main.volume = handover.volumes(if (mix == null) main.currentPosition.toFloat() / fade else (gone - fadeFrom) / (1 - fadeFrom)).second
                }
                delay(30)
            }
        } finally {
            main.volume = 1f
            if (mix != null) main.setPlaybackSpeed(1f)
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
        const val READINGS = 30 // about a second
        const val CATCH_UP_MS = 1000.0
    }
}

/** A short song gets a shorter blend, so the ones at its start and end cannot meet. */
internal fun fadeFor(seconds: Int, lengthMs: Long) = minOf(seconds * 1000L, lengthMs / 3)

/** Equal-power curves: the two squares always add up to one, so the blend does not dip in the middle. */
internal fun fadeIn(progress: Float) = sin(progress.coerceIn(0f, 1f) * PI / 2).toFloat()
internal fun fadeOut(progress: Float) = cos(progress.coerceIn(0f, 1f) * PI / 2).toFloat()
