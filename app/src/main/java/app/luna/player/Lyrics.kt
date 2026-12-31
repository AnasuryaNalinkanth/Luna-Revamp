package app.luna.player

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.io.File
import java.io.IOException

/** What a song's lyrics are. No [lines] means that it has none. When not [timed], every line starts at 0. */
@Serializable
data class SongLyrics(val lines: List<Line>, val timed: Boolean = false, val source: Source? = null, val askedLrclib: Boolean = false) {
    /** A blank [text] is a stretch without singing, or the space between two verses. */
    @Serializable
    data class Line(val startMs: Long, val text: String)

    enum class Source(val title: String) { YOUTUBE("YouTube Music"), LRCLIB("LRCLIB") }
}

internal fun plainLyrics(text: String, source: SongLyrics.Source): SongLyrics? =
    text.trim().takeIf { it.isNotEmpty() }?.lines()?.let { lines -> SongLyrics(lines.map { SongLyrics.Line(0, it.trim()) }, false, source) }

/** In the order they are sung. Lines that start together become one, or only the last of them could be the current one. */
internal fun timedLyrics(lines: List<SongLyrics.Line>, source: SongLyrics.Source): SongLyrics? {
    val merged = lines.groupBy { it.startMs }.toSortedMap().map { (start, together) ->
        SongLyrics.Line(start, together.map { it.text.trim() }.filter { it.isNotEmpty() && it != "♪" }.distinct().joinToString("\n"))
    }
    val sung = merged.filterIndexed { index, line -> line.text.isNotEmpty() || index == 0 || merged[index - 1].text.isNotEmpty() }
    return SongLyrics(sung, true, source).takeIf { sung.any { it.text.isNotEmpty() } }
}

private val stamp = Regex("""^\s*\[(?:(\d{1,2}):)?(\d{1,3}):([0-5]?\d)(?:[.,](\d{1,3}))?]""")
private val offset = Regex("""^\s*\[offset:\s*([+-]?\d{1,7})\s*]""", RegexOption.IGNORE_CASE)
private val wordStamp = Regex("""<\d+:\d+(?:[.:]\d+)*>""")

/** Reads LRC, where times such as `[01:02.34]` stand before each line. Leaves out what it can't read. */
internal fun parseLrc(text: String): List<SongLyrics.Line> {
    var shift = 0L
    val lines = buildList {
        for (row in text.removePrefix("\uFEFF").lineSequence()) {
            offset.find(row)?.let { shift = it.groupValues[1].toLong() }
            val starts = mutableListOf<Long>()
            var rest = row
            while (true) {
                val found = stamp.find(rest) ?: break
                val (hours, minutes, seconds, part) = found.destructured
                starts += ((hours.ifEmpty { "0" }.toLong() * 60 + minutes.toLong()) * 60 + seconds.toLong()) * 1000 + part.padEnd(3, '0').toLong()
                rest = rest.substring(found.range.last + 1)
            }
            starts.forEach { add(SongLyrics.Line(it, rest.replace(wordStamp, "").trim())) }
        }
    }
    return lines.map { it.copy(startMs = it.startMs - shift) } // a positive offset means sooner
}

/** Which line is being sung, or -1 before the first. */
internal fun List<SongLyrics.Line>.at(positionMs: Long): Int = binarySearchBy(positionMs) { it.startMs }.let { if (it >= 0) it else -it - 2 }

/**
 * Lyrics by the version of a song that plays, like mixes, because another version has other times. Those of downloads are
 * files of their own that stay as long as the download. The others may be cleared by Android at any time.
 */
object Lyrics {
    private const val NONE_MS = 7 * 24 * 60 * 60_000L // after that somebody may have added them
    private const val MOST_CACHED = 500 // a few KB each
    private const val PAUSE_MS = 2000L // a long list of downloads shouldn't become a burst of requests

    private lateinit var kept: File
    private lateinit var cached: File

    /** The versions that are downloaded. */
    @Volatile private var downloads = emptySet<String>()

    fun init(context: Context) = open(File(context.filesDir, "lyrics"), File(context.cacheDir, "lyrics"))

    internal fun open(kept: File, cached: File) {
        this.kept = kept
        this.cached = cached
        downloads = emptySet()
    }

    private fun name(key: String) = key.replace('/', '+')

    /** The lyrics of the version called [key]. Throws when nobody could be asked, which is not the same as there being none. */
    suspend fun of(key: String, song: Song, lrclib: Boolean, lengthMs: suspend () -> Long): SongLyrics =
        saved(key, lrclib) ?: ask(key, song, lrclib, lengthMs).also { save(key, it) }

    private suspend fun ask(key: String, song: Song, lrclib: Boolean, lengthMs: suspend () -> Long) =
        firstLyrics({ YouTube.lyrics(videoIn(key)) }, if (lrclib) ({ Lrclib.find(song, lengthMs()) }) else null)

    /** Null when nobody was asked yet, or not lately enough, or not everybody the listener now allows. */
    internal suspend fun saved(key: String, lrclib: Boolean, now: Long = System.currentTimeMillis()): SongLyrics? = withContext(Dispatchers.IO) {
        listOf(kept, cached).firstNotNullOfOrNull { folder ->
            val file = File(folder, name(key)).takeIf { it.isFile } ?: return@firstNotNullOfOrNull null
            runCatching { lunaJson.decodeFromString<SongLyrics>(file.readText()) }.getOrNull()
                ?.takeIf { it.lines.isNotEmpty() || now - file.lastModified() in 0..NONE_MS && (it.askedLrclib || !lrclib) }
        }
    }

    internal suspend fun save(key: String, lyrics: SongLyrics) = withContext(Dispatchers.IO) {
        synchronized(this@Lyrics) {
            val folder = if (key in downloads) kept else cached
            folder.mkdirs()
            try {
                // Renamed once it is whole, so half a song's lyrics are never shown.
                val part = File(folder, name(key) + ".part")
                part.writeText(lunaJson.encodeToString(lyrics))
                part.renameTo(File(folder, name(key)))
            } catch (e: IOException) {
                Log.w("LunaLyrics", "Could not keep lyrics: ${e.javaClass.simpleName}") // a full phone can still show them
            }
            cached.listFiles()?.takeIf { it.size > MOST_CACHED }?.sortedBy { it.lastModified() }?.dropLast(MOST_CACHED)?.forEach { it.delete() }
        }
    }

    /**
     * Keeps the lyrics of these versions and of no others, and asks for the ones it doesn't have. A song is null while it is
     * still downloading, because its length isn't known yet. What fails is tried again with the next download, or when Luna starts.
     */
    internal suspend fun keep(wanted: Map<String, Song?>, lrclib: Boolean, ask: suspend (String, Song) -> SongLyrics = { key, song -> askFor(key, song, lrclib) }) {
        withContext(Dispatchers.IO) {
            synchronized(this@Lyrics) {
                downloads = wanted.keys
                val names = wanted.keys.mapTo(HashSet(), ::name)
                kept.mkdirs()
                kept.listFiles()?.forEach { if (it.name !in names) it.delete() }
                for (name in names) File(cached, name).takeIf { it.isFile && !File(kept, name).exists() }?.renameTo(File(kept, name))
            }
        }
        for ((key, song) in wanted) {
            if (song == null || saved(key, lrclib) != null) continue
            try {
                save(key, ask(key, song))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("LunaLyrics", "No lyrics yet: ${e.javaClass.simpleName}")
                if (isConnectionFailure(e)) return
            }
            delay(PAUSE_MS)
        }
    }

    private suspend fun askFor(key: String, song: Song, lrclib: Boolean) = ask(key, song, lrclib) {
        runInterruptible(Dispatchers.IO) { SoundReader(songSource(), songUri(song.id)).use { it.lengthMs } }
    }
}

/** Asks [lrclib], which is null when the listener turned it off, only if [youTube] has none. That a song has none counts only when everybody answered. */
internal suspend fun firstLyrics(youTube: suspend () -> SongLyrics?, lrclib: (suspend () -> SongLyrics?)?): SongLyrics {
    var failed: Exception? = null
    for (ask in listOfNotNull(youTube, lrclib)) try {
        ask()?.let { return it }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        if (isConnectionFailure(e)) throw e
        failed = failed ?: e
    }
    failed?.let { throw it }
    return SongLyrics(emptyList(), askedLrclib = lrclib != null)
}
