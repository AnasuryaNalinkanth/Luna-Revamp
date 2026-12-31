package app.luna.player

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.SonicAudioProcessor
import androidx.media3.common.util.UnstableApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import java.io.Closeable
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

private const val BLOCK = 64 // frames between changes of a curve, about a millisecond

/** Bass, treble and filter for one song, in stereo. All of them leave the sound untouched at 0. */
private class Effects(private val rate: Int) {
    private val bass = Biquad()
    private val treble = Biquad()
    private val filter = Biquad()
    private var wet = 0f

    fun set(noBass: Float, noTreble: Float, knob: Float) {
        bass.shelf(rate, 220.0, -30.0 * noBass, low = true)
        treble.shelf(rate, 3500.0, -30.0 * noTreble, low = false)
        val far = abs(knob).toDouble()
        if (knob < 0) filter.pass(rate, 16_000 * (200 / 16_000.0).pow(far), low = true) else filter.pass(rate, 30 * (3000 / 30.0).pow(far), low = false)
        wet = (abs(knob) * 10).coerceAtMost(1f)
    }

    fun run(x: Float, side: Int): Float {
        val y = treble.run(bass.run(x, side), side)
        return y + (filter.run(y, side) - y) * wet
    }
}

/** Catches the [beat] frames before [from] and repeats them, quieter each time, until nothing is left at [to]. */
private class Echo(private val beat: Int, private val from: Int, private val to: Int) {
    private val kept = FloatArray(beat * 2)
    private val soft = minOf(256, beat / 4) // frames to rise and fall over, because hard edges click

    fun run(x: Float, frame: Int, side: Int): Float {
        val slot = frame.mod(beat) * 2 + side
        val into = frame - (from - beat)
        if (into in 0 until beat) kept[slot] = x * (minOf(into, beat - into).toFloat() / soft).coerceAtMost(1f)
        if (frame !in from until to) return 0f
        kept[slot] *= 0.6f
        return kept[slot] * (to - frame) / (to - from)
    }
}

/** The usual second-order filter, with formulas from Robert Bristow-Johnson's Audio EQ Cookbook. */
private class Biquad {
    private var b0 = 1f
    private var b1 = 0f
    private var b2 = 0f
    private var a1 = 0f
    private var a2 = 0f
    private val z1 = FloatArray(2)
    private val z2 = FloatArray(2)

    fun run(x: Float, side: Int): Float {
        val y = b0 * x + z1[side]
        z1[side] = b1 * x - a1 * y + z2[side]
        z2[side] = b2 * x - a2 * y
        return y
    }

    fun shelf(rate: Int, hz: Double, db: Double, low: Boolean) {
        val a = 10.0.pow(db / 40)
        val w = 2 * PI * hz / rate
        val c = if (low) cos(w) else -cos(w) // a high shelf is a low one mirrored
        val sign = if (low) 1 else -1
        val s = 2 * sqrt(a) * sin(w) / sqrt(2.0)
        set(
            a * (a + 1 - (a - 1) * c + s), sign * 2 * a * (a - 1 - (a + 1) * c), a * (a + 1 - (a - 1) * c - s),
            a + 1 + (a - 1) * c + s, sign * -2 * (a - 1 + (a + 1) * c), a + 1 + (a - 1) * c - s,
        )
    }

    fun pass(rate: Int, hz: Double, low: Boolean) {
        val w = 2 * PI * hz / rate
        val c = cos(w)
        val s = sin(w) / (2 * 0.9)
        val edge = if (low) 1 - c else 1 + c
        set(edge / 2, if (low) edge else -edge, edge / 2, 1 + s, -2 * c, 1 - s)
    }

    private fun set(b0: Double, b1: Double, b2: Double, a0: Double, a1: Double, a2: Double) {
        this.b0 = (b0 / a0).toFloat()
        this.b1 = (b1 / a0).toFloat()
        this.b2 = (b2 / a0).toFloat()
        this.a1 = (a1 / a0).toFloat()
        this.a2 = (a2 / a0).toFloat()
    }
}

/**
 * The mix as one piece of stereo sound. [old] holds [before] frames before the mix and then the mix, already at the
 * right speed. [new] holds the mix and then [after] frames after it. Both songs share one clock here, so their beats
 * cannot drift apart, however busy the phone is when this plays.
 */
internal fun render(old: ShortArray, new: ShortArray, before: Int, rate: Int, mix: CustomMix, after: Int = before): ShortArray {
    val total = new.size / 2 + before
    val length = total - before - after
    val sound = FloatArray(total * 2)
    val (oldEffects, newEffects) = Effects(rate) to Effects(rate)
    val echo = if (mix.filter == CustomMix.Filter.ECHO) Echo((mix.beatMs * rate / 1000).roundToInt(), before + length / 2, before + length) else null
    var oldGain = 1f
    var newGain = 0f
    for (block in 0 until total step BLOCK) {
        if (Thread.interrupted()) throw InterruptedException()
        val at = (block + BLOCK - before).toFloat() / length
        val now = at.coerceIn(0f, 1f)
        oldEffects.set(mix.bass.old(now), mix.treble.old(now), mix.filter.old(now))
        newEffects.set(mix.bass.new(now), mix.treble.new(now), mix.filter.new(now))
        // Outside the mix only one song is heard. Reaching that over a few blocks keeps hard edges from clicking.
        val oldTo = if (at <= 0) 1f else if (at >= 1) 0f else mix.volume.old(now)
        val newTo = if (at <= 0) 0f else if (at >= 1) 1f else mix.volume.new(now)
        val oldStep = ((oldTo - oldGain) / BLOCK).coerceIn(-1f / 256, 1f / 256)
        val newStep = ((newTo - newGain) / BLOCK).coerceIn(-1f / 256, 1f / 256)
        for (frame in block until minOf(block + BLOCK, total)) {
            oldGain += oldStep
            newGain += newStep
            for (side in 0..1) {
                val a = if (frame * 2 < old.size) oldEffects.run(old[frame * 2 + side] / 32768f, side) else 0f
                val b = if (frame >= before) newEffects.run(new[(frame - before) * 2 + side] / 32768f, side) else 0f
                sound[frame * 2 + side] = a * oldGain + b * newGain + (echo?.run(a * oldGain, frame, side) ?: 0f)
            }
        }
    }
    return limited(sound)
}

/** Turns loud moments down just enough, starting a little before them, because two full songs together would distort. */
private fun limited(sound: FloatArray): ShortArray {
    val part = BLOCK * 2
    val reach = 8
    val gains = FloatArray(sound.size / part + 1) { block ->
        var peak = 0f
        for (i in block * part until minOf((block + 1) * part, sound.size)) peak = maxOf(peak, abs(sound[i]))
        if (peak > 0.98f) 0.98f / peak else 1f
    }
    val lowest = FloatArray(gains.size) { i -> (maxOf(0, i - reach)..minOf(gains.lastIndex, i + reach)).minOf { gains[it] } }
    val smooth = FloatArray(gains.size) { i -> (i - reach + 1..i + reach - 1).map { lowest[it.coerceIn(gains.indices)] }.average().toFloat() }
    return ShortArray(sound.size) { (sound[it] * smooth[it / part] * 32767).coerceIn(-32768f, 32767f).toInt().toShort() }
}

/** Changes how fast stereo sound plays, but not how high it sounds, and gives it at another rate. */
@OptIn(UnstableApi::class)
internal fun stretch(sound: Stereo, speed: Float, rate: Int): ShortArray {
    if (speed == 1f && sound.rate == rate) return sound.samples
    val sonic = SonicAudioProcessor()
    sonic.setSpeed(speed)
    sonic.setOutputSampleRateHz(rate)
    sonic.configure(AudioProcessor.AudioFormat(sound.rate, 2, C.ENCODING_PCM_16BIT))
    sonic.flush(AudioProcessor.StreamMetadata.DEFAULT)
    var out = ShortArray((sound.samples.size / speed * rate / sound.rate).toInt() + 4096)
    var size = 0
    fun collect() {
        while (true) {
            val some = sonic.output.order(ByteOrder.nativeOrder()).asShortBuffer()
            if (!some.hasRemaining()) return
            val count = some.remaining()
            if (size + count > out.size) out = out.copyOf(maxOf(out.size * 5 / 4, size + count))
            some.get(out, size, count)
            size += count
        }
    }
    val piece = 8192
    val bytes = ByteBuffer.allocateDirect(piece * 2).order(ByteOrder.nativeOrder())
    for (from in sound.samples.indices step piece) {
        if (Thread.interrupted()) throw InterruptedException()
        bytes.clear()
        bytes.asShortBuffer().put(sound.samples, from, minOf(piece, sound.samples.size - from))
        bytes.limit(minOf(piece, sound.samples.size - from) * 2)
        sonic.queueInput(bytes)
        collect()
    }
    sonic.queueEndOfStream()
    collect()
    sonic.reset()
    return out.copyOf(size)
}

/** The old song from [JOIN_MS] before the clip starts until the mix ends, with its tempo changes. */
internal fun paced(sound: Stereo, mix: CustomMix, rate: Int): ShortArray {
    val parts = listOf(MEET_MS to 1f) + mix.rampSpeeds.map { mix.beatMs * mix.speed to it } + (mix.lengthMs * mix.speed to mix.speed)
    val out = ShortArray(((mix.leadMs + mix.lengthMs) * rate / 1000).roundToInt() * 2)
    var from = JOIN_MS
    var at = 0.0
    parts.forEachIndexed { index, (length, speed) ->
        fun frame(ms: Double) = (ms * sound.rate / 1000).roundToInt() * 2
        val part = stretch(Stereo(sound.samples.copyOfRange(frame(from - JOIN_MS), minOf(frame(from + length + JOIN_MS + SPARE_MS), sound.samples.size)), sound.rate), speed, rate)
        val size = minOf(part.size / 2, ((length + 2 * JOIN_MS) / speed * rate / 1000).roundToInt())
        val start = ((at - JOIN_MS / speed) * rate / 1000).roundToInt()
        val join = 2 * JOIN_MS / speed * rate / 1000 // each part fades into the next, because a hard edge clicks
        for (frame in 0 until size) {
            val to = start + frame
            if (to < 0 || to * 2 >= out.size) continue
            val rise = if (index == 0) 1.0 else (frame / join).coerceAtMost(1.0)
            val fall = if (index == parts.lastIndex) 1.0 else ((size - frame) / join).coerceAtMost(1.0)
            for (side in 0..1) out[to * 2 + side] = (out[to * 2 + side] + part[frame * 2 + side] * rise * fall).coerceIn(-32768.0, 32767.0).toInt().toShort()
        }
        from += length
        at += length / speed
    }
    return out
}

internal const val JOIN_MS = 8.0
private const val SPARE_MS = 20.0 // a stretched part ends in a little silence, which would cut its fade short

/**
 * Makes the clips for two songs. Reading and stretching them is the slow part, so the sound is kept until [close] and
 * trying another curve only mixes again. Not for the main thread, nor for two threads at once.
 */
class MixBench(private val oldId: String, private val newId: String) : Closeable {
    private val names = "${Waves.key(oldId)}>${Waves.key(newId)}"
    private val old = lazy { SoundReader(songSource(), songUri(oldId)) }
    private val new = lazy { SoundReader(songSource(), songUri(newId)) }
    private var newSound: Pair<List<Any>, Stereo>? = null
    private var oldSound: Pair<List<Any>, ShortArray>? = null

    /** Both songs are as loud in the clip as they are by themselves, or it would be heard when the players change. */
    private fun gains() = Loudness.gain(oldId) to Loudness.gain(newId)

    private fun ShortArray.times(gain: Float) = if (gain == 1f) this else ShortArray(size) { (this[it] * gain).roundToInt().toShort() }

    fun clip(mix: CustomMix): File {
        fun file() = MixClips.file(gains().let { if (it == 1f to 1f) names else "$names $it" }, mix)
        file().let { if (it.isFile) return it.also { it.setLastModified(System.currentTimeMillis()) } }
        val (old, new) = sounds(mix) // reading a song can be how its loudness gets known
        val (oldGain, newGain) = gains()
        return MixClips.save(file(), render(old.times(oldGain), new.samples.times(newGain), (mix.leadMs * new.rate / 1000).roundToInt(), new.rate, mix, (mix.tailMs * new.rate / 1000).roundToInt()), new.rate)
    }

    /** Both songs as they go into the mix: the old one at its new speed, and the new one from where the mix starts. */
    fun sounds(mix: CustomMix): Pair<ShortArray, Stereo> {
        val newKey = listOf(mix.inMs, mix.lengthMs)
        val new = newSound?.takeIf { it.first == newKey }?.second
            ?: new.value.stereo(mix.inMs, mix.lengthMs + mix.tailMs).also { newSound = newKey to it }
        val oldKey = listOf(mix.outMs, mix.lengthMs, mix.speed, new.rate)
        val old = oldSound?.takeIf { it.first == oldKey }?.second ?: run {
            paced(old.value.stereo(mix.startsMs - JOIN_MS, mix.outMs - mix.startsMs + mix.lengthMs * mix.speed + 2 * JOIN_MS), mix, new.rate)
        }.also { oldSound = oldKey to it }
        return old to new
    }

    override fun close() {
        if (old.isInitialized()) old.value.close()
        if (new.isInitialized()) new.value.close()
    }
}

/** Finished clips. They can be made again, so they live in the cache and only the latest stay. */
object MixClips {
    private const val VERSION = 4 // raise it when the same mix should sound different
    private const val KEEP = 20 // up to 10 MB each
    private lateinit var folder: File

    fun init(context: Context) {
        folder = File(context.cacheDir, "mixes")
    }

    fun file(songs: String, mix: CustomMix): File {
        val name = java.security.MessageDigest.getInstance("SHA-256").digest("$VERSION $songs ${lunaJson.encodeToString(mix)}".toByteArray())
        return File(folder, name.take(16).joinToString("") { "%02x".format(it) } + ".wav")
    }

    /** Written beside its final name first, so a half-written clip is never played. */
    @Synchronized
    fun save(file: File, sound: ShortArray, rate: Int): File {
        folder.mkdirs()
        val new = File(folder, file.name + ".new")
        val bytes = ByteBuffer.allocate(44 + sound.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        bytes.put("RIFF".toByteArray()).putInt(36 + sound.size * 2).put("WAVEfmt ".toByteArray()).putInt(16)
        bytes.putShort(1).putShort(2).putInt(rate).putInt(rate * 4).putShort(4).putShort(16)
        bytes.put("data".toByteArray()).putInt(sound.size * 2)
        bytes.asShortBuffer().put(sound)
        new.writeBytes(bytes.array())
        if (!new.renameTo(file)) throw java.io.IOException("No room to save the mix")
        folder.listFiles().orEmpty().filter { it.name.endsWith(".wav") }.sortedByDescending { it.lastModified() }.drop(KEEP).forEach { it.delete() }
        return file
    }

    fun read(file: File): Stereo {
        val bytes = ByteBuffer.wrap(file.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        val rate = bytes.getInt(24)
        bytes.position(44)
        return Stereo(ShortArray(bytes.remaining() / 2) { bytes.getShort() }, rate)
    }

    suspend fun make(oldId: String, newId: String, mix: CustomMix): File =
        runInterruptible(Dispatchers.IO) { MixBench(oldId, newId).use { it.clip(mix) } }
}
