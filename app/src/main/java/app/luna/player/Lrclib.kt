package app.luna.player

import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.io.IOException
import java.text.Normalizer
import kotlin.math.abs

/** lrclib.net, a free collection of lyrics that anybody can add to. It is told a song's title and first artist, and nothing else. */
object Lrclib {
    @Serializable
    internal data class Track(
        val trackName: String? = null, val artistName: String? = null, val duration: Double? = null,
        val plainLyrics: String? = null, val syncedLyrics: String? = null,
    )

    private val http by lazy { HttpClient(OkHttp) }

    suspend fun find(song: Song, lengthMs: Long): SongLyrics? {
        // Its exact lookup needs the artists spelled as they are there, so Luna searches and picks for itself.
        val answer = http.get("https://lrclib.net/api/search") {
            parameter("track_name", bare(song.title))
            parameter("artist_name", song.artist.split(between).first().ifBlank { song.artist })
            header(HttpHeaders.UserAgent, "Luna (https://github.com/AnasuryaNalinkanth/Luna-Revamp)")
        }
        if (answer.status.value != 200) throw IOException("LRCLIB answered ${answer.status.value}")
        val text = answer.bodyAsText()
        return withContext(Dispatchers.Default) { pick(lunaJson.decodeFromString(text), song, lengthMs) }
    }

    /** The lyrics of the same song at the same length, because a live or longer version has other times. Ones that follow the song come first. */
    internal fun pick(tracks: List<Track>, song: Song, lengthMs: Long): SongLyrics? {
        fun off(track: Track) = track.duration?.let { abs(it - lengthMs / 1000.0) } ?: Double.MAX_VALUE
        val same = tracks.filter { off(it) <= 2 && letters(bare(it.trackName.orEmpty())) == letters(bare(song.title)) && artists(it.artistName.orEmpty()).any(artists(song.artist)::contains) }
            .sortedBy(::off)
        return same.firstNotNullOfOrNull { timedLyrics(parseLrc(it.syncedLyrics.orEmpty()), SongLyrics.Source.LRCLIB) }
            ?: same.firstNotNullOfOrNull { plainLyrics(it.plainLyrics.orEmpty(), SongLyrics.Source.LRCLIB) }
    }

    private val extras = Regex("""\s*[(\[](feat|ft|featuring|with|official|lyrics?|audio|video)\b[^)\]]*[)\]]|\s+(feat|ft|featuring)\b\.?\s.*""", RegexOption.IGNORE_CASE)
    private val between = Regex("""\s*[,;&/]\s*|\s+(feat\.?|ft\.?|featuring|and|x)\s+""", RegexOption.IGNORE_CASE)

    /** Without guests and notes such as "Official Video", which not everybody writes. "Live" and "Remix" stay, because those are other versions. */
    private fun bare(title: String) = title.replace(extras, "").trim().ifEmpty { title }

    private fun artists(names: String) = names.split(between).map(::letters).filter { it.isNotEmpty() }

    /** Accents and signs are often left out, so they don't count. */
    private fun letters(text: String) = Normalizer.normalize(text, Normalizer.Form.NFD).filter { it.isLetterOrDigit() }.lowercase().ifEmpty { text.trim() }
}
