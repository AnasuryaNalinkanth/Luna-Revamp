package app.luna.player

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.ContentMetadata
import com.metrolist.innertubex.extraction.AudioQuality
import java.io.IOException

/** The file this song was playing from is gone, so whoever plays it has to start over with a new [SongDataSource]. */
class SongChanged : IOException("The song's file changed while it was playing")

internal fun isChanged(error: Throwable) = generateSequence(error) { it.cause }.any { it is SongChanged }

/**
 * A song from the first of these that has it: the downloads, what was [streamed] lately, YouTube. Whatever it streams
 * is kept in [streamed]. The player uses one of these for as long as a song plays, and it chooses once: joining bytes
 * of two files would be noise, and their clocks can differ, which puts mixes off the beat.
 */
@OptIn(UnstableApi::class)
class SongDataSource(
    private val downloads: Cache, private val streamed: Cache, private val quality: AudioQuality,
    private val isDownloaded: (Uri) -> Boolean, private val versionNow: (Uri) -> String, private val youtube: (version: String) -> DataSource,
) : DataSource {
    /** [key] ends in the size of the whole file. */
    private class Chosen(val key: String, val total: Long, val cache: Cache, val source: DataSource)

    private var chosen: Chosen? = null
    private var spec: DataSpec? = null
    private var position = 0L
    private var end = 0L
    private var pieceEnd = 0L
    private val listeners = mutableListOf<TransferListener>()

    private fun choose(uri: Uri): Chosen {
        val download = uri.toString()
        val size = ContentMetadata.getContentLength(downloads.getContentMetadata(download))
        if (isDownloaded(uri) && size > 0 && downloads.isCached(download, 0, size)) {
            return Chosen(download, size, downloads, CacheDataSource(downloads, null))
        }
        // Another quality is another file. A song kept in full plays without asking YouTube anything.
        val prefix = "$uri $quality "
        val key = streamed.keys.find { it.startsWith(prefix) } ?: (prefix + versionNow(uri))
        val source = CacheDataSource(streamed, youtube(key.removePrefix(prefix)), CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
        return Chosen(key, key.substringAfterLast('/').toLong(), streamed, source).also { listeners.forEach(source::addTransferListener) }
    }

    override fun open(dataSpec: DataSpec): Long {
        val song = chosen ?: choose(dataSpec.uri).also { chosen = it }
        spec = dataSpec
        position = dataSpec.position
        end = if (dataSpec.length == C.LENGTH_UNSET.toLong()) song.total else minOf(song.total, position + dataSpec.length)
        if (position > end) throw IOException("There is no byte $position in a song of ${song.total}")
        pieceEnd = position // the first piece is opened by the first read, because some only want to know the size
        return end - position
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (position == end) return C.RESULT_END_OF_INPUT
        val song = chosen!!
        if (position == pieceEnd) openPiece(song)
        val read = song.source.read(buffer, offset, minOf(length.toLong(), pieceEnd - position).toInt())
        if (read == C.RESULT_END_OF_INPUT) throw IOException("The song ended early")
        position += read
        return read
    }

    /** In pieces, because what is being saved is locked for others. A paused player would otherwise keep the rest of the song locked. */
    private fun openPiece(song: Chosen) {
        song.source.close()
        val size = minOf(PIECE, end - position)
        if (song.cache === downloads && !downloads.isCached(song.key, position, size)) throw SongChanged() // removed while it played
        try {
            song.source.open(DataSpec.Builder().setUri(spec!!.uri).setKey(song.key).setPosition(position).setLength(size).build())
        } catch (e: SongChanged) {
            streamed.removeResource(song.key) // the rest of it can't be had any more
            throw e
        }
        pieceEnd = position + size
    }

    override fun getUri(): Uri? = spec?.uri

    override fun close() {
        spec = null
        chosen?.source?.close()
    }

    override fun addTransferListener(transferListener: TransferListener) {
        listeners += transferListener
        chosen?.source?.addTransferListener(transferListener)
    }

    private companion object {
        const val PIECE = 512 * 1024L
    }
}

/** Where all sound in Luna comes from, for playing, mixing and finding beats alike. */
@OptIn(UnstableApi::class)
fun songSource(): DataSource.Factory {
    val http = DefaultHttpDataSource.Factory()
    return DataSource.Factory {
        val quality = Settings.now.value.streaming
        SongDataSource(
            Downloads.cache, Downloads.streamed, quality, Downloads::isDone,
            { lookUp(videoIn(it.schemeSpecificPart), quality).version },
            { version -> YouTubeDataSource(http.createDataSource(), quality, version = version) },
        )
    }
}
