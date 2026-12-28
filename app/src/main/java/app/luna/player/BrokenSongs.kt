package app.luna.player

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

/** What Luna knows about songs that won't play: which ones, what replaces them, and whether to skip them. */
object BrokenSongs {
    /** Failures in a row before Luna stops skipping. By then the connection is a likelier cause than the songs. */
    const val MAX_SKIPS = 3

    private lateinit var settings: SharedPreferences
    private lateinit var fixesFile: SharedPreferences
    private val _failed = MutableStateFlow(emptySet<String>())
    private val _fixes = MutableStateFlow(emptyMap<String, String>())
    private val _autoSkip = MutableStateFlow(true)

    /** IDs of songs that failed since Luna started. Not saved, because many failures are temporary. */
    val failed: StateFlow<Set<String>> = _failed

    /** Song ID to the ID of the video that plays instead. */
    val fixes: StateFlow<Map<String, String>> = _fixes
    val autoSkip: StateFlow<Boolean> = _autoSkip

    fun init(context: Context) {
        settings = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
        fixesFile = context.getSharedPreferences("fixes", Context.MODE_PRIVATE)
        _autoSkip.value = settings.getBoolean("autoSkip", true)
        _fixes.value = fixesFile.all.mapValues { it.value as String }
    }

    fun setAutoSkip(on: Boolean) {
        _autoSkip.value = on
        settings.edit { putBoolean("autoSkip", on) }
    }

    fun markFailed(songId: String) = _failed.update { it + songId }

    fun markPlayed(songId: String) = _failed.update { it - songId }

    /** Plays [videoId] whenever [songId] is asked for. Null goes back to the original. */
    fun fix(songId: String, videoId: String?) {
        _fixes.update { if (videoId == null) it - songId else it + (songId to videoId) }
        fixesFile.edit { putString(songId, videoId) } // null removes it
        markPlayed(songId)
    }
}
