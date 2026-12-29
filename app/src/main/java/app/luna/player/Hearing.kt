package app.luna.player

import android.content.Context
import android.util.Log
import org.tensorflow.lite.Interpreter
import java.io.Closeable
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.util.stream.IntStream
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sqrt

/**
 * What [findBeats] can't tell from drums alone: where a bar starts, and where someone sings. Two small models hear that,
 * on the phone. Not for several threads at once, and it holds a lot of memory, so close it after each song.
 */
class Hearing internal constructor(private val bars: Model, private val sounds: Model) : Closeable {
    internal interface Model : Closeable {
        fun run(input: FloatArray): FloatArray
        override fun close() {}
    }

    /**
     * How likely a bar starts at each moment of the stretch from [fromMs], [BAR_FRAME_MS] apart, as log odds, so below 0 is
     * unlikely. It only listens to the first and last third, and the rest is NaN. All at once takes nine times the memory, 300 MB, and finds no more bars.
     */
    fun barStarts(sound: Sound, fromMs: Double): FloatArray {
        fun third(at: Int) = bars.run(pitches(sound.at(PITCH_RATE, fromMs + at * BAR_FRAMES * BAR_FRAME_MS, BAR_FRAMES * PITCH_HOP)))
        return third(0) + FloatArray(BAR_FRAMES) { Float.NaN } + third(2)
    }

    /** How much of a voice there is around [fromMs], in thousandths. What the model hears is seldom sure, so 127 is plenty. */
    fun voice(sound: Sound, fromMs: Double): Byte {
        val heard = sounds.run(sound.at(16_000, fromMs, 15_600))
        return (VOICES.sumOf { heard[it].toDouble() } * 1000).toInt().coerceAtMost(127).toByte()
    }

    override fun close() {
        bars.close()
        sounds.close()
    }

    companion object {
        const val BAR_FRAMES = 500 // 10 seconds
        const val BAR_FRAME_MS = 20.0
        private val VOICES = intArrayOf(0, 24, 25, 27, 29, 30, 31, 249) // speech, singing, choir, chant, two more ways of singing, rapping, vocal music

        /** Null when this phone can't run the models. Luna then goes by the drums, as it did before it had them. */
        fun open(context: Context): Hearing? {
            var bars: Model? = null
            return try {
                bars = OnPhone(context, "beats.tflite", 1, BAR_FRAMES)
                Hearing(bars, OnPhone(context, "sounds.tflite", 0, 521))
            } catch (e: Exception) {
                bars?.close()
                null.also { Log.w("LunaMix", "Can't use the models", e) }
            } catch (e: LinkageError) { // no runtime for this kind of processor
                null.also { Log.w("LunaMix", "Can't use the models", e) }
            }
        }
    }

    private class OnPhone(context: Context, file: String, private val output: Int, size: Int) : Model {
        private val model = context.assets.openFd(file).use { fd ->
            FileInputStream(fd.fileDescriptor).use { it.channel.map(FileChannel.MapMode.READ_ONLY, fd.startOffset, fd.declaredLength) }
        }
        private val interpreter = Interpreter(model, Interpreter.Options().setNumThreads(2))
        private val heard = ByteBuffer.allocateDirect(size * 4).order(ByteOrder.nativeOrder())

        override fun run(input: FloatArray): FloatArray {
            val given = ByteBuffer.allocateDirect(input.size * 4).order(ByteOrder.nativeOrder())
            given.asFloatBuffer().put(input)
            heard.rewind()
            interpreter.runForMultipleInputsOutputs(arrayOf(given), mapOf(output to heard))
            heard.rewind()
            return FloatArray(heard.capacity() / 4).also { heard.asFloatBuffer().get(it) }
        }

        override fun close() = interpreter.close()
    }
}

/** [count] samples from [fromMs] at another [rate], with silence outside the sound. */
private fun Sound.at(rate: Int, fromMs: Double, count: Int): FloatArray {
    val from = fromMs * this.rate / 1000
    val step = this.rate.toDouble() / rate
    return FloatArray(count) {
        val at = from + it * step
        val i = at.toInt()
        if (at < 0 || i + 1 >= samples.size) 0f else (samples[i] + (samples[i + 1] - samples[i]) * (at - i)).toFloat()
    }
}

private const val PITCH_RATE = 22_050
private const val PITCH_HOP = 441
private const val PITCH_WINDOW = 1024
private const val PITCHES = 128

/** How loud each of [PITCHES] pitches is, every [PITCH_HOP] samples. The model learned from exactly this, so none of it can change. */
internal fun pitches(sound: FloatArray): FloatArray {
    val shape = FloatArray(PITCH_WINDOW) { (0.5 - 0.5 * cos(2 * PI * it / PITCH_WINDOW)).toFloat() }
    // Pitches are even steps up to 1000 Hz and even ratios above it.
    val ratio = ln(6.4) / 27
    fun mel(hz: Double) = if (hz < 1000) hz * 3 / 200 else 15 + ln(hz / 1000) / ratio
    fun hz(mel: Double) = if (mel < 15) mel * 200 / 3 else 1000 * exp(ratio * (mel - 15))
    val edges = DoubleArray(PITCHES + 2) { hz(mel(30.0) + (mel(11_000.0) - mel(30.0)) * it / (PITCHES + 1)) }
    val parts = List(PITCHES) { pitch ->
        val (low, middle, high) = edges.slice(pitch..pitch + 2)
        (0..PITCH_WINDOW / 2).map { it to minOf((it * PITCH_RATE.toDouble() / PITCH_WINDOW - low) / (middle - low), (high - it * PITCH_RATE.toDouble() / PITCH_WINDOW) / (high - middle)) }
            .filter { it.second > 0 }
    }
    val frames = sound.size / PITCH_HOP
    val all = FloatArray(frames * PITCHES)
    IntStream.range(0, frames).parallel().forEach { frame ->
        val re = FloatArray(PITCH_WINDOW) {
            val at = abs(frame * PITCH_HOP - PITCH_WINDOW / 2 + it)
            sound[if (at < sound.size) at else 2 * sound.size - 2 - at] * shape[it]
        }
        val im = FloatArray(PITCH_WINDOW)
        fft(re, im)
        for (pitch in 0 until PITCHES) {
            val loud = parts[pitch].sumOf { (bin, share) -> share * sqrt(re[bin] * re[bin] + im[bin] * im[bin]) }
            all[frame * PITCHES + pitch] = ln(1 + 1000 * loud / 32).toFloat()
        }
    }
    return all
}
