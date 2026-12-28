package app.luna.player

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.cache.ContentMetadataMutations
import com.metrolist.innertubex.extraction.AudioQuality
import kotlinx.coroutines.runBlocking
import java.io.IOException

/**
 * Plays the addresses made by [songUri]. The YouTube link is looked up when bytes are needed, so queued songs never hold stale links.
 * Bytes are requested in pieces because YouTube slows down or refuses open-ended requests.
 * [downloads] is set only when the bytes are being saved. [wanted] overrules the listener's quality setting.
 */
@OptIn(UnstableApi::class)
class YouTubeDataSource(private val http: HttpDataSource, private val downloads: Cache? = null, wanted: AudioQuality? = null) : BaseDataSource(true) {
    /** Fixed for as long as this song is open, because another quality is another file. */
    private val quality = wanted ?: Settings.now.value.run { if (downloads == null) streaming else downloading }
    private var opened: Uri? = null
    private var spec: DataSpec? = null
    private var position = 0L
    private var end = 0L
    private var pieceEnd = 0L
    private var pieceSize = 0L

    override fun open(dataSpec: DataSpec): Long {
        val videoId = videoIn(dataSpec.uri.schemeSpecificPart)
        transferInitializing(dataSpec)
        val stream = try {
            runBlocking { YouTube.stream(videoId, quality) }
        } catch (e: InterruptedException) {
            throw java.io.InterruptedIOException()
        } catch (e: IOException) {
            throw e
        } catch (e: Exception) {
            throw IOException(e.message, e)
        }
        val total = stream.contentLengthBytes ?: throw IOException("YouTube did not give the song's size")
        downloads?.let { keepOneEncoding(it, dataSpec.key ?: dataSpec.uri.toString(), "${stream.itag}/$total") }
        spec = dataSpec.buildUpon().setUri(stream.audioUrl).setHttpRequestHeaders(stream.headers).build()
        pieceSize = stream.rangeChunkSizeBytes.coerceAtLeast(64 * 1024)
        position = dataSpec.position
        end = if (dataSpec.length == C.LENGTH_UNSET.toLong()) total else minOf(total, position + dataSpec.length)
        if (position < end) openPiece(videoId)
        opened = dataSpec.uri
        transferStarted(dataSpec)
        return end - position
    }

    /** YouTube may offer a different encoding when a download resumes. Joining the two would corrupt the file, so start over. */
    private fun keepOneEncoding(cache: Cache, key: String, encoding: String) {
        val saved = cache.getContentMetadata(key).get(ENCODING, null as String?)
        if (saved == encoding) return
        val changes = ContentMetadataMutations().set(ENCODING, encoding)
        if (saved != null) {
            cache.removeResource(key)
            changes.remove(ContentMetadata.KEY_CONTENT_LENGTH)
        }
        cache.applyContentMetadataMutations(key, changes)
        if (saved != null) throw IOException("The song's encoding changed, so its download restarts")
    }

    private fun openPiece(videoId: String) {
        val piece = pieceAt(position, end, pieceSize)
        pieceEnd = position + piece
        try {
            http.open(spec!!.buildUpon().setPosition(position).setLength(piece).build())
        } catch (e: HttpDataSource.InvalidResponseCodeException) {
            if (e.responseCode == 403 || e.responseCode == 410) YouTube.reject(videoId, quality)
            throw e
        }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (position >= end) return C.RESULT_END_OF_INPUT
        if (position >= pieceEnd) {
            http.close()
            openPiece(videoIn(opened!!.schemeSpecificPart))
        }
        val read = http.read(buffer, offset, minOf(length.toLong(), pieceEnd - position).toInt())
        if (read == C.RESULT_END_OF_INPUT) throw IOException("The stream ended early")
        position += read
        bytesTransferred(read)
        return read
    }

    override fun getUri(): Uri? = opened

    override fun close() {
        http.close()
        if (opened != null) transferEnded()
        opened = null
    }

    class Factory(private val downloads: Cache? = null, private val wanted: AudioQuality? = null) : androidx.media3.datasource.DataSource.Factory {
        private val http = DefaultHttpDataSource.Factory()
        override fun createDataSource() = YouTubeDataSource(http.createDataSource(), downloads, wanted)
    }

    private companion object {
        const val ENCODING = "luna_encoding"
    }
}

/** Length of the next request: at most [pieceSize], and never past [end]. */
internal fun pieceAt(position: Long, end: Long, pieceSize: Long): Long = minOf(pieceSize, end - position)

/** Finished downloads come from the phone. Anything else streams, and streaming never touches the saved files. */
@OptIn(UnstableApi::class)
fun songSource(wanted: AudioQuality? = null): CacheDataSource.Factory = CacheDataSource.Factory()
    .setCache(Downloads.cache)
    .setUpstreamDataSourceFactory(YouTubeDataSource.Factory(wanted = wanted))
    .setCacheWriteDataSinkFactory(null)
    .setCacheKeyFactory { if (Downloads.isDone(it.uri)) it.uri.toString() else "stream" }
