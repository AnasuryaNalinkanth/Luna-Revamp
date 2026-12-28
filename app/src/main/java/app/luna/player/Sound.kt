package app.luna.player

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaDataSource
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import java.io.Closeable
import java.io.IOException
import java.nio.ByteOrder

/** Mono sound at about 11 kHz, which is plenty to find beats in. */
class Sound(val samples: FloatArray, val rate: Int, val startMs: Double)

/** Decodes stretches of one song, fetching little more than them. Slow, so never use it on the main thread. */
class SoundReader(source: DataSource.Factory, uri: Uri) : Closeable {
    private val extractor = MediaExtractor()
    private val pieces = Pieces(source, uri)
    private val format: MediaFormat

    init {
        try {
            extractor.setDataSource(pieces)
            val track = (0 until extractor.trackCount).firstOrNull { extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)!!.startsWith("audio/") }
                ?: throw IOException("No sound in this song")
            extractor.selectTrack(track)
            format = extractor.getTrackFormat(track)
        } catch (e: Exception) {
            close()
            throw e
        }
    }

    val lengthMs = format.getLong(MediaFormat.KEY_DURATION) / 1000

    fun read(fromMs: Long, lengthMs: Long): Sound {
        extractor.seekTo(fromMs.coerceAtLeast(0) * 1000, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
        val codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
        try {
            codec.configure(format, null, null, 0)
            codec.start()
            return decode(codec, (fromMs + lengthMs) * 1000)
        } finally {
            codec.release()
        }
    }

    private fun decode(codec: MediaCodec, untilUs: Long): Sound {
        val info = MediaCodec.BufferInfo()
        var samples = FloatArray(0)
        var size = 0
        var rate = 0
        var channels = 0
        var float = false
        var startUs = -1L
        var fed = false
        var group = 0
        var sum = 0f
        var summed = 0
        while (true) {
            if (Thread.interrupted()) throw InterruptedException()
            if (!fed) codec.dequeueInputBuffer(10_000).takeIf { it >= 0 }?.let { index ->
                val read = extractor.readSampleData(codec.getInputBuffer(index)!!, 0)
                fed = read < 0 || extractor.sampleTime > untilUs
                if (fed) codec.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                else codec.queueInputBuffer(index, 0, read, extractor.sampleTime, 0).also { extractor.advance() }
            }
            val index = codec.dequeueOutputBuffer(info, 10_000)
            if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                val out = codec.outputFormat
                rate = out.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                channels = out.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                float = out.containsKey(MediaFormat.KEY_PCM_ENCODING) && out.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
                group = (rate / 11025).coerceAtLeast(1) * channels
            }
            if (index < 0) continue
            if (startUs < 0 && info.size > 0) startUs = info.presentationTimeUs
            val bytes = codec.getOutputBuffer(index)!!.order(ByteOrder.nativeOrder())
            val count = info.size / if (float) 4 else 2
            if (size + count / group + 1 > samples.size) samples = samples.copyOf((samples.size * 2).coerceAtLeast(size + count / group + 1))
            for (i in 0 until count) {
                sum += if (float) bytes.getFloat(info.offset + i * 4) else bytes.getShort(info.offset + i * 2) / 32768f
                if (++summed == group) {
                    samples[size++] = sum / group
                    sum = 0f
                    summed = 0
                }
            }
            codec.releaseOutputBuffer(index, false)
            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
        }
        if (size == 0) throw IOException("No sound could be decoded")
        return Sound(samples.copyOf(size), rate * channels / group, startUs / 1000.0)
    }

    override fun close() {
        extractor.release()
        pieces.close()
    }
}

/** Lets Android's decoder read a song through Luna's own source, a piece at a time. */
@OptIn(UnstableApi::class)
private class Pieces(private val source: DataSource.Factory, private val uri: Uri) : MediaDataSource() {
    private val kept = HashMap<Long, ByteArray>()
    private val total by lazy { source.createDataSource().run { try { open(DataSpec(this@Pieces.uri)) } finally { close() } } }

    override fun getSize() = total

    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        if (position >= total) return -1
        val piece = kept.getOrPut(position / PIECE) { fetch(position / PIECE * PIECE) }
        val from = (position % PIECE).toInt()
        val count = minOf(size, piece.size - from)
        piece.copyInto(buffer, offset, from, from + count)
        return count
    }

    private fun fetch(from: Long): ByteArray {
        val bytes = ByteArray(minOf(PIECE, total - from).toInt())
        val data = source.createDataSource()
        try {
            data.open(DataSpec(uri, from, bytes.size.toLong()))
            var done = 0
            while (done < bytes.size) {
                val read = data.read(bytes, done, bytes.size - done)
                if (read == C.RESULT_END_OF_INPUT) throw IOException("The song ended early")
                done += read
            }
        } finally {
            data.close()
        }
        return bytes
    }

    override fun close() = kept.clear()

    private companion object {
        const val PIECE = 128 * 1024L
    }
}
