package app.luna.player

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import androidx.media3.common.Player
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.pow

/**
 * How many decibels YouTube says each video is above its usual loudness. Kept outside the cache, because a song on the
 * phone plays without asking YouTube again. A song it never asked about plays as it is.
 */
object Loudness {
    private lateinit var file: SharedPreferences
    private val _known = MutableStateFlow(emptyMap<String, Float>())
    val known: StateFlow<Map<String, Float>> = _known

    fun init(context: Context) {
        file = context.getSharedPreferences("loudness", Context.MODE_PRIVATE)
        _known.value = file.all.mapNotNull { (id, db) -> (db as? Float)?.let { id to it } }.toMap()
    }

    @Synchronized
    fun learn(videoId: String, db: Double) {
        if (!db.isFinite() || _known.value[videoId] == db.toFloat()) return
        _known.value += videoId to db.toFloat()
        file.edit { putFloat(videoId, db.toFloat()) }
    }

    private val asked = mutableSetOf<String>()

    /**
     * Has [ask] find out about a song that plays from the phone, and was put there before Luna kept this. Once for each
     * song until Luna restarts, and ahead of time, because a song that gets quieter while it plays would be noticed.
     * So not when it is [playing] too, queued twice or on repeat.
     */
    suspend fun learnAhead(songId: String, playing: String?, ask: suspend (String) -> Unit) {
        val videoId = videoIn(Waves.key(songId))
        if (playing != null && videoIn(Waves.key(playing)) == videoId) return
        if (!Settings.now.value.evenLoudness || videoId in _known.value || !asked.add(videoId)) return
        try {
            ask(videoId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("LunaPlayer", "Could not ask how loud $songId is", e)
        }
    }

    /** What to multiply this song by. Loud songs are turned down, and quiet ones stay, because louder would distort them. */
    fun gain(songId: String): Float =
        if (Settings.now.value.evenLoudness) _known.value[videoIn(Waves.key(songId))]?.let(::gainFor) ?: 1f else 1f
}

internal fun gainFor(db: Float) = 10f.pow(-db.coerceIn(0f, 20f) / 20)

/**
 * The only one that sets how loud [player] is. Three things want a say: how loud its [song] is by itself, a mix and the
 * sleep timer. Each sets its own part, so none has to know or put back what another did.
 */
class Volume(private val player: Player, private val song: () -> String?) {
    var mix = 1f
        set(value) { field = value; apply() }
    var sleep = 1f
        set(value) { field = value; apply() }

    /** Call it when the song or what is known of it changed. */
    fun apply() {
        val volume = mix * sleep * (song()?.let(Loudness::gain) ?: 1f)
        if (player.volume != volume) player.volume = volume
    }
}
