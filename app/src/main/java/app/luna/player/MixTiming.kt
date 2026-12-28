package app.luna.player

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable

/** The furthest two songs drifted apart while both could be heard, as reported by the players. */
@Serializable
data class MixTime(val songs: String, val worstMs: Int)

/** The last ten beat-matched mixes. They decide whether two players keep time well enough for the mixing editor. */
object MixTiming {
    private lateinit var file: SharedPreferences
    private val _last = MutableStateFlow(emptyList<MixTime>())

    /** Newest first. */
    val last: StateFlow<List<MixTime>> = _last

    fun init(context: Context) {
        file = context.getSharedPreferences("mix_timing", Context.MODE_PRIVATE)
        _last.value = file.getString("last", null)?.let { runCatching { lunaJson.decodeFromString<List<MixTime>>(it) }.getOrNull() }.orEmpty()
    }

    fun add(time: MixTime) {
        _last.value = (listOf(time) + _last.value).take(10)
        file.edit { putString("last", lunaJson.encodeToString(_last.value)) }
    }
}

internal const val CLOSE_MS = 20 // two drum hits further apart than this start to sound like two

internal fun summary(times: List<MixTime>) = "${times.count { it.worstMs <= CLOSE_MS }} of ${times.size} stayed within $CLOSE_MS ms of the beat"
