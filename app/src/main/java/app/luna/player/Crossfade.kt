package app.luna.player

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.FileDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import java.io.File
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
class Crossfade(context: Context, private val main: Player, sources: MediaSource.Factory, private val listener: Listener, private val scope: CoroutineScope) {
    private val lazyHelper = lazy { ExoPlayer.Builder(context, sources).build() }
    private val clips = ProgressiveMediaSource.Factory(FileDataSource.Factory())
    private val helper by lazyHelper // never made while crossfade is off

    /** The queue entry, the song after it and the place the helper is ready to play from. */
    private var loaded: Any? = null

    /** The clip of the next custom mix, made ahead while the old song still plays. */
    private var clip: Pair<Triple<String, String, CustomMix>, Deferred<File?>>? = null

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
        if (handover.style == Handover.Style.CUSTOM && handover.custom != null) customStep(item, next, handover.custom, length)?.let { return it }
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
            helper.setMediaItem(item, (start - MEET_AHEAD_MS).coerceAtLeast(main.currentPosition))
            helper.setPlaybackSpeed(1f)
            helper.prepare()
            loaded = plan
        }
        if (left > MEET_AHEAD_MS) return (left - MEET_AHEAD_MS).coerceAtMost(250)
        if (left > -LATE_MS && helper.playbackState == Player.STATE_READY) blend(start, mix?.lengthMs ?: fade, mix, handover)
        return 100
    }

    /** Like [step], for a mix from the editor. Null when it cannot be played, and an ordinary fade has to do. */
    private suspend fun customStep(old: MediaItem, new: MediaItem, mix: CustomMix, length: Long): Long? {
        if (mix.outMs + mix.lengthMs * mix.speed > length + 500) return null // another version of the song now
        val starts = mix.outMs - AROUND_MS
        val left = (starts - main.currentPosition).toLong()
        if (left > MAKE_AHEAD_MS) {
            drop()
            return (left - MAKE_AHEAD_MS).coerceAtMost(500)
        }
        val key = Triple(old.mediaId, new.mediaId, mix)
        val making = clip?.takeIf { it.first == key }?.second ?: run {
            clip?.second?.cancel()
            scope.async {
                try {
                    MixClips.make(old.mediaId, new.mediaId, mix)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w("LunaMix", "Could not make the mix: ${e.message}")
                    null
                }
            }.also { clip = key to it }
        }
        if (main.currentPosition > mix.outMs - 500) return null
        if (!making.isCompleted) return 250
        val file = making.await()?.takeIf { it.isFile } ?: return null
        if (left > LOAD_AHEAD_MS) return (left - LOAD_AHEAD_MS).coerceAtMost(500)
        val plan = Triple(main.currentTimeline.getUidOfPeriod(main.currentPeriodIndex), file.name, 0L)
        if (loaded != plan) {
            helper.setMediaSource(clips.createMediaSource(MediaItem.fromUri(Uri.fromFile(file))))
            helper.setPlaybackSpeed(1f)
            helper.prepare()
            loaded = plan
        }
        if (left > 0) return left.coerceAtMost(250)
        if (helper.playbackState == Player.STATE_READY) playClip(mix, starts)
        return 100
    }

    /**
     * The clip holds the end of the old song, the mix and the start of the new one, so [main] only has to be left and
     * joined while both play the same sound. Each time, whichever of the two is silent catches up with the other first.
     */
    private suspend fun playClip(mix: CustomMix, starts: Double) {
        try {
            helper.volume = 0f
            helper.seekTo((main.currentPosition - starts).toLong())
            helper.play()
            val old = main.currentMediaItem?.mediaId
            if (!follow(helper, old, { main.currentPosition - starts }) { main.currentPosition >= mix.outMs - 60 }) return
            swap(main, helper)
            main.seekTo(main.nextMediaItemIndex, mix.inMs.toLong())
            val new = main.currentMediaItem?.mediaId
            val ends = AROUND_MS + mix.lengthMs
            follow(main, new, { mix.inMs + helper.currentPosition - AROUND_MS }) { met ->
                helper.playbackState == Player.STATE_ENDED || helper.currentPosition >= ends + if (met) 0 else (AROUND_MS - 200).toInt()
            } && swap(helper, main)
        } finally {
            main.volume = 1f
            main.setPlaybackSpeed(1f)
            drop()
        }
    }

    /**
     * Keeps the silent [player] at the place [target] says, until [until], which is told whether they have met.
     * False when the listener did something else: paused, chose another song or jumped, or when the clip failed.
     */
    private suspend fun follow(player: Player, song: String?, target: () -> Double, until: (Boolean) -> Boolean): Boolean {
        val readings = mutableListOf<Double>()
        var met = false
        var last: Double? = null
        var wait = 0
        var catchUpEnds = Long.MAX_VALUE
        while (!until(met)) {
            if (interrupted(song)) return false
            if (SystemClock.elapsedRealtime() >= catchUpEnds) {
                player.setPlaybackSpeed(1f)
                catchUpEnds = Long.MAX_VALUE
                wait = 15 // sound already on its way still has the old speed
            }
            if (main.isPlaying && helper.isPlaying) {
                val ahead = player.currentPosition - target()
                if (last != null && abs(ahead - last) > 2000) return false
                last = ahead
                if (catchUpEnds == Long.MAX_VALUE && wait-- <= 0) readings += ahead
            } else {
                last = null // loading
                readings.clear()
            }
            if (readings.size == READINGS) {
                val ahead = readings.average()
                readings.clear()
                met = abs(ahead) <= CLOSE_MS / 2
                Log.d("LunaMix", "Clip and song are ${ahead.toInt()} ms apart")
                if (!met) {
                    val time = maxOf(CATCH_UP_MS, abs(ahead) * 2)
                    player.setPlaybackSpeed((1 - ahead / time).toFloat())
                    catchUpEnds = SystemClock.elapsedRealtime() + time.toLong()
                }
            }
            delay(30)
        }
        player.setPlaybackSpeed(1f)
        return true
    }

    /** The listener paused, chose something else than [song] or got a call, or the helper failed. */
    private fun interrupted(song: String?) = helper.playerError != null || !main.playWhenReady || main.currentMediaItem?.mediaId != song ||
        main.playbackSuppressionReason != Player.PLAYBACK_SUPPRESSION_REASON_NONE

    /** Both play the same sound here, so a straight line keeps it equally loud. */
    private suspend fun swap(from: Player, to: Player): Boolean {
        for (i in 1..4) {
            from.volume = 1 - i / 4f
            to.volume = i / 4f
            delay(10)
        }
        return true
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

    /**
     * The helper takes over the old song before the blend, while [main] still plays it. A player that starts only when
     * it is needed leaves a gap, because Android takes up to a few tenths of a second to let it be heard.
     */
    private suspend fun blend(start: Long, fade: Long, mix: Mix?, handover: Handover) {
        try {
            helper.volume = 0f
            helper.seekTo(main.currentPosition)
            helper.play()
            val old = main.currentMediaItem?.mediaId
            if (!follow(helper, old, { main.currentPosition.toDouble() }) { met -> main.currentPosition >= start + if (met) 0 else LATE_MS }) return
            swap(main, helper)
            helper.setPlaybackSpeed(mix?.speed ?: 1f)
            val from = mix?.inMs ?: 0
            main.seekTo(main.nextMediaItemIndex, from)
            val next = main.currentMediaItem?.mediaId
            val readings = mutableListOf<Double>()
            var wait = 0
            var catchUpEnds = Long.MAX_VALUE
            val offs = mutableListOf<Double>()
            var fadeFrom = -1f // the old song stays loud until the new one can be heard and, in a mix, their beats have met
            while (helper.playbackState != Player.STATE_ENDED && !interrupted(next)) {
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
                if (mix == null && fadeFrom < 0 && main.isPlaying && main.currentPosition > from) fadeFrom = gone.coerceAtLeast(0f)
                if (fadeFrom >= 0) {
                    val (oldVolume, newVolume) = handover.volumes((gone - fadeFrom) / (1 - fadeFrom))
                    helper.volume = oldVolume
                    main.volume = newVolume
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
        const val MAKE_AHEAD_MS = 90_000L
        const val READINGS = 30 // about a second
        const val CATCH_UP_MS = 1000.0
        const val MEET_AHEAD_MS = 6000L // room for two corrections and a last look
        const val LATE_MS = 800L
    }
}

/** A short song gets a shorter blend, so the ones at its start and end cannot meet. */
internal fun fadeFor(seconds: Int, lengthMs: Long) = minOf(seconds * 1000L, lengthMs / 3)

/** Equal-power curves: the two squares always add up to one, so the blend does not dip in the middle. */
internal fun fadeIn(progress: Float) = sin(progress.coerceIn(0f, 1f) * PI / 2).toFloat()
internal fun fadeOut(progress: Float) = cos(progress.coerceIn(0f, 1f) * PI / 2).toFloat()
