package app.luna.player

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import com.metrolist.innertubex.InnerTube
import com.metrolist.innertubex.InnerTubeLogLevel
import com.metrolist.innertubex.InnerTubeLogger
import com.metrolist.innertubex.cipher.YouTubeCipherService
import com.metrolist.innertubex.extraction.AudioQuality
import com.metrolist.innertubex.extraction.ContentHints
import com.metrolist.innertubex.extraction.ExtractedStream
import com.metrolist.innertubex.extraction.InnerTubeExtractor
import com.metrolist.innertubex.extraction.StreamResolveException
import com.metrolist.innertubex.extraction.YtConfigParserImpl
import com.metrolist.innertubex.models.YouTubeClient
import com.metrolist.innertubex.models.response.AccountMenuResponse
import com.metrolist.innertubex.models.response.GetSearchSuggestionsResponse
import com.metrolist.innertubex.pages.AlbumItem
import com.metrolist.innertubex.pages.ArtistItem
import com.metrolist.innertubex.pages.PageContinuation
import com.metrolist.innertubex.pages.PlaylistItem
import com.metrolist.innertubex.pages.SearchFilter
import com.metrolist.innertubex.pages.Section
import com.metrolist.innertubex.pages.SongItem
import com.metrolist.innertubex.pages.YTItem
import com.metrolist.innertubex.pages.albumPage
import com.metrolist.innertubex.pages.artistPage
import com.metrolist.innertubex.pages.browsePage
import com.metrolist.innertubex.pages.home
import com.metrolist.innertubex.pages.lyrics
import com.metrolist.innertubex.pages.moreItems
import com.metrolist.innertubex.pages.moreSections
import com.metrolist.innertubex.pages.playlistPage
import com.metrolist.innertubex.pages.searchPage
import com.metrolist.innertubex.pages.syncedLyrics
import com.metrolist.innertubex.pages.watchQueue
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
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
    /** The library prepares its own anonymous client this way, but expects the app to do it for a signed-in one. */
    private val accountHttp by lazy { http.config { install(ContentNegotiation) { json(Json { ignoreUnknownKeys = true }) } } }
    // Messages only: event details can hold signed links. They name the kind of request, never what was asked. Only after "): " can
    // one repeat what a page of YouTube's said, so that is left out.
    private val logger = InnerTubeLogger { if (it.level >= InnerTubeLogLevel.WARN) Log.w("LunaYouTube", "${it.tag}: ${it.message.substringBefore("): ")}") }

    /** One anonymous visitor in YouTube's eyes, used only for streaming. */
    private class Session {
        private val tube = InnerTube(http, logger = logger)
        private val cipher = YouTubeCipherService(http, logger = logger)
        val extractor =
            InnerTubeExtractor(YtConfigParserImpl(http, tube, logger = logger, cipherService = cipher), cipher, tube, logger = logger)
    }

    @Volatile private var session = Session()
    private var renewedAt: Long? = null

    /** For search and pages. Separate, because browsing can change the visitor, which breaks a song lookup that is under way. */
    private val tube = InnerTube(http, logger = logger)
    private val hints = ContentHints().withStreamCapabilities(allowHls = false, allowSabr = false)

    private val streams = ConcurrentHashMap<Pair<String, AudioQuality>, ExtractedStream>()
    private val rejected = ConcurrentHashMap<String, Set<String>>()
    val refusals = Refusals()

    suspend fun searchSongs(query: String): List<Song> =
        tube.searchPage(query, SearchFilter.SONGS).items.filterIsInstance<SongItem>().map { it.toSong() }

    /** YouTube Music's own radio for a song. */
    suspend fun similarSongs(videoId: String): List<Song> =
        tube.watchQueue(videoId = videoId, playlistId = "RDAMVM$videoId").items.items.map { it.toSong() }

    /** Title, artist and cover of a song that only its ID is known of. Null when there is none, and a newer ID when YouTube Music replaced it. */
    suspend fun song(videoId: String): Song? = tube.watchQueue(videoId = videoId).run {
        items.items.find { it.id == videoId } ?: currentIndex?.let(items.items::getOrNull)
    }?.toSong()

    /** The album whose songs are in [list], a playlist YouTube Music makes for every album. */
    suspend fun albumOf(list: String): String? =
        tube.playlistPage(list, false)?.items?.items?.firstNotNullOfOrNull { (it as? SongItem)?.album?.id }

    /** Null when YouTube Music has none for exactly this video. */
    suspend fun lyrics(videoId: String): SongLyrics? {
        val watch = tube.watchQueue(videoId = videoId)
        val page = watch.lyricsBrowseId ?: return if (watch.items.items.isEmpty()) throw NoAnswer() else null
        var failed: Exception? = null
        val timed = try {
            tube.syncedLyrics(page)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (isConnectionFailure(e)) throw e
            failed = e
            null // they come from another client than the plain ones, which may still answer
        }
        return timed?.let { timedLyrics(it.lines.map { line -> SongLyrics.Line(line.startMillis, line.text) }, SongLyrics.Source.YOUTUBE) }
            ?: tube.lyrics(page)?.let { plainLyrics(it.text, SongLyrics.Source.YOUTUBE) }
            ?: failed?.let { throw it } // half an answer doesn't mean that there are none
    }

    /** What YouTube Music thinks is being typed. */
    suspend fun suggestions(typed: String): List<String> =
        tube.getSearchSuggestions(YouTubeClient.WEB_REMIX, typed).body<GetSearchSuggestionsResponse>().words()

    suspend fun search(query: String, kind: Collection.Kind): List<Collection> {
        val filter = when (kind) {
            Collection.Kind.ALBUM -> SearchFilter.ALBUMS
            Collection.Kind.ARTIST -> SearchFilter.ARTISTS
            Collection.Kind.PLAYLIST -> SearchFilter.COMMUNITY_PLAYLISTS
        }
        return tube.searchPage(query, filter).items.mapNotNull { it.toMusicItem() as? Collection }
    }

    /** YouTube sends Home a few shelves at a time. Three rounds fill a good scroll. */
    suspend fun home(): List<Shelf> {
        var page = tube.home(null) ?: throw NoAnswer()
        val sections = page.sections.toMutableList()
        repeat(2) {
            page = tube.moreSections(page.continuation ?: return@repeat, false) ?: return@repeat
            sections += page.sections
        }
        return sections.toShelves()
    }

    suspend fun details(kind: Collection.Kind, id: String): Details = when (kind) {
        Collection.Kind.ALBUM -> (tube.albumPage(id) ?: throw NoAnswer()).run {
            val songs = songs + rest(songsContinuation).filterIsInstance<SongItem>()
            val cover = album.thumbnail
            Details(
                album.toMusicItem() as Collection,
                songs.map { it.toSong().run { copy(artwork = artwork ?: cover, albumId = albumId ?: id) } },
                sections.toShelves(),
            )
        }
        Collection.Kind.ARTIST -> (tube.artistPage(id) ?: throw NoAnswer()).run {
            val (songs, others) = sections.partition { section -> section.items.all { it is SongItem } }
            Details(
                artist.toMusicItem() as Collection,
                songs.flatMap { it.items }.map { (it as SongItem).toSong() }.distinctBy { it.id },
                others.toShelves(),
            )
        }
        Collection.Kind.PLAYLIST -> (tube.playlistPage(id, false) ?: throw NoAnswer()).run {
            Details(
                playlist.toMusicItem() as Collection,
                (items.items + rest(items.continuation)).filterIsInstance<SongItem>().map { it.toSong() }.distinctBy { it.id },
                sections.toShelves(),
            )
        }
    }

    // shortcut: at most about 2,000 songs of a playlist, load while scrolling if longer ones matter
    private suspend fun rest(first: PageContinuation?, tube: InnerTube = this.tube, pages: Int = 20): List<YTItem> = buildList {
        var next = first
        repeat(pages) {
            val page = tube.moreItems(next ?: return@buildList, tube !== this@YouTube.tube)
            addAll(page.items)
            next = page.continuation
        }
    }

    /** A connection of its own that is dropped afterwards, so the account can never end up on a search or a stream. */
    private fun signedIn(cookie: String) = InnerTube(accountHttp, logger = logger).also { it.cookie = cookie }

    /** Whose account [cookie] belongs to. */
    suspend fun profile(cookie: String): Profile? =
        signedIn(cookie).accountMenu(YouTubeClient.WEB_REMIX).body<AccountMenuResponse>().actions.firstNotNullOfOrNull { action ->
            val popup = action.openPopupAction?.popup
            (popup?.multiPageMenuRenderer ?: popup?.popupContent?.multiPageMenuRenderer)?.header?.activeAccountHeaderRenderer?.toAccountInfo()
        }?.let { Profile(it.name, it.thumbnailUrl) }

    /** Reads the library of the account [cookie] belongs to. */
    suspend fun library(cookie: String, onStep: (String) -> Unit): Found {
        val account = signedIn(cookie)
        suspend fun shelf(id: String): List<YTItem> {
            val page = account.browsePage(id, null, true) ?: return emptyList() // nothing saved here
            return page.sections.flatMap { it.items + rest(it.continuation, account) } + buildList {
                var next = page.continuation
                repeat(MANY_PAGES) {
                    val more = account.moreSections(next ?: return@buildList, true) ?: return@buildList
                    more.sections.forEach { addAll(it.items) }
                    next = more.continuation
                }
            }
        }
        suspend fun songs(playlist: String) = account.playlistPage(playlist, true)
            ?.run { items.items + rest(items.continuation, account, MANY_PAGES) }.orEmpty().filterIsInstance<SongItem>().map { it.toSong() }.distinctBy { it.id }

        onStep("Reading your likes…")
        val liked = songs("LM")
        onStep("Reading your albums and artists…")
        val saved = (shelf("FEmusic_liked_albums").filterIsInstance<AlbumItem>() + shelf("FEmusic_library_corpus_artists").filterIsInstance<ArtistItem>())
            .mapNotNull { it.toMusicItem() as? Collection }.distinctBy { it.id }
        val lists = shelf("FEmusic_liked_playlists").filterIsInstance<PlaylistItem>().filter { it.playlistId != "LM" && it.playlistId != "SE" }.distinctBy { it.playlistId }
        val playlists = lists.mapIndexed { index, list ->
            onStep("Reading playlist ${index + 1} of ${lists.size}…")
            FoundPlaylist(list.playlistId, list.title, songs(list.playlistId))
        }.filter { it.songs.isNotEmpty() }
        return Found(liked, saved, playlists)
    }

    suspend fun prewarm() = session.extractor.prewarm()

    /** An audio-only stream, reused until its link is about to expire. */
    suspend fun stream(videoId: String, quality: AudioQuality): ExtractedStream {
        streams[videoId to quality]?.takeIf { s -> s.expiresAt?.let { it - Clock.System.now() > 5.minutes } ?: false }?.let { return it }
        if (refusals.isPaused()) throw YouTubeRefuses()
        val started = System.nanoTime()
        val used = session
        val stream = try {
            extract(videoId, quality)
        } catch (e: Exception) {
            if (e is StreamResolveException) Log.w("LunaYouTube", "no stream for $videoId: ${e.reason} ${e.diagnostics?.attempts.orEmpty().map { "${it.clientName} ${it.outcome}" }}")
            rejected.remove(videoId) // start fresh next time, or a song could stay blocked until Luna restarts
            if (!needsAccount(e) || !refusals.refused(videoId)) throw e
            renew(used) // in case it is only this visitor
            throw YouTubeRefuses()
        }
        refusals.answered()
        Log.i("LunaYouTube", "stream from ${stream.clientName} ${stream.codecs} ${stream.bitrate} in ${(System.nanoTime() - started) / 1_000_000} ms")
        stream.loudnessDb?.let { Loudness.learn(videoId, it) }
        streams[videoId to quality] = stream
        return stream
    }

    private suspend fun extract(videoId: String, quality: AudioQuality): ExtractedStream {
        val used = session
        return try {
            used.extractor.extract(videoId, hints, rejected[videoId].orEmpty(), quality)
        } catch (e: StreamResolveException) {
            val refused = e.diagnostics?.attempts.orEmpty().filter { it.outcome.startsWith("request:InnerTubeHttpException") }
            refused.forEach { Log.w("LunaYouTube", "refused ${it.clientName}") }
            if (refused.isEmpty()) throw e
            // Now and then YouTube refuses one visitor for every song. Starting over as a new one clears it.
            renew(used)?.extractor?.extract(videoId, hints, audioQuality = quality) ?: throw e
        } ?: throw IOException("YouTube returned no playable stream")
    }

    /** A fresh session in place of [old], at most one a minute, or null if that was already tried. */
    @Synchronized
    private fun renew(old: Session): Session? {
        if (session !== old) return session // another song got here first
        val now = System.nanoTime()
        if (renewedAt?.let { now - it < 60_000_000_000 } == true) return null
        renewedAt = now
        return Session().also { session = it }
    }

    /** YouTube refused this link, so the next [stream] call tries a different client. */
    fun reject(videoId: String, quality: AudioQuality) {
        val failed = streams.remove(videoId to quality) ?: return
        rejected.merge(videoId, setOf(failed.profileId), Set<String>::plus)
    }
}

/** The library hands these over unread. Anything that isn't a suggestion, such as an artist's page, is left out. */
internal fun GetSearchSuggestionsResponse.words(): List<String> {
    fun JsonElement?.at(name: String) = (this as? JsonObject)?.get(name)
    fun JsonElement?.list() = (this as? JsonArray).orEmpty()
    return contents.orEmpty().flatMap { it.at("searchSuggestionsSectionRenderer").at("contents").list() }
        .map { row -> row.at("searchSuggestionRenderer").at("suggestion").at("runs").list().joinToString("") { (it.at("text") as? JsonPrimitive)?.content.orEmpty() } }
        .filter { it.isNotBlank() }
}

private const val MANY_PAGES = 100 // about 10,000 songs

private class NoAnswer : IOException("YouTube returned nothing for this page")

data class Shelf(val title: String, val items: List<MusicItem>)

data class Details(val item: Collection, val songs: List<Song>, val shelves: List<Shelf>)

private fun List<Section>.toShelves() =
    map { Shelf(it.title.orEmpty(), it.items.mapNotNull(YTItem::toMusicItem)) }.filter { it.items.isNotEmpty() }

private fun YTItem.toMusicItem(): MusicItem? = when (this) {
    is SongItem -> toSong()
    is AlbumItem -> Collection(id, title, (artists.map { it.name } + listOfNotNull(year?.toString())).joinToString(" · "), thumbnail, Collection.Kind.ALBUM)
    is ArtistItem -> Collection(id, title, subtitle ?: "Artist", thumbnail, Collection.Kind.ARTIST)
    is PlaylistItem -> Collection(id, title, author?.name ?: subtitle.orEmpty(), thumbnail, Collection.Kind.PLAYLIST)
    else -> null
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
