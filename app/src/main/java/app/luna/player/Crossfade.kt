package app.luna.player

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.FileDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * Blends the end of each song into the next. [main] owns the queue and moves on early, while a second player, which
 * knows nothing about the queue, plays out the old song's tail. If the helper fails, only the blend is lost.
 */
@OptIn(UnstableApi::class)
class Crossfade(
    context: Context, private val main: Player, sources: MediaSource.Factory, private val scope: CoroutineScope,
    makeHelper: () -> ExoPlayer = { ExoPlayer.Builder(context, sources).setRenderersFactory(FineRenderers(context)).build() },
) {
    private val lazyHelper = lazy(makeHelper)
    private val clips = ProgressiveMediaSource.Factory(FileDataSource.Factory())
    private val helper by lazyHelper // never made while crossfade is off

    /** The queue entry, the song after it and the place the helper is ready to play from. */
    private var loaded: Any? = null
        set(value) {
            field = value
            FineRenderers.blending = value != null
        }

    /** What the clip in the helper was made from. Null when it holds the old song instead. */
    private var clipMix: CustomMix? = null

    /** The clip of the next mix, made ahead while the old song still plays. */
    private var clip: Pair<Triple<String, String, CustomMix>, Deferred<File?>>? = null

    /** The songs Auto Mix is choosing for, and what it chose. */
    private var auto: Pair<Pair<String, String>, Deferred<AutoPlan?>>? = null

    /** The songs whose saved mix is being put on the beat. */
    private var aligning: Pair<Pair<String, String>, Job>? = null

    /** The song whose end is being listened to, and where a fade of it can end. */
    private var ending: Pair<String, Deferred<Long?>>? = null

    private val mainVolume = Volume(main) { main.currentMediaItem?.mediaId }
    private val helperVolume by lazy { Volume(helper) { if (clipMix == null) helper.currentMediaItem?.mediaId else null } } // a clip already has both songs at theirs

    /** How far the sleep timer has turned everything down. */
    var sleep = 1f
        set(value) {
            field = value
            mainVolume.sleep = value
            if (lazyHelper.isInitialized()) helperVolume.sleep = value
        }

    fun applyVolume() = mainVolume.apply()

    private val nextSong = NextSong(context, main, scope)

    suspend fun run() {
        while (true) delay(step())
    }

    /** Notes what both players do, for the audio check. */
    suspend fun record() = AudioCheck.record(main, { if (lazyHelper.isInitialized()) helper else null }, { clipMix })

    fun release() {
        loaded = null
        if (lazyHelper.isInitialized()) helper.release()
    }

    /** Does what is due now, and returns how long to wait before looking again. */
    private suspend fun step(): Long {
        val now = Settings.now.value
        val length = main.duration
        val item = main.currentMediaItem
        if (!main.isPlaying || main.repeatMode == Player.REPEAT_MODE_ONE || SleepTimer.stop.value == SleepTimer.SongEnd || !main.hasNextMediaItem() ||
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
        val plan = if (handover.style == Handover.Style.AUTO) auto(item.mediaId, next.mediaId, length) else null
        val mix = if (handover.style == Handover.Style.CUSTOM) handover.custom.also { if (it != null && handover.misheard) align(item, next, it, length) } else plan?.mix
        if (mix != null) clipStep(item, next, mix, length)?.let { return it }
        val whole = plan?.whole == true
        if (whole && plan.endMs > length - 500 && plan.startMs < 500) { // no silence to leave out either
            drop()
            return 500
        }
        val fade = if (whole) WHOLE_MS else fadeFor(handover.seconds, length)
        val start = if (whole) plan.endMs.toLong().coerceAtMost(length - fade) else (plan?.endMs?.toLong()?.coerceAtMost(length) ?: ending(item.mediaId, length, fade) ?: length) - fade
        val left = start - main.currentPosition
        if (left > LOAD_AHEAD_MS) {
            drop()
            return (left - LOAD_AHEAD_MS).coerceAtMost(500)
        }
        val wanted = Triple(main.currentTimeline.getUidOfPeriod(main.currentPeriodIndex), next.mediaId, start)
        if (loaded != wanted) {
            if (left < 500) return 500 // too late for this song, it ends normally
            clipMix = null
            helper.setMediaItem(item, (start - MEET_AHEAD_MS).coerceAtLeast(main.currentPosition))
            helper.setPlaybackSpeed(1f)
            helper.prepare()
            loaded = wanted
        }
        if (left > MEET_AHEAD_MS) return (left - MEET_AHEAD_MS).coerceAtMost(250)
        if (left > -LATE_MS && helper.playbackState == Player.STATE_READY) {
            blend(start, fade, if (whole) Handover(Handover.Style.CUT_IN) else handover, plan?.startMs?.toLong() ?: 0)
        }
        return 100
    }

    /** Where the music of a song ends, or null while that is not known in time for the fade. */
    private suspend fun ending(id: String, length: Long, fade: Long): Long? {
        val key = Waves.key(id)
        ending?.takeIf { it.first == key }?.second?.let { return if (it.isCompleted) it.await() else null }
        if (length - main.currentPosition > 60_000) return null
        ending?.second?.cancel()
        ending = key to scope.async {
            try {
                musicEnd(Waves.endOf(id), length).takeIf { it - fade - MEET_AHEAD_MS > main.currentPosition }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("LunaMix", "Could not hear where the song ends", e)
                null
            }
        }
        return null
    }

    /** What Auto Mix chose for these songs. Null until both have been listened to, or when they can't be. */
    private suspend fun auto(old: String, new: String, length: Long): AutoPlan? {
        val key = Waves.key(old) to Waves.key(new)
        auto?.takeIf { it.first == key }?.second?.let { choice ->
            val plan = if (choice.isCompleted) choice.await() else return null
            // After a jump past its start, a later one may still fit.
            if (plan?.mix?.isMissed() != true) return plan
        }
        if (main.currentPosition < 10_000 && length > 90_000) return null // it may still be skipped, and listening costs data
        if (!nextSong.isSettled()) return null
        auto?.second?.cancel()
        auto = key to scope.async {
            try {
                val (from, to) = Waves.of(old) to Waves.of(new)
                val earliest = main.currentPosition + CHOOSE_AHEAD_MS
                withContext(Dispatchers.Default) {
                    autoPlan(from, to, earliest).also { plan ->
                        Log.d("LunaMix", "Auto Mix chose ${plan.mix ?: if (plan.whole) "to leave both whole" else "a fade"}")
                        Log.d("LunaMix", "It could enter at " + to.entries().joinToString { "%.1f s (%.2f%s)".format(java.util.Locale.ROOT, it.ms / 1000, it.score, if (it.sung) ", singing starts" else "") })
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("LunaMix", "Auto Mix could not listen", e)
                null
            }
        }
        return null
    }

    /** The song has played past the last moment its clip could take over. */
    private fun CustomMix.isMissed() = main.currentPosition > latestMs

    /** Puts a mix saved while songs were heard too early on the beat. It plays as it was saved until that is done. */
    private fun align(old: MediaItem, new: MediaItem, mix: CustomMix, length: Long) {
        val playlist = old.playlist ?: return
        val key = Waves.key(old.mediaId) to Waves.key(new.mediaId)
        if (aligning?.first == key || main.currentPosition < 10_000 && length > 90_000) return
        aligning?.second?.cancel()
        aligning = key to scope.launch {
            try {
                val heard = Waves.of(old.mediaId) to Waves.of(new.mediaId)
                // A change makes the clip again, so close to the mix it waits until the song is over.
                while (main.currentMediaItem?.mediaId == old.mediaId && mix.startsMs - main.currentPosition < REMAKE_MS) delay(1000)
                Library.alignMix(playlist, old.toSong(), new.toSong(), heard)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("LunaMix", "Could not check a saved mix", e)
            }
        }
    }

    /** Like [step], for a mix that is made ahead as a clip. Null when it cannot be played, and an ordinary fade has to do. */
    private suspend fun clipStep(old: MediaItem, new: MediaItem, mix: CustomMix, length: Long): Long? {
        if (mix.outMs + mix.lengthMs * mix.speed > length + 500) return null // another version of the song now
        val starts = mix.startsMs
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
                    Log.w("LunaMix", "Could not make the mix", e)
                    null
                }
            }.also { clip = key to it }
        }
        if (mix.isMissed()) return null
        if (!making.isCompleted) return 250
        val file = making.await()?.takeIf { it.isFile } ?: return null
        if (left > LOAD_AHEAD_MS) return (left - LOAD_AHEAD_MS).coerceAtMost(500)
        val plan = Triple(main.currentTimeline.getUidOfPeriod(main.currentPeriodIndex), file.name, 0L)
        if (loaded != plan) {
            clipMix = mix
            helper.setMediaSource(clips.createMediaSource(MediaItem.fromUri(Uri.fromFile(file))))
            helper.setPlaybackSpeed(1f)
            helper.prepare()
            loaded = plan
        }
        if (left > 0) return left.coerceAtMost(250)
        if (helper.playbackState == Player.STATE_READY) playClip(mix)
        return 100
    }

    /**
     * The clip holds the end of the old song, the mix and the start of the new one, so [main] only has to be left and
     * joined while both play the same sound. Each time, whichever of the two is silent catches up with the other first.
     */
    internal suspend fun playClip(mix: CustomMix) {
        val starts = mix.startsMs
        val coming = coming()
        fun inNew() = mix.inMs + helper.currentPosition - mix.leadMs
        try {
            helperVolume.sleep = sleep
            helperVolume.mix = 0f
            helper.seekTo((main.currentPosition - starts).toLong())
            helper.play()
            val old = main.currentMediaItem?.mediaId
            if (!follow(helper, old, coming, { main.currentPosition - starts }) { main.currentPosition >= starts + MEET_MS - 60 }) return
            show(mix.lengthMs.toFloat()) { ((helper.currentPosition - mix.leadMs) / mix.lengthMs).toFloat() }
            swap(mainVolume, helperVolume)
            // The new song may start later than the mix, so until then the old one is still the current one.
            while (inNew() < 0) {
                if (!undisturbed(old, coming)) return
                delay(30)
            }
            if (!undisturbed(old, coming)) return
            main.seekTo(main.nextMediaItemIndex, inNew().toLong())
            val new = main.currentMediaItem?.mediaId
            val ends = mix.leadMs + mix.lengthMs
            follow(main, new, null, { inNew() }) { met ->
                helper.playbackState == Player.STATE_ENDED || helper.currentPosition >= ends + if (met) 0 else (mix.tailMs - 500).toInt()
            } && swap(helperVolume, mainVolume)
        } finally {
            Mixing.now.value = null
            mainVolume.mix = 1f
            main.setPlaybackSpeed(1f)
            drop()
        }
    }

    /**
     * Keeps the silent [player] at the place [target] says, until [until], which is told whether they have met.
     * False when the listener did something else: chose another song, changed what is [coming] or jumped, or when the clip failed.
     */
    private suspend fun follow(player: Player, song: String?, coming: Any?, target: () -> Double, until: (Boolean) -> Boolean): Boolean {
        val readings = mutableListOf<Double>()
        var met = false
        var last: Double? = null
        var readFrom = 0L
        var apart = 0.0
        var catchUpStarted = 0L
        var catchUpEnds = Long.MAX_VALUE
        fun catchUp() {
            val time = maxOf(CATCH_UP_MS, abs(apart) * 2)
            // Before the change, because it plays while the notification and others are still being told about it.
            catchUpStarted = SystemClock.elapsedRealtime()
            catchUpEnds = catchUpStarted + time.toLong()
            player.setPlaybackSpeed((1 - apart / time).toFloat())
        }
        while (true) {
            if (isHeld()) {
                if (!undisturbed(song, coming)) return false
                // Neither player starts again at once, so all that was measured is worth nothing now.
                met = false
                last = null
                readings.clear()
                catchUpEnds = Long.MAX_VALUE
                readFrom = SystemClock.elapsedRealtime() + 450
                player.setPlaybackSpeed(1f)
            } else if (!undisturbed(song, coming)) return false
            if (until(met)) break
            val now = SystemClock.elapsedRealtime()
            if (now >= catchUpEnds) {
                // A busy phone gets here late and has gone too far, but by a known amount.
                val change = 1 - player.playbackParameters.speed
                apart -= change * (now - catchUpStarted)
                Log.d("LunaMix", "Caught up, ${now - catchUpEnds} ms late, so ${apart.toInt()} ms are left")
                // A player that has just started says where it is up to 0.1 s wrong, so after its big catch-up only a new reading counts.
                if (abs(apart) > CLOSE_MS / 2 && abs(change) < BIG_CHANGE) catchUp() else {
                    catchUpEnds = Long.MAX_VALUE
                    readFrom = now + 450 // sound already on its way still has the old speed
                    player.setPlaybackSpeed(1f)
                }
            }
            if (main.isPlaying && helper.isPlaying) {
                val ahead = player.currentPosition - target()
                if (last != null && abs(ahead - last) > 2000) return false
                last = ahead
                if (catchUpEnds == Long.MAX_VALUE && now >= readFrom) {
                    if (readings.isEmpty()) readFrom = now
                    readings += ahead
                }
            } else {
                last = null // loading
                readings.clear()
            }
            // By the clock, because a busy screen can leave only a third of the readings, and there is little time to meet.
            if (readings.size >= READINGS && now - readFrom >= READ_MS) {
                apart = readings.average()
                readings.clear()
                met = abs(apart) <= CLOSE_MS / 2
                Log.d("LunaMix", "Clip and song are ${apart.toInt()} ms apart")
                if (!met) catchUp()
            }
            delay(30)
        }
        player.setPlaybackSpeed(1f)
        return true
    }

    /** The queue entry after this one, by its own ID, because a song can be queued twice. Null when nothing follows. */
    private fun coming(): Any? = main.nextMediaItemIndex.takeIf { it != C.INDEX_UNSET }?.let { main.currentTimeline.getWindow(it, Timeline.Window()).uid }

    private fun isHeld() = !main.playWhenReady || main.playbackSuppressionReason != Player.PLAYBACK_SUPPRESSION_REASON_NONE

    /**
     * Whether the mix can go on. While the listener has paused or is in a call it waits here, with the helper. False when
     * they chose something else than [song] or jumped, when the helper failed, or when something else than [next] follows
     * now, or nothing should. That is null once the queue has moved on. Nothing may wait between this and using the queue, or it can change again.
     */
    private suspend fun undisturbed(song: String?, next: Any?): Boolean {
        fun same() = helper.playerError == null && main.currentMediaItem?.mediaId == song &&
            (next == null || next == coming() && main.repeatMode != Player.REPEAT_MODE_ONE && SleepTimer.stop.value != SleepTimer.SongEnd)
        if (!isHeld()) return same()
        helper.pause()
        val at = main.currentPosition
        while (isHeld()) {
            if (!same() || main.playbackState == Player.STATE_IDLE) return false
            delay(30)
        }
        if (!same() || abs(main.currentPosition - at) > 1000) return false
        helper.play()
        return true
    }

    /** Tells the screens about the mix. Before the queue moves on, so they don't slide to the new song first. */
    private fun show(lengthMs: Float, progress: () -> Float) {
        val new = main.getMediaItemAt(main.nextMediaItemIndex)
        Mixing.now.value = Mixing((main.currentMediaItem ?: return).toSong(), new.toSong(), lengthMs, progress)
    }

    /** Both play the same sound here, so a straight line keeps it equally loud. */
    private suspend fun swap(from: Volume, to: Volume): Boolean {
        for (i in 1..4) {
            from.mix = 1 - i / 4f
            to.mix = i / 4f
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
     * The helper takes over the old song before the fade, while [main] still plays it. A player that starts only when
     * it is needed leaves a gap, because Android takes up to a few tenths of a second to let it be heard.
     */
    internal suspend fun blend(start: Long, fade: Long, handover: Handover, newFrom: Long = 0) {
        val coming = coming()
        try {
            helperVolume.sleep = sleep
            helperVolume.mix = 0f
            helper.seekTo(main.currentPosition)
            helper.play()
            val old = main.currentMediaItem?.mediaId
            if (!follow(helper, old, coming, { main.currentPosition.toDouble() }) { met -> main.currentPosition >= start + if (met) 0 else LATE_MS }) return
            show(fade.toFloat()) { (helper.currentPosition - start).toFloat() / fade }
            swap(mainVolume, helperVolume)
            if (!undisturbed(old, coming)) return
            main.seekTo(main.nextMediaItemIndex, newFrom)
            val next = main.currentMediaItem?.mediaId
            var from: Float? = null // the old song stays loud until the new one can be heard
            while (helper.playbackState != Player.STATE_ENDED && undisturbed(next, null)) {
                val gone = (helper.currentPosition - start).toFloat() / fade
                if (gone >= 1) return
                if (from == null && main.isPlaying && main.currentPosition > newFrom) from = gone.coerceAtLeast(0f)
                from?.let {
                    val (oldVolume, newVolume) = handover.volumes((gone - it) / (1 - it))
                    helperVolume.mix = oldVolume
                    mainVolume.mix = newVolume
                }
                delay(30)
            }
        } finally {
            Mixing.now.value = null
            mainVolume.mix = 1f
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
        const val CHOOSE_AHEAD_MS = 12_000.0 // time to make the clip of a mix, plus what it holds of the old song alone
        const val REMAKE_MS = 45_000 // time to make a clip again and load it
        const val READINGS = 8 // at least, in [READ_MS]
        const val READ_MS = 900L
        const val CATCH_UP_MS = 1000.0
        const val BIG_CHANGE = 0.3 // of the speed, for a gap over 0.3 s
        const val CLOSE_MS = 20 // two drum hits further apart than this start to sound like two
        const val MEET_AHEAD_MS = 6000L // room for two corrections and a last look
        const val LATE_MS = 800L
        const val WHOLE_MS = 300L // to change players in, once the old song is silent
    }
}

/** A short song gets a shorter blend, so the ones at its start and end cannot meet. */
internal fun fadeFor(seconds: Int, lengthMs: Long) = minOf(seconds * 1000L, lengthMs / 3)

/** Leaves out a quiet end, but no more than ten seconds, because that much may be part of the song. */
internal fun musicEnd(heardMs: Double, lengthMs: Long) = heardMs.toLong().coerceIn((lengthMs - 10_000).coerceAtLeast(0), lengthMs)

/** Equal-power curves: the two squares always add up to one, so the blend does not dip in the middle. */
internal fun fadeIn(progress: Float) = sin(progress.coerceIn(0f, 1f) * PI / 2).toFloat()
internal fun fadeOut(progress: Float) = cos(progress.coerceIn(0f, 1f) * PI / 2).toFloat()
