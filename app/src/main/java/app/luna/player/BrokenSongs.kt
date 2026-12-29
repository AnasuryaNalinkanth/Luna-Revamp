package app.luna.player

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

/** What Luna knows about songs that won't play: which ones, and what replaces them. */
object BrokenSongs {
    /** Failures in a row before Luna stops skipping and plays downloads. Catches failures that [isConnectionFailure] misses. */
    const val MAX_SKIPS = 3

    private lateinit var fixesFile: SharedPreferences
    private val _failed = MutableStateFlow(emptyMap<String, String>())
    private val _fixes = MutableStateFlow(emptyMap<String, String>())

    /** Song ID to why it failed, since Luna started. Not saved, because many failures are temporary. */
    val failed: StateFlow<Map<String, String>> = _failed

    /** Song ID to the ID of the video that plays instead. */
    val fixes: StateFlow<Map<String, String>> = _fixes

    fun init(context: Context) {
        fixesFile = context.getSharedPreferences("fixes", Context.MODE_PRIVATE)
        _fixes.value = fixesFile.all.mapValues { it.value as String }
    }

    fun markFailed(songId: String, reason: String) = _failed.update { it + (songId to reason) }

    fun markPlayed(songId: String) = _failed.update { it - songId }

    /** YouTube was refusing everything, so the songs that failed may be fine. */
    fun clearFailed() { _failed.value = emptyMap() }

    /** Plays [videoId] whenever [songId] is asked for. Null goes back to the original. */
    fun fix(songId: String, videoId: String?) {
        _fixes.update { if (videoId == null) it - songId else it + (songId to videoId) }
        fixesFile.edit { putString(songId, videoId) } // null removes it
        markPlayed(songId)
    }
}
