package app.luna.player

import android.content.Context
import android.util.AtomicFile
import android.util.Log
import kotlinx.serialization.Serializable
import java.io.File
import java.io.FileNotFoundException

@Serializable
data class SavedQueue(
    val songs: List<Song>,
    val index: Int,
    val positionMs: Long,
    val repeatMode: Int = 0,
    /** For each song, the listener's playlist it was queued from. */
    val playlists: List<Long?> = emptyList(),
    /** For each song, whether Luna added it by itself. */
    val suggested: List<Boolean> = emptyList(),
)

/** The queue on disk. AtomicFile keeps the previous copy if the app is killed while saving. */
class QueueFile(file: File) {
    private val file = AtomicFile(file)

    companion object {
        fun of(context: Context) = QueueFile(File(context.filesDir, "queue.json"))
    }

    @Synchronized
    fun save(queue: SavedQueue) {
        val out = file.startWrite()
        try {
            out.write(lunaJson.encodeToString(queue).toByteArray())
            file.finishWrite(out)
        } catch (e: Exception) {
            file.failWrite(out)
            Log.w("LunaQueue", "Could not save the queue", e)
        }
    }

    fun load(): SavedQueue? = try {
        lunaJson.decodeFromString<SavedQueue>(file.readFully().decodeToString()).takeIf { it.index in it.songs.indices }
    } catch (e: FileNotFoundException) {
        null
    } catch (e: Exception) {
        Log.w("LunaQueue", "Could not read the saved queue", e)
        null
    }
}
