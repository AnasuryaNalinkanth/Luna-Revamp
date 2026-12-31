package app.luna.player

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import com.metrolist.innertubex.extraction.AudioQuality
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable

/** How one song gives way to the next. One choice, so two ways can never be on at once. */
enum class Transition { OFF, CROSSFADE, MIX }

/** How the mini player looks. Saved by name, so rename one and everyone who chose it gets the default. */
enum class MiniStyle(val title: String) { CARD("Card"), PANEL("Panel"), SLIM("Slim"), COVER("Cover"), BAR("One bar"), BIG("Big") }

/** How big the lines on the lyrics screen are. */
enum class LyricsSize { NORMAL, LARGE }

object Settings {
    @Serializable
    data class Values(
        val autoSkip: Boolean = true,
        val hideAi: Boolean = false,
        /** Whether music and downloads carry on after Luna is swiped away from recent apps. */
        val runWhenClosed: Boolean = false,
        /** Home offers to bring in a YouTube Music library until the listener says no. */
        val offerImport: Boolean = true,
        val streaming: AudioQuality = AudioQuality.AUTO,
        val downloading: AudioQuality = AudioQuality.HIGH,
        /** Whether loud songs are turned down, see [Loudness]. */
        val evenLoudness: Boolean = true,
        val transition: Transition = Transition.OFF,
        val crossfadeSeconds: Int = 6,
        val miniPlayer: MiniStyle = MiniStyle.CARD,
        /** Whether the player and albums take their colours from the cover. Otherwise they are Luna's own. */
        val coverColours: Boolean = true,
        /** Whether the old cover drifts off as grains while two songs mix. */
        val mixAnimation: Boolean = true,
        /** Whether [AudioCheck] notes how each change of songs goes. */
        val checkAudio: Boolean = false,
        /** Whether what is typed in Search goes to YouTube before the listener presses search. */
        val suggestSearches: Boolean = true,
        val lyricsSize: LyricsSize = LyricsSize.NORMAL,
        /** Whether [Lrclib] is asked for lyrics that YouTube Music doesn't have. */
        val lrclib: Boolean = true,
        /** Newest first. */
        val searches: List<String> = emptyList(),
    )

    private lateinit var file: SharedPreferences
    private val _now = MutableStateFlow(Values())
    val now: StateFlow<Values> = _now

    fun init(context: Context) {
        file = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
        _now.value = file.getString("values", null)?.let { runCatching { lunaJson.decodeFromString<Values>(it) }.getOrNull() }
            ?: Values(autoSkip = file.getBoolean("autoSkip", true)) // where alpha 3 and 4 kept it
    }

    fun change(values: Values) {
        _now.value = values
        file.edit { putString("values", lunaJson.encodeToString(values)) }
    }
}

/** When the music stops, or null when it doesn't. One value, so that two timers can never run at once. [PlaybackService] does the stopping. */
object SleepTimer {
    sealed interface Stop
    data class At(val clockMs: Long) : Stop
    data object SongEnd : Stop

    val stop = MutableStateFlow<Stop?>(null)
}
