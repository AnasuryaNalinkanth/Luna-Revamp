package app.luna.player

import kotlinx.serialization.Serializable
import kotlin.math.PI
import kotlin.math.abs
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
 * each half beat of a bar, counted from the first of [beats]. One stretch can't tell a drum on the beat from a hat between
 * two, or where a bar starts, so [settle] adds up what they all say.
 */
class Stretch(val beats: Beats, val all: DoubleArray, val bass: DoubleArray)

/**
 * Finds the beat in about 20 to 60 seconds of mono sound, or null when there is too little of it.
 * Works on one stretch, not a whole song, because few songs keep exactly the same tempo throughout.
 */
fun findBeats(sound: FloatArray, rate: Int): Stretch? = findBeats(hits(sound), rate)

/** The same from [hits]. With [near], only looks for tempos close to that one. */
internal fun findBeats(sudden: Pair<FloatArray, FloatArray>, rate: Int, near: Double? = null): Stretch? {
    val (bass, rest) = sudden
    // The bass counts double, because the kick drum most often marks the beat.
    val hits = FloatArray(bass.size) { 2 * bass[it] + rest[it] }
    val perSecond = rate.toDouble() / HOP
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
    fun halves(of: FloatArray) = DoubleArray(HALVES) { half ->
        generateSequence(best.second + half * best.first / 2) { it + HALVES * best.first / 2 }.takeWhile { it < of.size - 1 }
            .map { of[it.toInt()] * (1 - it % 1) + of[it.toInt() + 1] * (it % 1) }.average() / usual
    }
    return Stretch(Beats(period, first, best.third / spread), halves(even), halves(bass))
}

private const val HALVES = 8 // half beats in a bar
private const val ENOUGH = 4 // stretches, so at least two that share no sound

/**
 * Makes the stretches of one song, [stepMs] apart, agree on where the beat and the bar fall. Each was heard on its own,
 * and beats that only seemed to be there don't carry on from one stretch into the next. So where [ENOUGH] in a row fit
 * one another, the beat is real, even if it is soft. In a song with such a beat one stretch less will do, if it is a
 * strong one, because a band loses the beat for a moment at a break. The rest get a strength of 0.
 */
fun settle(heard: List<Stretch>, stepMs: Double): List<Beats> {
    val firsts = heard.mapIndexed { i, it -> i * stepMs + it.beats.firstMs }
    // Half beats from the first beat of one stretch to that of the next. A band's tempo drifts, so this goes by the
    // middle of what both heard. Counted from their first beats, they would seem to disagree.
    val apart = (0 until heard.lastIndex).map { i ->
        val ms = (i + 0.5) * stepMs + Wave.STRETCH_MS / 2
        2 * ((ms - firsts[i]) / heard[i].beats.periodMs - (ms - firsts[i + 1]) / heard[i + 1].beats.periodMs)
    }
    fun off(i: Int) = if (abs(heard[i].beats.periodMs / heard[i + 1].beats.periodMs - 1) < 0.01) abs(apart[i] - apart[i].roundToInt()) else 1.0

    val settled = heard.mapIndexed { i, it -> it.beats.copy(firstMs = firsts[i], strength = 0.0) }.toMutableList()
    val short = mutableMapOf<Int, Beats>()
    var from = 0
    while (from < heard.size) {
        val at = mutableListOf(0) // how many half beats each stretch starts after the first one
        while (from + at.size < heard.size && off(from + at.size - 1) < 0.16) at += at.last() + apart[from + at.size - 1].roundToInt()
        val run = from until from + at.size
        from = run.last + 1
        fun together(of: (Stretch) -> DoubleArray) = DoubleArray(HALVES) { half -> run.sumOf { of(heard[it])[(half - at[it - run.first]).mod(HALVES)] } / run.count() }
        val all = together { it.all }
        val (on, off) = listOf(0, 1).map { half -> (half until HALVES step 2).map { all[it] }.average() }
        val strength = maxOf(on, off)
        // A beat no stronger than what falls between two could be either, and half a beat out sounds worse than a plain fade.
        if (abs(on - off) <= 0.2) continue
        val enough = run.count() >= ENOUGH
        if (!enough && (run.count() < ENOUGH - 1 || strength < 1 || (run.first until run.last).any { off(it) > 0.08 })) continue
        // Most music has its kick drum on the first beat of a bar and a snare, without bass, on the second.
        val bass = together { it.bass }
        val bar = ((if (on >= off) 0 else 1) until HALVES step 2).maxBy { bass[it] }
        for (i in run) {
            val period = heard[i].beats.periodMs
            val beats = Beats(period, firsts[i] + (bar - at[i - run.first]).mod(HALVES) * period / 2, strength)
            if (enough) settled[i] = beats else short[i] = beats
        }
    }
    if (settled.any { it.strength > 0 }) short.forEach { (i, beats) -> settled[i] = beats }
    return settled
}

/** How suddenly the bass and the rest get louder at each step, with slow swells taken out. */
internal fun hits(sound: FloatArray): Pair<FloatArray, FloatArray> {
    val steps = (sound.size - WINDOW) / HOP + 1
    if (steps < 2) return FloatArray(0) to FloatArray(0)
    val shape = FloatArray(WINDOW) { (0.5 - 0.5 * cos(2 * PI * it / WINDOW)).toFloat() }
    val re = FloatArray(WINDOW)
    val im = FloatArray(WINDOW)
    var before = FloatArray(WINDOW / 2)
    var now = FloatArray(WINDOW / 2)
    val low = FloatArray(steps)
    val high = FloatArray(steps)
    for (step in 0 until steps) {
        for (i in 0 until WINDOW) {
            re[i] = sound[step * HOP + i] * shape[i]
            im[i] = 0f
        }
        fft(re, im)
        var bass = 0f
        var rest = 0f
        for (i in now.indices) {
            now[i] = ln(1 + 10 * sqrt(re[i] * re[i] + im[i] * im[i]))
            if (step == 0) continue
            val more = (now[i] - before[i]).coerceAtLeast(0f)
            if (i < BASS) bass += more else rest += more
        }
        // Averaged apart, because a hi-hat touches far more pitches than the kick drum that marks the beat.
        low[step] = bass / BASS
        high[step] = rest / (now.size - BASS)
        before = now.also { now = before }
    }
    return sudden(low) to sudden(high)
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
private fun fft(re: FloatArray, im: FloatArray) {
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
