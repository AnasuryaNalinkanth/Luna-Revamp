package app.luna.player

import android.net.Uri
import android.os.Bundle
import androidx.core.os.bundleOf
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import com.metrolist.innertubex.pages.SongItem
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.text.Normalizer

/** What Luna remembers about a song in the queue and in downloads. */
@Serializable
data class Song(
    override val id: String,
    override val title: String,
    val artist: String,
    override val artwork: String? = null,
    val artistId: String? = null,
    val albumId: String? = null,
) : MusicItem {
    override val subtitle get() = artist
}

/** Whether every word of [search] is in the title or artist. Accents and capitals don't matter, so "bjork" finds Björk. */
internal fun Song.matches(search: String): Boolean {
    val words = plain("$title $artist")
    return plain(search).split(' ').all { it in words }
}

/** The songs that match, or when there are none, those that would with one letter wrong in each longer word. */
internal fun List<Song>.search(text: String): List<Song> = filter { it.matches(text) }.ifEmpty {
    val typed = plain(text).split(' ')
    filter { song ->
        val name = plain("${song.title} ${song.artist}")
        val words = name.split(' ')
        typed.all { word -> word in name || word.length >= 4 && words.any { startsAlmostWith(it, word) } }
    }
}

/** Whether [word] starts with [typed] once a letter is changed, added or left out, or two are swapped. */
private fun startsAlmostWith(word: String, typed: String): Boolean {
    val same = word.commonPrefixWith(typed).length
    val (rest, left) = word.drop(same) to typed.drop(same)
    return rest.drop(1).startsWith(left.drop(1)) || rest.startsWith(left.drop(1)) || rest.drop(1).startsWith(left) ||
        rest.length > 1 && left.length > 1 && rest[0] == left[1] && rest[1] == left[0] && rest.drop(2).startsWith(left.drop(2))
}

private fun plain(text: String) = Normalizer.normalize(text, Normalizer.Form.NFD).replace(accents, "").lowercase()

private val accents = Regex("\\p{Mn}")

/** Anything with a cover that can be shown in a shelf or a list. */
sealed interface MusicItem {
    val id: String
    val title: String
    val subtitle: String
    val artwork: String?
}

/** An album, artist or playlist on YouTube Music. */
@Serializable
data class Collection(
    override val id: String,
    override val title: String,
    override val subtitle: String,
    override val artwork: String?,
    val kind: Kind,
) : MusicItem {
    enum class Kind { ALBUM, ARTIST, PLAYLIST }
}

/** Fields added in later versions must not make older saved data unreadable, or the other way round. */
val lunaJson = Json {
    ignoreUnknownKeys = true
    coerceInputValues = true // a choice this version doesn't have becomes the default, instead of losing everything saved with it
}

fun SongItem.toSong() =
    Song(id, title, artists.joinToString { it.name }, thumbnail, artists.firstNotNullOfOrNull { it.id }, album?.id)

/**
 * `luna:<songId>`, or `luna:<songId>/<videoId>` when the song has been fixed. The replacement is part of the address,
 * so a player or download that already started can never switch to another file halfway.
 */
fun songUri(id: String): Uri {
    val fix = BrokenSongs.fixes.value[id]
    Log.knowSong(id)
    fix?.let(Log::knowSong)
    return Uri.parse(songAddress(id, fix))
}

internal fun songAddress(id: String, fix: String?) = if (fix == null) "luna:$id" else "luna:$id/$fix"

/** Which video to stream for the part of the address after `luna:`. */
internal fun videoIn(address: String) = address.substringAfter('/')

fun Song.toMediaItem(): MediaItem = MediaItem.Builder()
    .setMediaId(id)
    .setUri(songUri(id))
    .setMediaMetadata(
        MediaMetadata.Builder().setTitle(title).setArtist(artist).setArtworkUri(artwork?.let(Uri::parse))
            .setExtras(bundleOf("artistId" to artistId, "albumId" to albumId)).build(),
    ).build()

fun MediaItem.toSong() = Song(
    mediaId,
    mediaMetadata.title?.toString().orEmpty(),
    mediaMetadata.artist?.toString().orEmpty(),
    mediaMetadata.artworkUri?.toString(),
    mediaMetadata.extras?.getString("artistId"),
    mediaMetadata.extras?.getString("albumId"),
)

/** The same entry of the queue, playing the version its song has now. */
fun MediaItem.withAddress(): MediaItem = buildUpon().setUri(songUri(mediaId)).build()

private const val SUGGESTED = "suggested"

/** Marks a song Luna queued by itself, which it may then move. */
fun MediaItem.suggested(yes: Boolean = true): MediaItem {
    if (yes == isSuggested) return this
    val extras = Bundle(mediaMetadata.extras ?: Bundle()).apply { putBoolean(SUGGESTED, yes) }
    return buildUpon().setMediaMetadata(mediaMetadata.buildUpon().setExtras(extras).build()).build()
}

val MediaItem.isSuggested get() = mediaMetadata.extras?.getBoolean(SUGGESTED) == true

private const val PLAYLIST = "playlist"

/** Marks a song as queued from one of the listener's playlists, whose own mix then applies. */
fun MediaItem.from(playlist: Long?): MediaItem {
    if (playlist == null) return this
    val extras = Bundle(mediaMetadata.extras ?: Bundle()).apply { putLong(PLAYLIST, playlist) }
    return buildUpon().setMediaMetadata(mediaMetadata.buildUpon().setExtras(extras).build()).build()
}

val MediaItem.playlist get() = mediaMetadata.extras?.takeIf { it.containsKey(PLAYLIST) }?.getLong(PLAYLIST)
