package app.luna.player

import kotlinx.serialization.Serializable
import java.util.stream.IntStream
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** A steady beat: one every [periodMs], starting [firstMs] into the sound. [strength] is how far the beats stand out, 0 is not at all. */
@Serializable
data class Beats(val periodMs: Double, val firstMs: Double, val strength: Double) {
    val bpm get() = 60_000 / periodMs
}

private const val WINDOW = 1024
private const val HOP = 128
private const val BASS = 14 // about 150 Hz at a rate of 11025

/**
 * What one stretch of a song says about its beat. [all] and [bass] are how suddenly the sound and its bass get louder on
 * each sixth of a beat through a bar, counted from the first of [beats]. One stretch can't tell a drum on the beat from a
 * hat between two, or where a bar starts, so [settle] adds up what they all say.
 */
class Stretch(val beats: Beats, val all: DoubleArray, val bass: DoubleArray)

/**
 * Finds the beat in about 20 to 60 seconds of mono sound, or null when there is too little of it.
 * Works on one stretch, not a whole song, because few songs keep exactly the same tempo throughout.
 */
fun findBeats(sound: FloatArray, rate: Int): Stretch? = findBeats(hits(sound, rate))

/** The same from [hits]. With [near], only looks for tempos close to that one. */
internal fun findBeats(sudden: Hits, near: Double? = null): Stretch? {
    val (bass, rest, rate) = sudden
    val hits = sudden.all
    val perSecond = sudden.perSecond
    if (hits.size < perSecond * 15) return null
    val spread = sqrt(hits.sumOf { it.toDouble() * it } / hits.size)
    if (spread < 1e-6) return null

    // How well the sound matches itself one beat later, also checking two and four beats later.
    fun echo(lag: Double): Double {
        val whole = lag.toInt()
        val part = lag - whole
        if (whole + 1 >= hits.size) return 0.0
        var sum = 0.0
        for (i in 0 until hits.size - whole - 1) sum += hits[i] * (hits[i + whole] * (1 - part) + hits[i + whole + 1] * part)
        return sum / (hits.size - whole - 1)
    }
    // Half and double speed also match, so tempos near 120 are preferred.
    val rough = generateSequence(near?.times(0.97) ?: 60.0) { it * 1.005 }.takeWhile { it <= (near?.times(1.03) ?: 200.0) }.maxBy { bpm ->
        val lag = 60 / bpm * perSecond
        val octaves = ln(bpm / 120) / ln(2.0)
        (echo(lag) + echo(lag * 2) / 2 + echo(lag * 4) / 4) * exp(-octaves * octaves / 2)
    }

    // A grid over the whole stretch pins the tempo down: a tiny error would drift off the beat by the end.
    var best = Triple(0.0, 0.0, Double.NEGATIVE_INFINITY)
    var bpm = rough * 0.985
    while (bpm <= rough * 1.015) {
        val period = 60 / bpm * perSecond
        var phase = 0.0
        while (phase < period) {
            var sum = 0.0
            var count = 0
            var at = phase
            while (at < hits.size - 1) {
                val i = at.toInt()
                sum += hits[i] * (1 - (at - i)) + hits[i + 1] * (at - i)
                count++
                at += period
            }
            if (sum / count > best.third) best = Triple(period, phase, sum / count)
            phase += 1.0
        }
        bpm += 0.05
    }
    // A hit stands out most once it is well inside the window. The 0.8 was measured with BeatsTest.
    val toMs = 1000 / perSecond
    val period = best.first * toMs
    val first = best.second * toMs + WINDOW * 0.8 * 1000 / rate
    // Which half beat is the real one goes by all sounds alike, since a bassline often plays between the beats.
    val even = FloatArray(bass.size) { bass[it] + rest[it] }
    val usual = sqrt(even.sumOf { it.toDouble() * it } / even.size)
    fun steps(of: FloatArray) = DoubleArray(STEPS) { step ->
        generateSequence(best.second + step * best.first / BEAT) { it + STEPS * best.first / BEAT }.takeWhile { it < of.size - 1 }
            .map { of[it.toInt()] * (1 - it % 1) + of[it.toInt() + 1] * (it % 1) }.average() / usual
    }
    return Stretch(Beats(period, first, best.third / spread), steps(even), steps(bass))
}

private const val BEAT = 6 // steps in a beat, so that there is one on every half and every third of it
private const val HALF = BEAT / 2
private const val THIRD = BEAT / 3
internal const val STEPS = 4 * BEAT // in a bar
private const val ENOUGH = 4 // stretches, so at least two that share no sound

/**
 * Makes the stretches of one song, [stepMs] apart, agree on where the beat and the bar fall. Each was heard on its own,
 * and beats that only seemed to be there don't carry on from one stretch into the next. So where [ENOUGH] in a row fit
 * one another, the beat is real, even if it is soft. In a song with such a beat one stretch less will do, if it is a
 * strong one, because a band loses the beat for a moment at a break. The rest get a strength of 0.
 *
 * [barStarts] says how likely a bar starts at each moment of a stretch, see [Hearing.barStarts]. It picks the first beat
 * of the bar, and which drum is the beat when they divide it in three, see [third]. Where exactly the beats are stays up
 * to the drums, which are more exact.
 */
fun settle(heard: List<Stretch>, stepMs: Double, barStarts: (Int) -> FloatArray? = { null }): List<Beats> {
    val firsts = heard.mapIndexed { i, it -> i * stepMs + it.beats.firstMs }
    // Half beats from the first beat of one stretch to that of the next. A band's tempo drifts, so this goes by the
    // middle of what both heard. Counted from their first beats, they would seem to disagree.
    val apart = (0 until heard.lastIndex).map { i ->
        val ms = (i + 0.5) * stepMs + Wave.STRETCH_MS / 2
        2 * ((ms - firsts[i]) / heard[i].beats.periodMs - (ms - firsts[i + 1]) / heard[i + 1].beats.periodMs)
    }
    fun off(i: Int) = if (abs(heard[i].beats.periodMs / heard[i + 1].beats.periodMs - 1) < 0.03) abs(apart[i] - apart[i].roundToInt()) else 1.0

    val settled = heard.mapIndexed { i, it -> it.beats.copy(firstMs = firsts[i], strength = 0.0) }.toMutableList()
    val short = mutableMapOf<Int, Beats>()
    var from = 0
    while (from < heard.size) {
        val at = mutableListOf(0) // how many half beats each stretch starts after the first one
        while (from + at.size < heard.size && off(from + at.size - 1) < 0.16) at += at.last() + apart[from + at.size - 1].roundToInt()
        val run = from until from + at.size
        from = run.last + 1
        fun together(of: (Stretch) -> DoubleArray) = DoubleArray(STEPS) { step -> run.sumOf { of(heard[it])[(step - HALF * at[it - run.first]).mod(STEPS)] } / run.count() }
        val all = together { it.all }
        val (on, off) = listOf(0, HALF).map { all.onBeats(it).average() }
        val strength = maxOf(on, off)
        // A beat no stronger than what falls between two could be either, and half a beat out sounds worse than a plain fade.
        if (abs(on - off) <= 0.2) continue
        val enough = run.count() >= ENOUGH
        if (!enough && (run.count() < ENOUGH - 1 || strength < 1 || (run.first until run.last).any { off(it) > 0.08 })) continue
        val asked = run.filter { (it - run.first) % ((run.count() + ASKED - 1) / ASKED) == 0 }.mapNotNull { i -> barStarts(i)?.let { i to it } }
        // Without that, most music has its kick drum on the first beat of a bar and a snare, without bass, on the second.
        val bass = together { it.bass }
        val first = if (asked.isEmpty()) bass else DoubleArray(STEPS) { step ->
            asked.sumOf { (i, starts) -> heard[i].beats.at((step - HALF * at[i - run.first]).mod(STEPS), starts) } / asked.size
        }
        val loudest = if (on >= off) 0 else HALF
        val beat = loudest + (third(all, bass, first.takeIf { asked.isNotEmpty() }, loudest) ?: continue)
        val bar = (0 until 4).map { (beat + it * BEAT).mod(STEPS) }.maxBy { first[it] }
        for (i in run) {
            val period = heard[i].beats.periodMs
            val beats = Beats(period, firsts[i] + (bar - HALF * at[i - run.first]).mod(STEPS) * period / BEAT, strength)
            if (enough) settled[i] = beats else short[i] = beats
        }
    }
    if (settled.any { it.strength > 0 }) short.forEach { (i, beats) -> settled[i] = beats }
    return settled
}

private const val ASKED = 4 // stretches at most, evenly spread. More of them didn't find more bars

/** One of these for each beat of a bar, when the first is [from]. */
private fun DoubleArray.onBeats(from: Int) = (0 until 4).map { this[(from + it * BEAT).mod(STEPS)] }

/**
 * How many steps after the [loudest] drum the beat really is. Rolling drums divide a beat in three, and often hit just
 * before it as loudly as on it, so that hit can seem to be the beat. Straight drums don't, and always get 0. Null when it
 * could be either: a third of a beat out sounds worse than a plain fade.
 */
private fun third(all: DoubleArray, bass: DoubleArray, starts: DoubleArray?, loudest: Int): Int? {
    val drums = (0 until BEAT).map { all.onBeats(loudest + it).average() }
    val (after, before) = drums[THIRD] to drums[2 * THIRD]
    // A straight drum a quarter from the beat falls between two steps, so it sounds as much on the wrong one.
    val between = listOf(1, HALF, BEAT - 1).maxOf { drums[it] }.coerceAtLeast(0.0)
    val played = listOf(0, THIRD, -THIRD).filter { drums[it.mod(BEAT)] - between >= drums[0] * THREES }
    if (played.size < 2) return 0
    fun clearest(margin: Double, score: (Int) -> Double): Int? {
        val (best, next) = played.map { it to score(it) }.sortedByDescending { it.second }
        return best.first.takeIf { best.second - next.second >= margin }
    }
    return starts?.let { clearest(SURE) { third -> it.onBeats(loudest + third).max() } }
        // On the beat a kick drum, all bass, and a snare, with little, take turns. What leads up to it is the same drum each time.
        ?: clearest(BACKBEAT) { third ->
            fun turns(loud: List<Double>) = (loud[0] - loud[1] + loud[2] - loud[3]) / 2
            val low = turns(bass.onBeats(loudest + third))
            val high = turns(all.onBeats(loudest + third)) - low
            if (low * high < 0) minOf(abs(low), abs(high)) else 0.0
        }
        // With only two of the three played, the short gap leads up to the beat. This way round it already does.
        ?: 0.takeIf { after < before / 2 }
}

private const val THREES = 0.3 // of the beat's own loudness
private const val SURE = 3.0 // in log odds
private const val BACKBEAT = 0.15

/** How likely bars start on this [step] of them, going by the best moment within 60 ms of each. */
private fun Beats.at(step: Int, starts: FloatArray): Double =
    generateSequence(firstMs + step * periodMs / BEAT) { it + STEPS * periodMs / BEAT }.map { ((it - HEARD_LATE_MS) / Hearing.BAR_FRAME_MS).roundToInt() }
        .takeWhile { it < starts.size }.map { at -> (at - 3..at + 3).maxOf { starts.getOrElse(it) { Float.NaN } }.toDouble() }.filterNot { it.isNaN() }.average()

private const val HEARD_LATE_MS = 20 // how much later than the model [findBeats] puts a beat

/**
 * The beat every [Wave.SPOT_MS] through a song of [lengthMs], from what [settle] made of its stretches. A band's tempo
 * moves within a stretch, and counting on from there a tiny error adds up with every beat. So this walks away from the
 * middle of each trusted stretch, and at every spot moves the beat to where the drums around it are.
 */
internal fun follow(hits: Hits, settled: List<Beats>, stepMs: Double, lengthMs: Double): List<Beats> {
    fun middle(stretch: Int) = stretch * stepMs + Wave.STRETCH_MS / 2
    val spots = (0..(lengthMs / Wave.SPOT_MS).toInt()).toList()
    val trusted = settled.indices.filter { settled[it].strength >= STEADY }
    val nearest = spots.map { spot -> trusted.minByOrNull { abs(middle(it) - spot * Wave.SPOT_MS) }?.takeIf { abs(middle(it) - spot * Wave.SPOT_MS) <= REACH_MS } }
    val beats = spots.map { spot -> settled[((spot * Wave.SPOT_MS - Wave.STRETCH_MS / 2) / stepMs).roundToInt().coerceIn(settled.indices)] }.toMutableList()
    for (stretch in trusted) for (way in listOf(1, -1)) {
        var last = settled[stretch]
        val from = middle(stretch) / Wave.SPOT_MS
        for (spot in if (way == 1) ceil(from).toInt()..spots.lastIndex else ceil(from).toInt() - 1 downTo 0) {
            if (nearest[spot] != stretch) break
            last = hits.lockedOn(last, spot * Wave.SPOT_MS)
            beats[spot] = last
        }
    }
    return beats
}

/** How far a beat carries on into parts where it isn't clear, such as a quiet intro. */
private const val REACH_MS = 45_000.0
private const val AROUND_SPOT_MS = 8000.0

/** These beats, moved a little to where the sound around [ms] has them. */
private fun Hits.lockedOn(beats: Beats, ms: Double): Beats {
    val late = WINDOW * 0.8 * 1000 / rate // as in findBeats
    val number = ((ms - beats.firstMs) / beats.periodMs).roundToInt()
    val near = (beats.firstMs + number * beats.periodMs - late) * perSecond / 1000
    val usual = beats.periodMs * perSecond / 1000
    val each = (AROUND_SPOT_MS / beats.periodMs).toInt()
    var best = Triple(0.0, near, usual)
    for (step in -12..12) {
        val period = usual * (1 + step * 0.0007)
        var move = -usual / 8
        while (move <= usual / 8) {
            var sum = 0.0
            for (beat in -each..each) {
                val at = near + move + beat * period
                val i = at.toInt()
                if (at >= 0 && i < all.size - 1) sum += all[i] * (1 - (at - i)) + all[i + 1] * (at - i)
            }
            // Without clear drums here, staying put is the best guess.
            val moved = move / (usual / 8)
            val score = sum * (1 - 0.3 * moved * moved)
            if (score > best.first) best = Triple(score, near + move, period)
            move += 0.5
        }
    }
    val period = best.third * 1000 / perSecond
    val at = best.second * 1000 / perSecond + late
    return Beats(period, at - number * period, beats.strength)
}

/** How suddenly the [bass] and the [rest] get louder every [HOP] samples, with slow swells taken out. */
internal data class Hits(val bass: FloatArray, val rest: FloatArray, val rate: Int) {
    val perSecond get() = rate.toDouble() / HOP

    /** The bass counts double, because the kick drum most often marks the beat. */
    val all by lazy { FloatArray(bass.size) { 2 * bass[it] + rest[it] } }

    fun part(from: Int, to: Int) = Hits(bass.copyOfRange(from, to), rest.copyOfRange(from, to), rate)
}

internal fun hits(sound: FloatArray, rate: Int): Hits {
    val steps = ((sound.size - WINDOW) / HOP + 1).coerceAtLeast(0)
    val shape = FloatArray(WINDOW) { (0.5 - 0.5 * cos(2 * PI * it / WINDOW)).toFloat() }
    val low = FloatArray(steps)
    val high = FloatArray(steps)
    val each = 1000
    IntStream.range(0, (steps + each - 1) / each).parallel().forEach { part ->
        val re = FloatArray(WINDOW)
        val im = FloatArray(WINDOW)
        var before = FloatArray(WINDOW / 2)
        var now = FloatArray(WINDOW / 2)
        val from = part * each
        for (step in (from - 1).coerceAtLeast(0) until minOf(from + each, steps)) {
            for (i in 0 until WINDOW) {
                re[i] = sound[step * HOP + i] * shape[i]
                im[i] = 0f
            }
            fft(re, im)
            var bass = 0f
            var rest = 0f
            for (i in now.indices) {
                now[i] = ln(1 + 10 * sqrt(re[i] * re[i] + im[i] * im[i]))
                val more = (now[i] - before[i]).coerceAtLeast(0f)
                if (i < BASS) bass += more else rest += more
            }
            // Averaged apart, because a hi-hat touches far more pitches than the kick drum that marks the beat.
            if (step >= from && step > 0) {
                low[step] = bass / BASS
                high[step] = rest / (now.size - BASS)
            }
            before = now.also { now = before }
        }
    }
    return Hits(sudden(low), sudden(high), rate)
}

private fun sudden(rise: FloatArray): FloatArray {
    val steps = rise.size
    val around = 40
    val total = DoubleArray(steps + 1)
    for (i in rise.indices) total[i + 1] = total[i] + rise[i]
    return FloatArray(steps) {
        val from = (it - around).coerceAtLeast(0)
        val to = (it + around + 1).coerceAtMost(steps)
        (rise[it] - (total[to] - total[from]) / (to - from)).toFloat()
    }
}

private const val NOTES = 8192 // samples, enough to tell low notes apart
private val MAJOR = doubleArrayOf(.748, .060, .488, .082, .670, .460, .096, .715, .104, .366, .057, .400) // Temperley's key profiles
private val MINOR = doubleArrayOf(.712, .084, .474, .618, .049, .460, .105, .747, .404, .067, .133, .330)

/**
 * The key as DJs number it, from 0 to 11 around the circle of fifths. A major key and the minor one with the same notes
 * share a number, and songs a step apart or less go together. Null when there are no notes to hear.
 */
fun findKey(sound: FloatArray, rate: Int): Int? {
    val shape = FloatArray(NOTES) { (0.5 - 0.5 * cos(2 * PI * it / NOTES)).toFloat() }
    val bins = 60 * NOTES / rate..1000 * NOTES / rate
    val notes = DoubleArray(12)
    for (at in 0..sound.size - NOTES step NOTES) {
        val re = FloatArray(NOTES) { sound[at + it] * shape[it] }
        val im = FloatArray(NOTES)
        fft(re, im)
        val loud = DoubleArray(bins.last + 2) { sqrt((re[it] * re[it] + im[it] * im[it]).toDouble()) }
        val peaks = bins.filter { loud[it] > loud[it - 1] && loud[it] >= loud[it + 1] }
        val all = peaks.sumOf { loud[it] }
        if (all < 1e-3) continue
        for (bin in peaks) {
            val note = 69 + 12 * ln(bin.toDouble() * rate / NOTES / 440) / ln(2.0)
            // Between two notes it says little about either.
            notes[note.roundToInt() % 12] += loud[bin] / all * (1 - 2 * abs(note - note.roundToInt()))
        }
    }
    if (notes.sum() == 0.0) return null
    fun fit(key: DoubleArray, root: Int): Double {
        val (a, b) = notes.average() to key.average()
        return (0 until 12).sumOf { (notes[(it + root) % 12] - a) * (key[it] - b) } / sqrt(key.sumOf { (it - b) * (it - b) })
    }
    val (root, _) = (0 until 12).flatMap { listOf(it to fit(MAJOR, it), (it + 3) % 12 to fit(MINOR, it)) }.maxBy { it.second }
    return root * 7 % 12
}

private const val TURN = 8192
private val COS = FloatArray(TURN) { cos(2 * PI * it / TURN).toFloat() }

/** In place, for sizes that are a power of two, up to [TURN]. */
internal fun fft(re: FloatArray, im: FloatArray) {
    val n = re.size
    var j = 0
    for (i in 1 until n) {
        var bit = n shr 1
        while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
        j = j or bit
        if (i < j) {
            re[i] = re[j].also { re[j] = re[i] }
            im[i] = im[j].also { im[j] = im[i] }
        }
    }
    var size = 2
    while (size <= n) {
        val half = size / 2
        for (k in 0 until half) {
            val c = COS[k * (TURN / size)]
            val s = -COS[(k * (TURN / size) + TURN * 3 / 4) % TURN]
            var i = k
            while (i < n) {
                val r = re[i + half] * c - im[i + half] * s
                val m = re[i + half] * s + im[i + half] * c
                re[i + half] = re[i] - r
                im[i + half] = im[i] - m
                re[i] += r
                im[i] += m
                i += size
            }
        }
        size *= 2
    }
}
