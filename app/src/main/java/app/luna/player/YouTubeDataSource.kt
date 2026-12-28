package app.luna.player

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import kotlinx.coroutines.runBlocking
import java.io.IOException

/**
 * Plays `luna:<videoId>`. The YouTube link is looked up when bytes are needed, so queued songs never hold stale links.
 * Bytes are requested in pieces because YouTube slows down or refuses open-ended requests.
 */
@OptIn(UnstableApi::class)
class YouTubeDataSource(private val http: HttpDataSource) : BaseDataSource(true) {
    private var opened: Uri? = null
    private var spec: DataSpec? = null
    private var position = 0L
    private var end = 0L
    private var pieceEnd = 0L
    private var pieceSize = 0L

    override fun open(dataSpec: DataSpec): Long {
        val videoId = dataSpec.uri.schemeSpecificPart
        transferInitializing(dataSpec)
        val stream = try {
            runBlocking { YouTube.stream(videoId) }
        } catch (e: InterruptedException) {
            throw java.io.InterruptedIOException()
        } catch (e: IOException) {
            throw e
        } catch (e: Exception) {
            throw IOException(e.message, e)
        }
        val total = stream.contentLengthBytes ?: throw IOException("YouTube did not give the song's size")
        spec = dataSpec.buildUpon().setUri(stream.audioUrl).setHttpRequestHeaders(stream.headers).build()
        pieceSize = stream.rangeChunkSizeBytes.coerceAtLeast(64 * 1024)
        position = dataSpec.position
        end = if (dataSpec.length == C.LENGTH_UNSET.toLong()) total else minOf(total, position + dataSpec.length)
        if (position < end) openPiece(videoId)
        opened = dataSpec.uri
        transferStarted(dataSpec)
        return end - position
    }

    private fun openPiece(videoId: String) {
        val piece = pieceAt(position, end, pieceSize)
        pieceEnd = position + piece
        try {
            http.open(spec!!.buildUpon().setPosition(position).setLength(piece).build())
        } catch (e: HttpDataSource.InvalidResponseCodeException) {
            if (e.responseCode == 403 || e.responseCode == 410) YouTube.reject(videoId)
            throw e
        }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (position >= end) return C.RESULT_END_OF_INPUT
        if (position >= pieceEnd) {
            http.close()
            openPiece(opened!!.schemeSpecificPart)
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

    class Factory : androidx.media3.datasource.DataSource.Factory {
        private val http = DefaultHttpDataSource.Factory()
        override fun createDataSource() = YouTubeDataSource(http.createDataSource())
    }
}

/** Length of the next request: at most [pieceSize], and never past [end]. */
internal fun pieceAt(position: Long, end: Long, pieceSize: Long): Long = minOf(pieceSize, end - position)
