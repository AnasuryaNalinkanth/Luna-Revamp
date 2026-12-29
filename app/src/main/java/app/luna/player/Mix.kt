package app.luna.player

import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

internal const val STEADY = 0.8 // of 120 songs, the three with a weaker beat were mostly heard wrong, and the six without any had none

/**
 * What a DJ would do with these two. Close tempos play together for eight bars: the old song eases to the new tempo
 * and the bass changes over halfway, because two basslines at once turn to mud. Tempos too far apart never play
 * together: the old song echoes away and the new one starts on the next bar. Null without a clear beat, where only a fade works.
 * Where both songs would be sung at once it looks for other bars, and if there are none, it cuts as well.
 * The mix starts at [earliestMs] of the old song or later. When that leaves too little for eight bars, a cut may still fit.
 */
fun autoMix(old: Wave, new: Wave, earliestMs: Double = 0.0): CustomMix? {
    val (out, into) = old.beatsAt(old.endMs) to new.beatsAt(new.startMs)
    if (out.strength < STEADY || into.strength < STEADY) return null
    if (abs(stretchFor(out, into) - 1) <= MOST_STRETCH) (CustomMix.first(old, new) ?: return null).onPhrases(old, new, earliestMs)?.let { return it }
    val cut = CustomMix(0.0, 0.0, out.periodMs, 1f, 2).with(CustomMix.Preset.ECHO)
    val outMs = out.onBar(old.endMs - cut.lengthMs - 2 * out.periodMs, 0, AROUND_MS, old.endMs - cut.lengthMs)
    val starts = into.onBar(new.startMs, 0, new.startMs, new.lengthMs.toDouble())
    return cut.copy(outMs = (old.phrases(outMs, cut.lengthMs / 2).filter { it.first >= earliestMs }.maxByOrNull { it.second } ?: return null).first, inMs = starts - cut.lengthMs / 2).fitted(old, new).takeIf { outMs + cut.lengthMs <= old.lengthMs }
}

/**
 * Music changes every eight bars or so, and a mix sounds meant when it changes with it. This starts the mix where the
 * old song changes, up to seven bars early, and has the new song get louder where the bass changes over. Null when two
 * voices would clash wherever it starts, or when it is too late for one.
 */
private fun CustomMix.onPhrases(old: Wave, new: Wave, earliestMs: Double): CustomMix? {
    val half = lengthMs / 2
    val bar = new.beatsAt(inMs).periodMs * 4
    val outs = old.phrases(outMs).filter { it.first >= earliestMs }
    val ins = (-bars / 2..bars / 2).map { inMs + it * bar to new.lift(inMs + it * bar + half, bar * 4) - abs(it) * PER_BAR }
    val mix = outs.flatMap { out -> ins.map { copy(outMs = out.first, inMs = it.first).fitted(old, new) to out.second + it.second } }
        .filterNot { (mix, _) -> mix.voicesClash(old, new) }.maxByOrNull { it.second }?.first ?: return null
    // Without bass in the new song there is nothing to swap to, and taking the old song's away would leave a hole.
    val usual = level(new.bass, new.startMs, new.endMs)
    val bass = level(new.bass, mix.inMs + mix.lengthMs / 2, mix.inMs + mix.lengthMs)
    return if (bass < usual / 2) mix.with(CustomMix.Preset.FADE) else mix
}

/** Whether both songs are sung in the same half of this mix. */
private fun CustomMix.voicesClash(old: Wave, new: Wave) = listOf(0.0, lengthMs / 2).any {
    old.sings(outMs + it * speed, outMs + (it + lengthMs / 2) * speed) && new.sings(inMs + it, inMs + it + lengthMs / 2)
}

/** [ms] and up to seven bars earlier, each with how well the song changes [after] that. */
private fun Wave.phrases(ms: Double, after: Double = 0.0): List<Pair<Double, Double>> {
    val bar = beatsAt(ms).periodMs * 4
    return (0..7).map { ms - it * bar to it }.filter { it.second == 0 || it.first >= AROUND_MS }
        .map { (at, moved) -> at to abs(lift(at + after, bar * 4)) - moved * PER_BAR }
}

/** How much louder a change has to be to be worth moving a bar for. */
private const val PER_BAR = 0.01

/** How much louder the song is just after [ms] than just before it, from -1 to 1. Starting and ending do not count as changes. */
private fun Wave.lift(ms: Double, span: Double): Double {
    val (from, to) = maxOf(ms - span, startMs) to minOf(ms + span, endMs)
    if (ms - from < span / 4 || to - ms < span / 4) return 0.0
    return listOf(bass, middle, treble).map { level(it, ms, to) - level(it, from, ms) }.average()
}

/**
 * How well [new] would follow [old], by what DJs look at, in their order: a tempo to play both at, then keys that go
 * together, then about the same energy. 0 when they can't play together at all. [new] may be only the start of a song.
 */
internal fun match(old: Wave, new: Wave): Int {
    val (out, into) = old.beatsAt(old.endMs) to new.beatsAt(new.startMs)
    if (out.strength < STEADY || into.strength < STEADY || abs(stretchFor(out, into) - 1) > MOST_STRETCH) return 0
    val steps = if (old.key == null || new.key == null) 6 else (old.key - new.key).mod(12).let { minOf(it, 12 - it) }
    fun energy(wave: Wave, fromMs: Double) = listOf(wave.bass, wave.middle, wave.treble).map { level(it, fromMs, fromMs + 30_000) }.average()
    val change = abs(energy(old, old.endMs - 30_000) - energy(new, new.startMs))
    return 4 + (if (steps <= 1) KEYS_FIT else 0) + if (change < 0.1) 1 else 0
}

private const val KEYS_FIT = 2

/** Close in tempo and key, so there is no need to look further. */
internal const val GOOD_MATCH = 4 + KEYS_FIT

/** Average loudness from 0 to 1. Outside the song it is silent. */
private fun level(part: ByteArray, fromMs: Double, toMs: Double): Double =
    ((fromMs / Wave.COLUMN_MS).roundToInt() until (toMs / Wave.COLUMN_MS).roundToInt()).map { part.getOrElse(it) { 0 }.toInt() }.average() / 100

/** Where the music starts and stops, leaving out silence and long fades: the first and last half second near normal loudness. */
internal fun loudPart(sound: Sound): Pair<Double, Double> {
    val step = sound.rate / 2
    val loud = (0 until sound.samples.size / step).map { part ->
        var sum = 0.0
        for (i in part * step until (part + 1) * step) sum += sound.samples[i] * sound.samples[i]
        sqrt(sum / step)
    }
    val enough = loud.sorted().getOrElse(loud.size / 2) { 0.0 } * 0.3
    val first = loud.indexOfFirst { it >= enough }.coerceAtLeast(0)
    return sound.startMs + first * 500.0 to sound.startMs + (loud.indexOfLast { it >= enough } + 1) * 500.0
}
