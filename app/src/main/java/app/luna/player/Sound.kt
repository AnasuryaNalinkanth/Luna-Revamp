package app.luna.player

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaDataSource
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.ParserException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.mkv.MatroskaExtractor
import androidx.media3.extractor.text.SubtitleParser
import androidx.media3.inspector.MediaExtractorCompat
import io.github.jaredmdobson.concentus.OpusDecoder
import io.github.jaredmdobson.concentus.OpusException
import java.io.Closeable
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/** Mono sound at about 11 kHz, which is plenty to find beats in. */
class Sound(val samples: FloatArray, val rate: Int, val startMs: Double)

/** Sound at its full quality, with left and right taking turns. */
class Stereo(val samples: ShortArray, val rate: Int)

/**
 * The real time of every frame of AAC sound. An encoder puts [delay] samples of nothing before a song, so the first frame
 * comes before 0. After a jump Android can take that off twice, which moved all of a song's beats by 74 ms.
 */
internal class AacClock(delay: Int, rate: Int, private val firstUs: Long) {
    val delayUs = delay * 1e6 / rate
    private val frameUs = 1024 * 1e6 / rate

    /** Frames have a fixed length, so a time that isn't a whole number of them after the first one is off. */
    fun real(us: Long): Long {
        fun frames(us: Double) = (us - firstUs) / frameUs
        fun off(us: Double) = abs(frames(us) - frames(us).roundToInt())
        val once = us + delayUs
        val frame = frames(if (off(once) < off(us.toDouble()) - 0.01) once else us.toDouble()).roundToInt()
        return (frame * frameUs - delayUs).roundToLong()
    }
}

private const val OPUS_RATE = 12_000

/**
 * Opus [packets] as mono sound for finding beats. The first packet starts at [startMs], with silence from the encoder counted.
 * Android's own decoder takes every packet through another process, 50 a second, which made a song take most of a minute in
 * an emulator. This one runs right here.
 */
internal fun opusSound(packets: Sequence<ByteArray>, startMs: Double, lengthMs: Long): Sound {
    val decoder = OpusDecoder(OPUS_RATE, 1)
    val piece = ShortArray(OPUS_RATE * 120 / 1000) // the longest a packet can be
    var samples = FloatArray((lengthMs + 1000).toInt() * (OPUS_RATE / 1000))
    var size = 0
    for (packet in packets) {
        if (Thread.interrupted()) throw InterruptedException()
        val count = try { decoder.decode(packet, 0, packet.size, piece, 0, piece.size, false) } catch (e: OpusException) { throw IOException("Broken sound", e) }
        if (size + count > samples.size) samples = samples.copyOf((size + count) * 5 / 4)
        for (i in 0 until count) samples[size++] = piece[i] / 32768f
    }
    if (size == 0) throw IOException("No sound could be decoded")
    return Sound(samples.copyOf(size), OPUS_RATE, startMs)
}

/** Decodes stretches of one song, fetching little more than them. Slow, so never use it on the main thread. */
class SoundReader(source: DataSource.Factory, uri: Uri) : Closeable {
    private val pieces = Pieces(source, uri)
    private val packets: Packets
    private val format: MediaFormat
    private val clock: AacClock?

    init {
        try {
            packets = try { InLuna(pieces) } catch (e: ParserException) { InAndroid(pieces) }
            format = packets.format
            val aac = format.getString(MediaFormat.KEY_MIME) == MediaFormat.MIMETYPE_AUDIO_AAC
            val delay = if (format.containsKey(MediaFormat.KEY_ENCODER_DELAY)) format.getInteger(MediaFormat.KEY_ENCODER_DELAY) else 0
            clock = if (aac && delay > 0) AacClock(delay, format.getInteger(MediaFormat.KEY_SAMPLE_RATE), packets.timeUs) else null
            // The decoder would cut that much after every jump too, and keep the times as they were.
            if (clock != null) format.setInteger(MediaFormat.KEY_ENCODER_DELAY, 0)
        } catch (e: Exception) {
            pieces.close()
            throw pieces.failure ?: e
        }
    }

    /** Bytes asked for so far. */
    val fetched get() = pieces.fetched

    val lengthMs = format.getLong(MediaFormat.KEY_DURATION) / 1000

    fun read(fromMs: Long, lengthMs: Long): Sound {
        if (format.getString(MediaFormat.KEY_MIME) == MediaFormat.MIMETYPE_AUDIO_OPUS && format.getInteger(MediaFormat.KEY_CHANNEL_COUNT) <= 2) return readOpus(fromMs, lengthMs)
        var samples = FloatArray(0)
        var size = 0
        var sum = 0f
        var summed = 0
        var at = Piece()
        decode(fromMs * 1000, (fromMs + lengthMs) * 1000) { piece ->
            at = piece
            val group = piece.group
            // Room for all of it at once, because growing by copying would need a long song's memory twice.
            if (samples.isEmpty()) samples = FloatArray((lengthMs / 1000 + 2).toInt() * (piece.rate * piece.channels / group + 1))
            for (i in 0 until piece.count) {
                sum += piece.sound[i]
                if (++summed == group) {
                    if (size == samples.size) samples = samples.copyOf(size * 5 / 4)
                    samples[size++] = sum / group
                    sum = 0f
                    summed = 0
                }
            }
        }
        if (size == 0) throw IOException("No sound could be decoded")
        return Sound(samples.copyOf(size), at.rate * at.channels / at.group, at.startUs / 1000.0)
    }

    private fun readOpus(fromMs: Long, lengthMs: Long): Sound {
        pieces.failure = null
        packets.seek(fromMs * 1000)
        val delayMs = (format.getByteBuffer("csd-1")?.takeIf { it.capacity() >= 8 }?.duplicate()?.order(ByteOrder.nativeOrder())?.getLong(0) ?: 6_500_000) / 1e6
        val buffer = ByteBuffer.allocate(64 * 1024) // a packet is at most 61 KB
        val sound = generateSequence {
            buffer.clear()
            val size = if (packets.timeUs > (fromMs + lengthMs) * 1000) -1 else packets.read(buffer)
            if (size < 0) null else ByteArray(size) { buffer.get(it) }.also { packets.advance() }
        }
        return try { opusSound(sound, packets.timeUs / 1000.0 - delayMs, lengthMs) } finally { pieces.failure?.let { throw it } }
    }

    /** Exactly [lengthMs] from exactly [fromMs], filled with silence where the song has none. */
    fun stereo(fromMs: Double, lengthMs: Double): Stereo {
        var samples = ShortArray(0)
        var rate = 0
        var frame = 0
        // Starts early, because a decoder needs a moment to sound right after a jump.
        decode((fromMs * 1000).toLong() - 200_000, ((fromMs + lengthMs) * 1000).toLong() + 100_000) { piece ->
            if (rate == 0) {
                rate = piece.rate
                samples = ShortArray((lengthMs * rate / 1000).roundToInt() * 2)
                frame = ((piece.startUs / 1000.0 - fromMs) * rate / 1000).roundToInt()
            }
            for (i in 0 until piece.count / piece.channels) {
                if (frame >= 0 && frame * 2 < samples.size) for (side in 0..1) {
                    samples[frame * 2 + side] = (piece.sound[i * piece.channels + minOf(side, piece.channels - 1)] * 32767).coerceIn(-32768f, 32767f).toInt().toShort()
                }
                frame++
            }
        }
        if (rate == 0) throw IOException("No sound could be decoded")
        return Stereo(samples, rate)
    }

    /** What the decoder just gave: [count] numbers of [sound], for all channels in turn. [startUs] is where the first piece began. */
    private class Piece(var sound: FloatArray = FloatArray(0), var count: Int = 0, var rate: Int = 0, var channels: Int = 0, var startUs: Long = 0) {
        val group get() = (rate / 11025).coerceAtLeast(1) * channels
    }

    private fun decode(fromUs: Long, untilUs: Long, onPiece: (Piece) -> Unit) {
        pieces.failure = null
        packets.seek((fromUs - (clock?.delayUs?.toLong() ?: 0)).coerceAtLeast(0))
        val codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
        try {
            codec.configure(format, null, null, 0)
            codec.start()
            decode(codec, untilUs, onPiece)
            pieces.failure?.let { throw it }
        } finally {
            codec.release()
        }
    }

    private fun decode(codec: MediaCodec, untilUs: Long, onPiece: (Piece) -> Unit) {
        val info = MediaCodec.BufferInfo()
        val piece = Piece()
        var started = false
        var float = false
        var fed = false
        while (true) {
            if (Thread.interrupted()) throw InterruptedException()
            // Fills every free buffer first, so the decoder always has work waiting.
            while (!fed) {
                val index = codec.dequeueInputBuffer(0)
                if (index < 0) break
                val read = packets.read(codec.getInputBuffer(index)!!)
                val time = packets.timeUs.let { if (read < 0) it else clock?.real(it) ?: it }
                fed = read < 0 || time > untilUs
                if (fed) codec.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                else codec.queueInputBuffer(index, 0, read, time, 0).also { packets.advance() }
            }
            val index = codec.dequeueOutputBuffer(info, 10_000)
            if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                val out = codec.outputFormat
                piece.rate = out.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                piece.channels = out.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                float = out.containsKey(MediaFormat.KEY_PCM_ENCODING) && out.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
            }
            if (index < 0) continue
            if (!started && info.size > 0) {
                started = true // the first time can be below 0, so that says nothing
                piece.startUs = info.presentationTimeUs
            }
            val bytes = codec.getOutputBuffer(index)!!.order(ByteOrder.nativeOrder())
            piece.count = info.size / if (float) 4 else 2
            if (piece.sound.size < piece.count) piece.sound = FloatArray(piece.count)
            for (i in 0 until piece.count) piece.sound[i] = if (float) bytes.getFloat(info.offset + i * 4) else bytes.getShort(info.offset + i * 2) / 32768f
            if (piece.count > 0) onPiece(piece)
            codec.releaseOutputBuffer(index, false)
            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
        }
    }

    override fun close() {
        packets.close()
        pieces.close()
    }
}

/** The still encoded sound of a song, a packet at a time. */
private interface Packets : Closeable {
    val format: MediaFormat

    /** When the next packet starts. Below 0 after the last one. */
    val timeUs: Long
    fun seek(us: Long)
    fun read(into: ByteBuffer): Int
    fun advance()
}

private const val SOUND = "audio/"

/** For Matroska and WebM, which is what YouTube puts Opus in. Android's extractor crosses to another process for every packet. */
@OptIn(UnstableApi::class)
private class InLuna(source: MediaDataSource) : Packets {
    private val extractor = MediaExtractorCompat(ExtractorsFactory { arrayOf(MatroskaExtractor(SubtitleParser.Factory.UNSUPPORTED)) }, DataSource.Factory { throw IOException("Only reads its own source") })
    override val format: MediaFormat

    init {
        try {
            extractor.setDataSource(source)
            val track = (0 until extractor.trackCount).firstOrNull { extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)!!.startsWith(SOUND) } ?: throw IOException("No sound in this song")
            extractor.selectTrack(track)
            format = extractor.getTrackFormat(track)
        } catch (e: Exception) {
            extractor.release()
            throw e
        }
    }

    override val timeUs get() = extractor.sampleTime
    override fun seek(us: Long) {
        extractor.seekTo(us, MediaExtractorCompat.SEEK_TO_PREVIOUS_SYNC)
        // That goes to the start of a block of up to 10 seconds, and a packet is at most 120 ms.
        while (timeUs >= 0 && timeUs + 120_000 <= us) extractor.advance()
    }
    override fun read(into: ByteBuffer) = extractor.readSampleData(into, 0)
    override fun advance() { extractor.advance() }
    override fun close() = extractor.release()
}

/** For everything else. [AacClock] is made for the times this one gives. */
private class InAndroid(source: MediaDataSource) : Packets {
    private val extractor = MediaExtractor()
    override val format: MediaFormat

    init {
        try {
            extractor.setDataSource(source)
            val track = (0 until extractor.trackCount).firstOrNull { extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)!!.startsWith(SOUND) } ?: throw IOException("No sound in this song")
            extractor.selectTrack(track)
            format = extractor.getTrackFormat(track)
        } catch (e: Exception) {
            extractor.release()
            throw e
        }
    }

    override val timeUs get() = extractor.sampleTime
    override fun seek(us: Long) = extractor.seekTo(us, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
    override fun read(into: ByteBuffer) = extractor.readSampleData(into, 0)
    override fun advance() { extractor.advance() }
    override fun close() = extractor.release()
}

/** Lets an extractor read a song through Luna's own source, a piece at a time. */
@OptIn(UnstableApi::class)
private class Pieces(source: DataSource.Factory, private val uri: Uri) : MediaDataSource() {
    private val data = source.createDataSource() // only one, because it sticks to one version of the song
    private val kept = HashMap<Long, ByteArray>()

    /** Why the last read failed. Android keeps that to itself and acts as if the song ended there. */
    var failure: IOException? = null

    val fetched get() = kept.values.sumOf { it.size }

    private val total by lazy { try { data.open(DataSpec(uri)) } finally { data.close() } }

    private fun <T> noted(read: () -> T): T = try { read() } catch (e: IOException) { failure = e; throw e }

    override fun getSize() = noted { total }

    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int = noted {
        if (position >= total) return@noted -1
        val piece = kept.getOrPut(position / PIECE) { fetch(position / PIECE * PIECE) }
        val from = (position % PIECE).toInt()
        val count = minOf(size, piece.size - from)
        piece.copyInto(buffer, offset, from, from + count)
        count
    }

    private fun fetch(from: Long): ByteArray {
        val bytes = ByteArray(minOf(PIECE, total - from).toInt())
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
