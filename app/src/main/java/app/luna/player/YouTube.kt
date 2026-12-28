package app.luna.player

import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import com.metrolist.innertubex.InnerTube
import com.metrolist.innertubex.InnerTubeLogLevel
import com.metrolist.innertubex.InnerTubeLogger
import com.metrolist.innertubex.cipher.YouTubeCipherService
import com.metrolist.innertubex.extraction.ContentHints
import com.metrolist.innertubex.extraction.ExtractedStream
import com.metrolist.innertubex.extraction.InnerTubeExtractor
import com.metrolist.innertubex.extraction.StreamResolveException
import com.metrolist.innertubex.extraction.YtConfigParserImpl
import com.metrolist.innertubex.pages.SearchFilter
import com.metrolist.innertubex.pages.SongItem
import com.metrolist.innertubex.pages.searchPage
import com.metrolist.innertubex.pages.watchQueue
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import java.io.IOException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.ConcurrentHashMap
import javax.net.ssl.SSLException
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes

/** Everything Luna asks YouTube for. One instance for the life of the app, because it learns which clients work. */
object YouTube {
    private val http = HttpClient(OkHttp)
    // Messages only: event details can hold signed links.
    private val logger = InnerTubeLogger { if (it.level >= InnerTubeLogLevel.WARN) Log.w("LunaYouTube", "${it.tag}: ${it.message}") }
    private val tube = InnerTube(http, logger = logger)
    private val cipher = YouTubeCipherService(http, logger = logger)
    private val extractor =
        InnerTubeExtractor(YtConfigParserImpl(http, tube, logger = logger, cipherService = cipher), cipher, tube, logger = logger)
    private val hints = ContentHints().withStreamCapabilities(allowHls = false, allowSabr = false)

    private val streams = ConcurrentHashMap<String, ExtractedStream>()
    private val rejected = ConcurrentHashMap<String, Set<String>>()

    suspend fun searchSongs(query: String): List<Song> =
        tube.searchPage(query, SearchFilter.SONGS).items.filterIsInstance<SongItem>().map { it.toSong() }

    /** YouTube Music's own radio for a song. */
    suspend fun similarSongs(videoId: String): List<Song> =
        tube.watchQueue(videoId = videoId, playlistId = "RDAMVM$videoId").items.items.map { it.toSong() }

    suspend fun prewarm() = extractor.prewarm()

    /** An audio-only stream, reused until its link is about to expire. */
    suspend fun stream(videoId: String): ExtractedStream {
        streams[videoId]?.takeIf { s -> s.expiresAt?.let { it - Clock.System.now() > 5.minutes } ?: false }?.let { return it }
        val started = System.nanoTime()
        val stream = try {
            extractor.extract(videoId, hints, excludedClients = rejected[videoId].orEmpty())
                ?: throw IOException("YouTube returned no playable stream")
        } catch (e: Exception) {
            rejected.remove(videoId) // start fresh next time, or a song could stay blocked until Luna restarts
            throw e
        }
        Log.i("LunaYouTube", "stream from ${stream.clientName} ${stream.codecs} ${stream.bitrate} in ${(System.nanoTime() - started) / 1_000_000} ms")
        streams[videoId] = stream
        return stream
    }

    /** YouTube refused this link, so the next [stream] call tries a different client. */
    fun reject(videoId: String) {
        val failed = streams.remove(videoId) ?: return
        rejected.merge(videoId, setOf(failed.profileId), Set<String>::plus)
    }
}

/**
 * True when nothing answered, so the song may be fine. An answer such as "unavailable" or a 403 is about the song.
 */
@OptIn(UnstableApi::class)
internal fun isConnectionFailure(error: Throwable): Boolean = generateSequence(error) { it.cause }.any {
    when (it) {
        is StreamResolveException -> it.reason == StreamResolveException.Reason.NETWORK
        is HttpDataSource.InvalidResponseCodeException -> false
        is HttpDataSource.HttpDataSourceException -> true
        else -> it is UnknownHostException || it is SocketException || it is SocketTimeoutException || it is SSLException
    }
}
