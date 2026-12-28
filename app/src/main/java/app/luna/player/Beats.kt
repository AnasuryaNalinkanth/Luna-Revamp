package app.luna.player

import kotlinx.serialization.Serializable
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sin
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
 * Finds the beat in about 20 to 60 seconds of mono sound, or null when there is too little of it.
 * Works on one stretch, not a whole song, because a mix only needs the end of one song and the start of the next.
 */
fun findBeats(sound: FloatArray, rate: Int): Beats? {
    val hits = hits(sound)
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
    val rough = generateSequence(60.0) { it * 1.005 }.takeWhile { it <= 200 }.maxBy { bpm ->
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
    val first = (best.second * toMs + WINDOW * 0.8 * 1000 / rate) % period
    return Beats(period, first, best.third / spread)
}

/** How suddenly the sound gets louder at each step, over all pitches, with slow swells taken out. */
private fun hits(sound: FloatArray): FloatArray {
    val steps = (sound.size - WINDOW) / HOP + 1
    if (steps < 2) return FloatArray(0)
    val shape = FloatArray(WINDOW) { (0.5 - 0.5 * cos(2 * PI * it / WINDOW)).toFloat() }
    val re = FloatArray(WINDOW)
    val im = FloatArray(WINDOW)
    var before = FloatArray(WINDOW / 2)
    var now = FloatArray(WINDOW / 2)
    val rise = FloatArray(steps)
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
        rise[step] = 2 * bass / BASS + rest / (now.size - BASS)
        before = now.also { now = before }
    }
    val around = 40
    val total = DoubleArray(steps + 1)
    for (i in rise.indices) total[i + 1] = total[i] + rise[i]
    return FloatArray(steps) {
        val from = (it - around).coerceAtLeast(0)
        val to = (it + around + 1).coerceAtMost(steps)
        (rise[it] - (total[to] - total[from]) / (to - from)).toFloat()
    }
}

/** In place, for sizes that are a power of two. */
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
            val c = cos(-2 * PI * k / size).toFloat()
            val s = sin(-2 * PI * k / size).toFloat()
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
