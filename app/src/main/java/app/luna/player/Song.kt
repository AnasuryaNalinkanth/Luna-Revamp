package app.luna.player

import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import com.metrolist.innertubex.pages.SongItem
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** What Luna remembers about a song in the queue and in downloads. */
@Serializable
data class Song(val id: String, val title: String, val artist: String, val artwork: String? = null)

/** Fields added in later versions must not make older saved data unreadable, or the other way round. */
val lunaJson = Json { ignoreUnknownKeys = true }

fun SongItem.toSong() = Song(id, title, artists.joinToString { it.name }, thumbnail)

fun songUri(id: String): Uri = Uri.parse("luna:$id")

fun Song.toMediaItem(): MediaItem = MediaItem.Builder()
    .setMediaId(id)
    .setUri(songUri(id))
    .setMediaMetadata(
        MediaMetadata.Builder().setTitle(title).setArtist(artist).setArtworkUri(artwork?.let(Uri::parse)).build(),
    ).build()

fun MediaItem.toSong() = Song(
    mediaId,
    mediaMetadata.title?.toString().orEmpty(),
    mediaMetadata.artist?.toString().orEmpty(),
    mediaMetadata.artworkUri?.toString(),
)
