package app.luna.player

import android.content.Context
import android.os.Build
import androidx.media3.common.C
import androidx.media3.common.Player
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.io.File
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * What both players were doing at one moment: where in their sound they were, or -1 when not playing, and how loud.
 * [new] is true once the main player is on the new song.
 */
@Serializable
class Moment(val ms: Int, val new: Boolean, val main: Int, val mainVolume: Float, val helper: Int, val helperVolume: Float)

/** One change of songs, as it really went. With a [mix] the helper played its clip, and otherwise the end of [old]. */
@Serializable
class Change(val at: Long, val old: Song, val new: Song, val mix: CustomMix?, val moments: List<Moment>) {
    val blended get() = moments.any { it.helper >= 0 }
}

/**
 * Notes where both players are around every change of songs, while the listener has switched that on. No sound is kept:
 * the songs and the clip can be read again, and with these notes they add up to what the phone was told to play.
 */
object AudioCheck {
    private const val KEEP = 10
    private const val AROUND = 4000
    private lateinit var folder: File

    /** Goes up with every change kept or removed. */
    val changes = MutableStateFlow(0)

    fun init(context: Context) {
        folder = File(context.cacheDir, "changes")
    }

    suspend fun all(): List<Change> = withContext(Dispatchers.IO) {
        folder.listFiles().orEmpty().sortedByDescending { it.name }.mapNotNull { runCatching { lunaJson.decodeFromString<Change>(it.readText()) }.getOrNull() }
    }

    private suspend fun save(change: Change) {
        withContext(Dispatchers.IO) {
            try {
                folder.mkdirs()
                File(folder, "${change.at}").writeText(lunaJson.encodeToString(change))
                folder.listFiles().orEmpty().sortedByDescending { it.name }.drop(KEEP).forEach { it.delete() }
            } catch (e: java.io.IOException) {
                Log.w("LunaMix", "Could not keep a change of songs", e)
            }
        }
        changes.value++
    }

    /** Runs until cancelled. [helper] is null while there is none, and [mix] is what its clip was made from. */
    suspend fun record(main: Player, helper: () -> Player?, mix: () -> CustomMix?) {
        val moments = ArrayDeque<Moment>()
        val began = System.nanoTime()
        var old = main.currentMediaItem
        var new = old
        var used: CustomMix? = null
        var changing = false
        var lastBusy = 0
        fun forget() {
            moments.clear()
            old = main.currentMediaItem
            new = old
            used = null
            changing = false
        }
        while (true) {
            delay(10)
            if (!main.playWhenReady) { // the listener stopped it, so a silence would mean nothing
                forget()
                delay(200)
                continue
            }
            val ms = ((System.nanoTime() - began) / 1_000_000).toInt()
            val other = helper()
            val item = main.currentMediaItem
            if (item?.mediaId != new?.mediaId) {
                // Luna's own changes happen while the helper is heard, or when a song is over. Any other is the listener's.
                val ended = moments.lastOrNull()?.let { !it.new && it.main > length - 1500 } == true
                if (new?.mediaId != old?.mediaId || !(ended || other?.isPlaying == true && other.volume > 0)) {
                    forget()
                    continue
                }
                new = item
                changing = true
                lastBusy = ms
            }
            if (main.duration != C.TIME_UNSET) length = main.duration
            val position = if (other?.isPlaying == true) other.currentPosition.toInt() else -1
            if (position >= 0) {
                if (!changing) used = mix()
                changing = true
                lastBusy = ms
            }
            moments += Moment(ms, new?.mediaId != old?.mediaId, if (main.isPlaying) main.currentPosition.toInt() else -1, main.volume, position, if (position >= 0) other!!.volume else 0f)
            if (!changing) while (moments.first().ms < ms - AROUND) moments.removeFirst()
            else if (ms - lastBusy > AROUND) {
                val (from, to) = old to new
                if (from != null && to != null && from.mediaId != to.mediaId) save(Change(System.currentTimeMillis(), from.toSong(), to.toSong(), used, moments.toList()))
                forget()
            }
        }
    }

    private var length = Long.MAX_VALUE

    /** Reads the songs again and looks for what went wrong. Slow, and streams what is not on the phone. */
    suspend fun check(change: Change): Checked = runInterruptible(Dispatchers.IO) {
        val pieces = pieces(change)
        val sounds = mutableMapOf<Piece.Source, Placed>()
        var off: Double? = null
        for ((source, id) in listOf(Piece.Source.OLD to change.old.id, Piece.Source.NEW to change.new.id)) {
            val inMix = change.mix?.let { if (source == Piece.Source.OLD) it.startsMs to it.outMs + it.lengthMs * it.speed else it.inMs to it.inMs + it.lengthMs + it.tailMs }
            val heard = pieces.filter { it.source == source && it.loud }.map { it.from + it.offset to it.to + it.offset } + listOfNotNull(inMix)
            if (heard.isEmpty()) continue
            val from = (heard.minOf { it.first } - 1000).coerceAtLeast(0.0)
            sounds[source] = SoundReader(songSource(), songUri(id)).use { Placed(it.stereo(from, heard.maxOf { it.second } + 1000 - from), from) }
        }
        if (change.mix != null) MixBench(change.old.id, change.new.id).use { bench ->
            sounds[Piece.Source.MIX] = Placed(MixClips.read(bench.clip(change.mix)), 0.0)
            off = beatsApart(change.mix, bench)
        }
        val rate = (sounds[Piece.Source.MIX] ?: sounds.values.firstOrNull() ?: throw java.io.IOException("Nothing was heard")).sound.rate
        val sound = heard(change, pieces, sounds, rate)
        Checked(change, pieces, sound, rate, (joins(change) + faults(change, pieces, sound, rate, sounds) + listOfNotNull(off?.let { late(change, pieces, it) })).sortedBy { it.ms }, off)
    }

    private fun beatsApart(mix: CustomMix, bench: MixBench): Double? {
        // Only where Luna lined them up and both can be heard. Songs of very different tempo never play together.
        if (mix.entryMs > 0 || mix.volume == CustomMix.Volume.SWITCH || mix.filter == CustomMix.Filter.ECHO) return null
        val (old, new) = bench.sounds(mix)
        val lead = (mix.leadMs * new.rate / 1000).roundToInt() * 2
        return apart(old.copyOfRange(lead, old.size), new.samples.copyOf(old.size - lead), new.rate, mix.beatMs)
    }

    private fun late(change: Change, pieces: List<Piece>, off: Double): Finding? {
        val mix = change.mix ?: return null
        if (abs(off) < BEATS_MS) return null
        val at = pieces.firstOrNull { it.source == Piece.Source.MIX && it.loud }?.let { mix.leadMs - it.offset } ?: return null
        return Finding(Finding.Kind.BEATS, at, mix.lengthMs, "The new song's beat lands about ${abs(off).roundToInt()} ms ${if (off > 0) "after" else "before"} the old one's.", sure = false)
    }

    internal const val BEATS_MS = 25 // measured to within about 8, and from 20 on two drum hits start to sound like two
}

/** A stretch in which one player kept going. What it played at [Change] time t is at t + [offset] of its [source]. */
class Piece(val source: Source, val helper: Boolean, val from: Double, val to: Double, val offset: Double, val loud: Boolean) {
    enum class Source { OLD, MIX, NEW }
}

class Finding(val kind: Kind, val ms: Double, val lengthMs: Double, val about: String, val sure: Boolean) {
    enum class Kind(val title: String) {
        SILENCE("Silence"), REPEAT("Repeated sound"), SKIP("Skipped sound"), CLICK("Click"),
        TOO_LOUD("Distortion"), JUMP("Loudness jump"), BEATS("Beats apart"),
    }
}

/** [sound] is what the phone was told to play, in stereo, where 1 is the loudest a phone can. [beatsOff] is how many ms the new song's beat comes after the old one's. */
class Checked(val change: Change, val pieces: List<Piece>, val sound: FloatArray, val rate: Int, val findings: List<Finding>, val beatsOff: Double?) {
    val lengthMs = sound.size / 2 * 1000.0 / rate

    /** The loudest moment of every 10 ms. */
    val peaks = peaks(sound, rate)

    /** Which of the two songs, or their mix, was loudest at this moment. Null in silence. */
    fun source(ms: Double) = pieces.filter { ms in it.from..it.to && change.moments.volume(ms, it.helper) > 0.02f }.maxByOrNull { change.moments.volume(ms, it.helper) }?.source

    /** Everything somebody else needs to see what happened, or to make the same mix again. */
    fun report(version: String): String = buildString {
        appendLine("Luna audio check, $version, ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE}")
        appendLine("From: ${change.old.title} by ${change.old.artist} (${change.old.id}, played ${Waves.key(change.old.id)})")
        appendLine("To: ${change.new.title} by ${change.new.artist} (${change.new.id}, played ${Waves.key(change.new.id)})")
        appendLine("Mix: ${change.mix?.let { lunaJson.encodeToString(it) } ?: if (change.blended) "crossfade" else "none"}")
        appendLine(if (findings.isEmpty()) "Nothing found." else "Found:")
        findings.forEach { appendLine("- ${seconds(it.ms)} ${it.kind.title}${if (it.sure) "" else " (maybe)"}: ${it.about}") }
        if (change.mix != null) appendLine("New beat after old beat: ${beatsOff?.let { "%.0f ms".format(java.util.Locale.ROOT, it) } ?: "not measured"}")
        appendLine("Played:")
        pieces.filter { it.loud }.sortedBy { it.from }.forEach {
            appendLine("- ${seconds(it.from)} to ${seconds(it.to)} ${it.source.name.lowercase()} from ${seconds(it.from + it.offset)}, ${if (it.helper) "helper" else "main"}")
        }
        appendLine("Volume of main/helper, where it changed:")
        var last: Pair<Int, Int>? = null
        change.moments.forEach {
            val now = (it.mainVolume * 10).roundToInt() to (it.helperVolume * 10).roundToInt()
            if (now != last) append("${seconds((it.ms - change.moments[0].ms).toDouble())} ${now.first}/${now.second}, ")
            last = now
        }
        appendLine().appendLine("Loudness in dB, every half second:")
        val step = rate / 2 * 2
        append((0 until sound.size / step).joinToString(" ") { decibels(rms(sound, it * step, (it + 1) * step)).roundToInt().toString() })
    }
}

internal fun seconds(ms: Double) = "%.2f s".format(java.util.Locale.ROOT, ms / 1000)

/** A stretch of a song that starts at [fromMs] of it. */
internal class Placed(val sound: Stereo, val fromMs: Double)

private fun List<Moment>.volume(ms: Double, helper: Boolean): Float {
    val at = ms + first().ms
    val found = binarySearch { it.ms.compareTo(at) }
    val next = if (found >= 0) found else -found - 1
    fun of(i: Int) = this[i.coerceIn(indices)].let { if (helper) it.helperVolume else it.mainVolume }
    val (a, b) = this[(next - 1).coerceIn(indices)].ms to this[next.coerceIn(indices)].ms
    return if (a == b) of(next) else of(next - 1) + (of(next) - of(next - 1)) * ((at - a) / (b - a)).toFloat()
}

private const val MISSED_MS = 100 // a busy phone notes nothing for a while. A player that went on all that time was not silent

/** Where each player kept going without a jump or a standstill. A player that waits for sound says it plays, but stays in place. */
internal fun pieces(change: Change): List<Piece> = listOf(false, true).flatMap { helper ->
    val all = change.moments
    val start = all.first().ms
    fun place(i: Int) = if (helper) all[i].helper else all[i].main
    fun source(i: Int) = if (helper) (if (change.mix != null) Piece.Source.MIX else Piece.Source.OLD) else if (all[i].new) Piece.Source.NEW else Piece.Source.OLD
    fun moves(i: Int): Boolean {
        if (place(i) < 0) return false
        var (a, b) = i to i
        while (a > 0 && all[i].ms - all[a].ms < 50 && place(a - 1) in 0..place(i) && source(a - 1) == source(i)) a--
        while (b < all.lastIndex && all[b].ms - all[i].ms < 50 && place(b + 1) >= place(i) && source(b + 1) == source(i)) b++
        return b > a && place(b) - place(a) > (all[b].ms - all[a].ms) / 2
    }
    fun offset(i: Int) = place(i) - (all[i].ms - start)
    val found = mutableListOf<Piece>()
    var run = mutableListOf<Int>()
    fun close() {
        if (run.size > 1) {
            val loud = run.filter { (if (helper) all[it].helperVolume else all[it].mainVolume) > 0.02f }
            val offsets = loud.ifEmpty { run }.map(::offset).sorted()
            found += Piece(source(run[0]), helper, (all[run.first()].ms - start).toDouble(), (all[run.last()].ms - start).toDouble(), offsets[offsets.size / 2].toDouble(), loud.isNotEmpty())
        }
        run = mutableListOf()
    }
    for (i in all.indices) {
        val fits = moves(i) && run.lastOrNull().let { it == null || source(it) == source(i) && abs(offset(i) - offset(it)) < if (all[i].ms - all[it].ms > MISSED_MS) 100 else 25 }
        if (!fits) close()
        if (moves(i)) run += i
    }
    close()
    found
}

/** Adds up what every player was told to play, as loud as it was told to. */
internal fun heard(change: Change, pieces: List<Piece>, sounds: Map<Piece.Source, Placed>, rate: Int): FloatArray {
    val total = ((change.moments.last().ms - change.moments.first().ms) / 1000.0 * rate).toInt()
    val out = FloatArray(total * 2)
    for (piece in pieces.filter { it.loud }) {
        val from = sounds[piece.source] ?: continue
        val sound = from.sound
        val ratio = sound.rate.toDouble() / rate
        // On a whole sample when it can be, so that the sound stays exactly what it was.
        val shift = ((piece.offset - from.fromMs) * sound.rate / 1000).roundToInt()
        var volume = 0f
        var step = 0f
        for (frame in (piece.from * rate / 1000).toInt() until minOf(total, (piece.to * rate / 1000).toInt())) {
            if (frame % 48 == 0 || frame == (piece.from * rate / 1000).toInt()) {
                volume = change.moments.volume(frame * 1000.0 / rate, piece.helper)
                step = (change.moments.volume((frame + 48) * 1000.0 / rate, piece.helper) - volume) / 48
            } else volume += step
            val place = frame * ratio + shift
            val at = place.toInt()
            if (place < 0 || at * 2 + 3 >= sound.samples.size) continue
            val part = (place - at).toFloat()
            for (side in 0..1) out[frame * 2 + side] += volume * (sound.samples[at * 2 + side] * (1 - part) + sound.samples[at * 2 + 2 + side] * part) / 32768
        }
    }
    return out
}

/** Whether the players were at the same place when one took over from the other. */
internal fun joins(change: Change): List<Finding> {
    val all = change.moments
    val mix = change.mix
    /** How far the player that takes over is ahead, and where the change of players is. */
    fun join(name: String, new: Boolean, toHelper: Boolean, ahead: (Moment) -> Double): Finding? {
        fun coming(it: Moment) = if (toHelper) it.helperVolume else it.mainVolume
        val half = all.filter { it.new == new }.maxOfOrNull(::coming)?.div(2)?.takeIf { it > 0 } ?: return null // a loud song never plays at full volume
        val at = (1..all.lastIndex).firstOrNull { all[it].new == new && all[it - 1].new == new && all[it].helper >= 0 && coming(all[it]) >= half && coming(all[it - 1]) < half } ?: return null
        val off = all.subList(0, at + 1).takeLastWhile { it.new == new && it.main >= 0 && it.helper >= 0 && all[at].ms - it.ms < 150 }.ifEmpty { return null }.map(ahead).average()
        if (abs(off) <= JOIN_CLOSE_MS) return null
        val length = abs(off).roundToInt()
        return Finding(
            if (off < 0) Finding.Kind.REPEAT else Finding.Kind.SKIP, (all[at].ms - all[0].ms).toDouble(), abs(off),
            "$length ms of $name ${if (off < 0) "played twice" else "went missing"} when one player took over from the other.", sure = abs(off) > 40,
        )
    }
    return listOfNotNull(
        join("the old song", new = false, toHelper = true) { it.helper + (mix?.startsMs ?: 0.0) - it.main },
        mix?.let { join("the new song", new = true, toHelper = false) { it.main - (mix.inMs + it.helper - mix.leadMs) } },
    )
}

private const val JOIN_CLOSE_MS = 20 // two drum hits further apart than this start to sound like two

private const val BLOCK_MS = 10

// Easier to reach than for the sum, so that what a song only just has is not taken for a fault.
private const val OWN_CLICK = 4
private const val OWN_JUMP = 5

private fun peaks(sound: FloatArray, rate: Int): FloatArray {
    val block = rate * BLOCK_MS / 1000 * 2
    return FloatArray(sound.size / block) { part -> (part * block until (part + 1) * block).maxOf { abs(sound[it]) } }
}

private fun rms(sound: FloatArray, from: Int, to: Int): Double {
    var sum = 0.0
    for (i in from until to) sum += sound[i] * sound[i]
    return sqrt(sum / (to - from))
}

private fun decibels(level: Double) = 20 * log10(level.coerceAtLeast(1e-5))

/** What can be seen in the sound itself. Clicks and jumps that a song has of its own are left out. */
internal fun faults(change: Change, pieces: List<Piece>, sound: FloatArray, rate: Int, sounds: Map<Piece.Source, Placed>): List<Finding> {
    val own = (sounds - Piece.Source.MIX).mapValues { (_, it) ->
        val alone = FloatArray(it.sound.samples.size) { i -> it.sound.samples[i] / 32768f }
        (clicks(alone, it.sound.rate, OWN_CLICK) + jumps(alone, it.sound.rate, OWN_JUMP)).map { found -> found.kind to found.ms + it.fromMs }
    }
    fun isOwn(found: Finding) = pieces.filter { it.loud && found.ms in it.from - 20..it.to + 20 }.any { piece ->
        val ms = found.ms + piece.offset
        val places = if (piece.source == Piece.Source.MIX) change.mix!!.places(ms) else listOf(piece.source to ms)
        // Stretching moves a click a little.
        val near = if (found.kind == Finding.Kind.JUMP) 600 else if (piece.source == Piece.Source.MIX) 25 else 2
        places.any { (source, at) -> own[source].orEmpty().any { (kind, own) -> kind == found.kind && abs(own - at) < near } }
    }
    // How a player starts and stops is up to Android, so a hard edge there is only in these sums.
    val clicks = clicks(sound, rate).filter { found -> pieces.none { it.loud && (abs(it.from - found.ms) < 15 || abs(it.to - found.ms) < 15) } }
    return silences(change, pieces, sound, rate) + tooLoud(sound, rate) + (clicks + jumps(sound, rate)).filterNot(::isOwn)
}

/** Where in both songs this moment of the clip comes from. */
private fun CustomMix.places(clipMs: Double): List<Pair<Piece.Source, Double>> {
    var left = clipMs
    var old = startsMs
    for ((length, speed) in listOf(MEET_MS to 1f) + rampSpeeds.map { beatMs * speed / it to it } + (Double.MAX_VALUE to speed)) {
        old += minOf(left, length) * speed
        left -= minOf(left, length)
    }
    return listOf(Piece.Source.OLD to old, Piece.Source.NEW to clipMs - leadMs + inMs)
}

private fun silences(change: Change, pieces: List<Piece>, sound: FloatArray, rate: Int): List<Finding> {
    val quiet = peaks(sound, rate).map { it < 0.001f }
    return quiet.runs().filter { it.first > 0 && it.last < quiet.lastIndex && it.count() * BLOCK_MS >= 40 }.mapNotNull { run ->
        val (from, to) = run.first * BLOCK_MS.toDouble() to (run.last + 1) * BLOCK_MS.toDouble()
        val nobody = (run.first..run.last).count { part ->
            val ms = (part + 0.5) * BLOCK_MS
            pieces.none { it.loud && ms in it.from - 5..it.to + 5 && change.moments.volume(ms, it.helper) > 0.02f }
        } * BLOCK_MS
        when {
            nobody >= 30 -> Finding(Finding.Kind.SILENCE, from, to - from, "${(to - from).roundToInt()} ms of silence, and for $nobody ms of it neither player was playing.", sure = true)
            to - from >= 200 -> Finding(Finding.Kind.SILENCE, from, to - from, "${(to - from).roundToInt()} ms of silence, while a player was playing. The music itself is silent here.", sure = false)
            else -> null // music has short stops
        }
    }
}

/**
 * A click is one sudden bend in a sound that is smooth right before and right after it. A drum bends just as suddenly,
 * but rings on.
 */
private fun clicks(sound: FloatArray, rate: Int, times: Int = 9): List<Finding> {
    val frames = sound.size / 2
    val near = rate / 500 // a click can be a pulse with two edges
    val around = 3 * near
    val found = mutableListOf<Finding>()
    val sums = Array(2) { DoubleArray(frames + 1) }
    fun bend(i: Int, side: Int) = if (i < 1 || i >= frames - 1) 0f else sound[i * 2 + 2 + side] - 2 * sound[i * 2 + side] + sound[i * 2 - 2 + side]
    for (side in 0..1) for (i in 0 until frames) sums[side][i + 1] = sums[side][i] + bend(i, side).let { it * it }
    var last = -rate
    for (i in around + near until frames - around - near) for (side in 0..1) {
        val now = abs(bend(i, side))
        if (now < 0.03f || i - last < (if (times < 9) near else rate / 10)) continue
        fun usual(from: Int, to: Int) = sqrt((sums[side][to] - sums[side][from]) / (to - from))
        if (now < times * maxOf(usual(i - near - around, i - near), usual(i + near, i + near + around))) continue
        val ms = i * 1000.0 / rate
        last = i
        found += Finding(Finding.Kind.CLICK, ms, 1.0, "A sudden edge in the sound that neither song has here.", sure = false)
    }
    return found
}

/** One song never goes over 1, so only two at once are found here. */
private fun tooLoud(sound: FloatArray, rate: Int): List<Finding> {
    val block = rate * BLOCK_MS / 1000 * 2
    val over = List(sound.size / block) { part -> (part * block until (part + 1) * block).count { abs(sound[it]) > 1.01f } }
    val peaks = peaks(sound, rate)
    // Close together they are heard as one rough stretch.
    val runs = over.map { it > 2 }.runs().fold(mutableListOf<IntRange>()) { all, run ->
        if (all.isNotEmpty() && (run.first - all.last().last) * BLOCK_MS < 2000) all[all.lastIndex] = all.last().first..run.last else all += run
        all
    }
    return runs.map { run ->
        val most = run.maxOf { peaks[it] }
        Finding(
            Finding.Kind.TOO_LOUD, run.first * BLOCK_MS.toDouble(), run.count() * BLOCK_MS.toDouble(),
            "Both songs together go up to ${"%.1f".format(java.util.Locale.ROOT, decibels(most.toDouble()))} dB over what a phone can play.", sure = most > 1.12f,
        )
    }
}

private fun jumps(sound: FloatArray, rate: Int, least: Int = 9): List<Finding> {
    val step = rate / 20 * 2
    val levels = DoubleArray(sound.size / step) { rms(sound, it * step, (it + 1) * step).let { level -> level * level } }
    val window = 15 // steps, three quarters of a second
    fun level(from: Int) = decibels(sqrt((from until from + window).sumOf { levels[it] } / window))
    val found = mutableListOf<Pair<Int, Double>>()
    for (i in window..levels.size - window) {
        val (before, after) = level(i - window) to level(i)
        val change = after - before
        if (abs(change) < least || minOf(before, after) < -50) continue
        if (found.isNotEmpty() && i - found.last().first < window) { if (abs(change) > abs(found.last().second)) found[found.lastIndex] = i to change } else found += i to change
    }
    return found.map { (i, change) ->
        Finding(Finding.Kind.JUMP, i * 50.0, 50.0, "It gets ${abs(change).roundToInt()} dB ${if (change > 0) "louder" else "quieter"} at once, which neither song does here.", sure = false)
    }
}

private fun List<Boolean>.runs(): List<IntRange> {
    val found = mutableListOf<IntRange>()
    var from = -1
    for (i in 0..size) if (getOrElse(i) { false }) { if (from < 0) from = i } else if (from >= 0) { found += from until i; from = -1 }
    return found
}

/**
 * How many milliseconds the beat of [new] comes after that of [old], when both should have one every [beatMs]. Goes by
 * where in a beat each gets louder, not by where Luna thought the beats were. Null when that is not clear.
 */
internal fun apart(old: ShortArray, new: ShortArray, rate: Int, beatMs: Double): Double? {
    val group = (rate / 11025).coerceAtLeast(1)
    fun beat(sound: ShortArray): DoubleArray {
        val hits = hits(FloatArray(sound.size / 2 / group) { i -> (i * group * 2 until (i + 1) * group * 2).sumOf { sound[it].toInt() } / (65536f * group) }, rate / group)
        val (bass, rest) = hits
        val sum = DoubleArray(SLOTS)
        val count = IntArray(SLOTS)
        for (i in bass.indices) {
            val slot = (i * 1000 / hits.perSecond / beatMs * SLOTS).toInt().mod(SLOTS)
            sum[slot] += (2 * bass[i] + rest[i]).toDouble()
            count[slot]++
        }
        val folded = DoubleArray(SLOTS) { sum[it] / count[it].coerceAtLeast(1) }
        val usual = folded.average()
        val spread = sqrt(folded.sumOf { (it - usual) * (it - usual) } / SLOTS).coerceAtLeast(1e-9)
        return DoubleArray(SLOTS) { (folded[it] - usual) / spread }
    }
    val (a, b) = beat(old) to beat(new)
    val fit = DoubleArray(SLOTS) { lag -> (0 until SLOTS).sumOf { a[it] * b[(it + lag) % SLOTS] } / SLOTS }
    val best = fit.indices.maxBy { fit[it] }
    if (fit[best] < 0.6) return null
    // A curve through the best place and the ones beside it finds what lies between them.
    val (before, after) = fit[(best - 1).mod(SLOTS)] to fit[(best + 1) % SLOTS]
    val top = best + (before - after) / (2 * (before - 2 * fit[best] + after)).coerceAtMost(-1e-9)
    return (if (top > SLOTS / 2) top - SLOTS else top) * beatMs / SLOTS
}

private const val SLOTS = 32 // parts of a beat, about 16 ms each
