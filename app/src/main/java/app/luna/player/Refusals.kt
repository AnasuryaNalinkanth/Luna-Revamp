package app.luna.player

import android.os.SystemClock
import com.metrolist.innertubex.extraction.StreamResolveException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.IOException

/** YouTube is turning every song away for now, so there may be nothing wrong with this one. */
class YouTubeRefuses : IOException("YouTube is refusing songs right now")

/**
 * Stops asking YouTube for songs while it refuses them all, because asking on can make it last longer.
 * A refusal looks the same as a song that needs an account, so it takes two different songs with none played in between.
 */
class Refusals(private val now: () -> Long = SystemClock::elapsedRealtime, private val clock: () -> Long = System::currentTimeMillis) {
    private var suspect: String? = null
    private var pausedUntil = 0L
    private var pause = 0L
    private val _askAgainAt = MutableStateFlow<Long?>(null)

    /** The time of day from which Luna asks again. Null once YouTube has given a song. */
    val askAgainAt: StateFlow<Long?> = _askAgainAt

    @Synchronized
    fun isPaused() = now() < pausedUntil

    @Synchronized
    fun answered() {
        suspect = null
        pause = 0
        pausedUntil = 0
        _askAgainAt.value = null
    }

    /** YouTube asked for an account to play [videoId]. True when it is refusing every song, which starts a pause, twice as long each time. */
    @Synchronized
    fun refused(videoId: String): Boolean {
        if (isPaused()) return true // asked before the pause began
        if (pause == 0L && (suspect ?: videoId) == videoId) {
            suspect = videoId
            return false
        }
        pause = (pause * 2).coerceIn(30_000, 480_000)
        pausedUntil = now() + pause
        _askAgainAt.value = clock() + pause
        return true
    }
}

internal fun isRefusal(error: Throwable) = generateSequence(error) { it.cause }.any { it is YouTubeRefuses }

/** YouTube wants an account for this, so asking again right away gets the same answer. */
internal fun needsAccount(error: Throwable) = generateSequence(error) { it.cause }.filterIsInstance<StreamResolveException>()
    .any { failure -> asksForAccount(failure.diagnostics?.attempts.orEmpty().map { it.outcome }) }

internal fun asksForAccount(outcomes: List<String>) = "playability:LOGIN_REQUIRED" in outcomes
