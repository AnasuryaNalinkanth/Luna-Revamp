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

/**
 * `luna:<songId>`, or `luna:<songId>/<videoId>` when the song has been fixed. The replacement is part of the address,
 * so a player or download that already started can never switch to another file halfway.
 */
fun songUri(id: String): Uri = Uri.parse(songAddress(id, BrokenSongs.fixes.value[id]))

internal fun songAddress(id: String, fix: String?) = if (fix == null) "luna:$id" else "luna:$id/$fix"

/** Which video to stream for the part of the address after `luna:`. */
internal fun videoIn(address: String) = address.substringAfter('/')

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
