package app.luna.player

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.os.SystemClock
import androidx.core.content.edit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.io.File
import java.io.IOException
import java.util.stream.Collectors
import java.util.stream.IntStream
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * A whole song as the mixing editor draws it. [bass], [middle] and [treble] are loudness from 0 to 100, each against
 * its own loudest moment, for every [COLUMN_MS]. [voice] is how much singing Luna hears in every [VOICE_MS], but only near
 * the start and the end, where mixes are. [bars] has the beats around every [SPOT_MS], each counted from one that starts a bar.
 */
@Serializable
class Wave(val lengthMs: Long, val startMs: Double, val endMs: Double, val bass: ByteArray, val middle: ByteArray, val treble: ByteArray, val bars: List<Beats>, val key: Int? = null, val voice: ByteArray = ByteArray(0)) {
    /** The beats around this moment. Ask for the middle of what has to be on the beat, because they fit best there. */
    fun beatsAt(ms: Double): Beats = bars[(ms / SPOT_MS).roundToInt().coerceIn(bars.indices)]

    /** Whether someone sings for a good part of this time. Best at about 7 seconds: it then hears 9 of 10 singers, and one where there is none in 1 of 17. */
    fun sings(fromMs: Double, toMs: Double) = voiceLevel(fromMs, toMs) > 10

    internal fun voiceLevel(fromMs: Double, toMs: Double) = ((fromMs / VOICE_MS).roundToInt() until (toMs / VOICE_MS).roundToInt()).map { voice.getOrElse(it) { 0 } }.average()

    companion object {
        const val COLUMN_MS = 25
        const val STRETCH_MS = 30_000.0
        const val STEP_MS = 15_000.0
        const val SPOT_MS = 5000.0
        const val VOICE_MS = 975.0
    }
}

internal fun wave(sound: Sound, hearing: Hearing? = null): Wave {
    val rate = sound.rate
    val column = rate * Wave.COLUMN_MS / 1000
    val columns = sound.samples.size / column
    val levels = List(3) { FloatArray(columns) }
    // Two gentle splits, at about 150 and 2000 Hz.
    val lowPart = (1 - Math.exp(-2 * PI * 150 / rate)).toFloat()
    val highPart = (1 - Math.exp(-2 * PI * 2000 / rate)).toFloat()
    var low = 0f
    var notHigh = 0f
    for (c in 0 until columns) for (i in c * column until (c + 1) * column) {
        val x = sound.samples[i]
        low += lowPart * (x - low)
        notHigh += highPart * (x - notHigh)
        levels[0][c] = maxOf(levels[0][c], abs(low))
        levels[1][c] = maxOf(levels[1][c], abs(notHigh - low))
        levels[2][c] = maxOf(levels[2][c], abs(x - notHigh))
    }
    fun small(level: FloatArray): ByteArray {
        val loudest = (level.maxOrNull() ?: 0f).coerceAtLeast(1e-6f)
        return ByteArray(columns) { (level[it] / loudest * 100).roundToInt().toByte() }
    }

    val hits = hits(sound.samples, rate)
    val stretch = (Wave.STRETCH_MS * hits.perSecond / 1000).toInt()
    val step = (Wave.STEP_MS * hits.perSecond / 1000).toInt()
    val stepMs = step * 1000 / hits.perSecond
    val stretches = (0..(hits.bass.size - stretch).coerceAtLeast(0) step step).map { hits.part(it, minOf(it + stretch, hits.bass.size)) }
    val first = stretches.onAllCores { _, part -> findBeats(part) }
    // One song has one tempo, give or take. A stretch heard at half or double speed is listened to again near the usual one.
    val usual = first.filterNotNull().sortedBy { it.beats.bpm }.let { found ->
        val half = found.sumOf { it.beats.strength } / 2
        var sum = 0.0
        found.firstOrNull { sum += it.beats.strength; sum >= half }?.beats?.bpm
    }
    val starts = HashMap<Int, FloatArray?>()
    fun near(bpm: Double) = settle(stretches.onAllCores { index, part ->
        first[index]?.takeIf { abs(it.beats.bpm / bpm - 1) < 0.03 } ?: findBeats(part, bpm)
            ?: Stretch(Beats(60_000 / bpm, 0.0, 0.0), DoubleArray(STEPS), DoubleArray(STEPS))
    }, stepMs) { i -> starts.getOrPut(i) { hearing?.barStarts(sound, i * stepMs) } }
    fun List<Beats>.steady() = count { it.strength >= STEADY }
    // Dotted rhythms can sound like a beat at two thirds or one and a half times the real speed. The stretches don't agree then, so see if they do at those.
    var bars = near(usual ?: 120.0)
    if (usual != null && bars.steady() < bars.size / 2) bars = (listOf(bars) + listOf(usual / 1.5, usual * 1.5).filter { it in 60.0..200.0 }.map(::near)).maxBy { it.steady() }
    bars = follow(hits, bars, stepMs, sound.samples.size * 1000.0 / rate).map { it.copy(firstMs = sound.startMs + it.firstMs) }
    val (start, end) = loudPart(sound)
    val voice = if (hearing == null) ByteArray(0) else ByteArray((sound.samples.size * 1000.0 / rate / Wave.VOICE_MS).toInt()) {
        val at = sound.startMs + it * Wave.VOICE_MS
        if (at in start..start + SUNG_MS || at in end - SUNG_MS..end) hearing.voice(sound, it * Wave.VOICE_MS) else 0
    }
    return Wave(sound.samples.size * 1000L / rate, start, end, small(levels[0]), small(levels[1]), small(levels[2]), bars, findKey(sound.samples, rate), voice)
}

private const val SUNG_MS = 60_000 // Auto Mix starts up to 15 bars before the end

/** Each part put where it says it started, so what they share or miss at their edges moves nothing after it. */
internal fun joined(parts: List<Sound>, lengthMs: Long): Sound {
    val rate = parts[0].rate
    val whole = FloatArray((lengthMs * rate / 1000).toInt())
    for (part in parts) {
        val from = (part.startMs * rate / 1000).roundToInt()
        val skip = (-from).coerceIn(0, part.samples.size) // sound from before 0 is only the encoder starting up
        if (from < whole.size) part.samples.copyInto(whole, from + skip, skip, minOf(part.samples.size, whole.size - from))
    }
    return Sound(whole, rate, 0.0)
}

private fun <T, R> List<T>.onAllCores(work: (Int, T) -> R): List<R> =
    IntStream.range(0, size).parallel().mapToObj { Box(work(it, this[it])) }.collect(Collectors.toList()).map { it.value }

private class Box<T>(val value: T) // Java's streams do not take nulls

/** Listens to whole songs, one at a time. Everything here can be made again, so it lives in the cache. */
object Waves {
    private const val VERSION = 10 // raise it when the analysis changes, so songs are listened to again. Up to 2, a lost connection could cut one short
    private const val PARTS = 4
    private const val START_MS = 76_000L // just enough stretches for a beat to be trusted
    private const val LONGEST_MS = 12 * 60_000L

    private lateinit var app: Context
    private lateinit var folder: File
    private lateinit var file: SharedPreferences
    private val turn = Mutex()
    private val _tempos = MutableStateFlow(emptyMap<String, Int>())

    /** Beats a minute of every song listened to, by [key]. */
    val tempos: StateFlow<Map<String, Int>> = _tempos

    fun init(context: Context) {
        app = context.applicationContext
        folder = File(context.cacheDir, "waves")
        file = context.getSharedPreferences("tempos$VERSION", Context.MODE_PRIVATE)
        _tempos.value = file.all.mapNotNull { (key, bpm) -> (bpm as? Int)?.let { key to it } }.toMap()
    }

    /** A fixed song plays another version, with its own beats. */
    fun key(id: String): String = songAddress(id, BrokenSongs.fixes.value[id]).removePrefix("luna:")

    private fun file(key: String) = File(folder, "${key.replace('/', '+')}.$VERSION")

    private suspend fun saved(key: String): Wave? = runInterruptible(Dispatchers.IO) {
        file(key).takeIf { it.isFile }?.let { runCatching { lunaJson.decodeFromString<Wave>(it.readText()) }.getOrNull() }
    }

    /** Where the music ends, before silence or the last of a fade. Listens to only the end of a song that is new. */
    suspend fun endOf(id: String): Double = saved(key(id))?.endMs ?: runInterruptible(Dispatchers.IO) {
        SoundReader(songSource(), songUri(id)).use { loudPart(it.read(it.lengthMs - 35_000, 35_000)).second }
    }

    /** What is already known of a song: all of it, or else its start. */
    suspend fun known(id: String): Wave? = saved(key(id)) ?: saved(key(id) + START)

    /** Only the start of a song, which is enough to tell whether it would follow another well, for a third of the data. */
    suspend fun startOf(id: String): Wave = turn.withLock {
        known(id) ?: run {
            val began = SystemClock.elapsedRealtime()
            val sound = runInterruptible(Dispatchers.IO) {
                SoundReader(songSource(), songUri(id)).use { reader ->
                    reader.read(0, START_MS).also { Log.d("LunaMix", "Read the start of $id, ${reader.fetched / 1024} KB in ${SystemClock.elapsedRealtime() - began} ms") }
                }
            }
            withContext(Dispatchers.Default) { wave(sound) }.also { save(key(id) + START, it) }
        }
    }

    private suspend fun save(key: String, wave: Wave) = withContext(Dispatchers.IO) {
        folder.mkdirs()
        val file = File(folder, file(key).name + ".new")
        file.writeText(lunaJson.encodeToString(wave))
        file.renameTo(file(key))
    }

    suspend fun of(id: String): Wave = turn.withLock {
        val uri = songUri(id)
        val key = key(id)
        val wave = saved(key) ?: listen(uri).also { save(key, it) }
        val steady = wave.bars.filter { it.strength >= STEADY }
        if (steady.isNotEmpty()) steady[steady.size / 2].bpm.roundToInt().let { bpm ->
            _tempos.value += key to bpm
            file.edit { putInt(key, bpm) }
        }
        wave
    }

    private const val START = ".start"

    private suspend fun listen(uri: Uri): Wave = coroutineScope {
        val began = SystemClock.elapsedRealtime()
        // The version that also plays, so it is fetched only once, and both have the same clock.
        val source = songSource()
        fun reader() = SoundReader(source, uri)
        val length = runInterruptible(Dispatchers.IO) { reader().use { it.lengthMs } }
        if (length > LONGEST_MS) throw TooLong()
        // Decoding mostly waits on Android's media service, so several parts at once take little longer than one.
        val each = length / PARTS + 1
        val parts = List(PARTS) { part -> async { runInterruptible(Dispatchers.IO) { reader().use { it.read(part * each, each) } } } }.awaitAll()
        val read = SystemClock.elapsedRealtime()
        val wave = withContext(Dispatchers.Default) { Hearing.open(app).use { wave(joined(parts, length), it) } }
        Log.d("LunaMix", "Read a song in ${read - began} ms and heard its beats in ${SystemClock.elapsedRealtime() - read} ms")
        wave
    }

    class TooLong : IOException("Songs over 12 minutes can't be mixed by hand yet")
}
