package app.luna.player

import android.content.Context
import android.net.ConnectivityManager
import android.util.Log
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Lets Auto Mix choose which of the songs Luna queued by itself comes next, as a DJ would. Songs the listener queued
 * or moved stay where they are, and so does everything behind them.
 */
class NextSong(context: Context, private val player: Player, private val scope: CoroutineScope) {
    private val network = context.getSystemService(ConnectivityManager::class.java)
    private var choosing: Pair<Any, Job>? = null

    /** False while the next song may still change. Call it once the current song is likely to be heard to its end. */
    fun isSettled(): Boolean {
        val current = player.currentTimeline.getUidOfPeriod(player.currentPeriodIndex)
        val late = player.duration - player.currentPosition < LATEST_MS
        choosing?.takeIf { it.first == current }?.second?.let {
            if (late) it.cancel()
            return late || it.isCompleted
        }
        choosing?.second?.cancel()
        if (late || movable().size < 2) return true
        choosing = current to scope.launch { choose() }
        return false
    }

    private fun movable(): List<MediaItem> =
        (player.currentMediaItemIndex + 1 until player.mediaItemCount).asSequence().map(player::getMediaItemAt).takeWhile { it.isSuggested }.take(CHOICES).toList()

    private suspend fun choose() {
        val old = player.currentMediaItem?.mediaId ?: return
        val songs = movable().map { it.mediaId }
        try {
            val playing = Waves.of(old)
            if (playing.beatsAt(playing.endMs).strength < STEADY) return // nothing can be mixed into it, so there is nothing to look for
            var listens = if (network.isActiveNetworkMetered) 0 else MOST_LISTENS
            val best = firstGood(songs, { id -> Waves.known(id)?.let { match(playing, it) } }) { id ->
                if (listens-- <= 0) null else try {
                    match(playing, Waves.startOf(id))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w("LunaMix", "Could not hear whether $id fits: ${e.message}")
                    0
                }
            }
            Log.d("LunaMix", "Next after $old: $best of $songs")
            // The listener may have changed the queue meanwhile.
            if (best == null || player.currentMediaItem?.mediaId != old || movable().map { it.mediaId } != songs) return
            player.moveMediaItem(player.currentMediaItemIndex + 1 + songs.indexOf(best), player.currentMediaItemIndex + 1)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("LunaMix", "Could not choose the next song: ${e.message}")
        }
    }

    private companion object {
        const val CHOICES = 10
        const val MOST_LISTENS = 3
        const val LATEST_MS = 100_000L // leaves time to listen to all of the chosen song and make the mix
    }
}

/**
 * The first song that is a [GOOD_MATCH], or else the best there is, or null when none can be mixed into. What is [known]
 * costs nothing, so all of that is looked at before [listen] fetches anything. [listen] gives null to stop.
 */
internal suspend fun firstGood(songs: List<String>, known: suspend (String) -> Int?, listen: suspend (String) -> Int?): String? {
    val scores = linkedMapOf<String, Int>()
    for (ask in listOf(known, listen)) for (id in songs) {
        if (id in scores) continue
        val score = ask(id) ?: if (ask === listen) break else continue
        if (score >= GOOD_MATCH) return id
        scores[id] = score
    }
    return songs.filter { (scores[it] ?: 0) > 0 }.maxByOrNull { scores.getValue(it) }
}
