package app.luna.player

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlin.math.sqrt

internal const val STEADY = 0.8 // of 120 songs, the three with a weaker beat were mostly heard wrong, and the six without any had none

/** What Auto Mix does with two songs. Without a [mix], the new one starts from [startMs] when the old one gets to [endMs], [whole] or with a fade before that. */
class AutoPlan(val mix: CustomMix?, val whole: Boolean, val endMs: Double, val startMs: Double)

/**
 * The most that suits these two: a mix, or a fade where there is no beat to mix by, or both songs left whole. A song that
 * ends or starts softly was made to, and two voices at once are never better than one after the other.
 */
fun autoPlan(old: Wave, new: Wave, earliestMs: Double = 0.0): AutoPlan {
    val (starts, ends) = new.heard().first to old.heard().second
    autoMix(old, new, earliestMs)?.let { return AutoPlan(it, false, ends, starts) }
    fun Wave.soft(fromMs: Double) = loudness(fromMs, fromMs + SOFT_MS) < loudness(startMs, endMs) * 0.4
    val whole = old.soft(ends - SOFT_MS) || new.soft(starts) || old.sings(old.endMs - AROUND_MS * 2, old.endMs) && new.sings(starts, starts + AROUND_MS * 2)
    return AutoPlan(null, whole, if (whole) ends else old.endMs, starts)
}

private const val SOFT_MS = 5000.0

/**
 * What a DJ would do with these two. Close tempos play together for eight bars: the old song eases to the new tempo
 * and the bass changes over halfway, because two basslines at once turn to mud. With something to doubt it is four bars, and
 * with more, or tempos too far apart, they never play together: the old song echoes away and the new one starts on the
 * next bar. The same when both would be sung at once wherever the mix is. Null without a clear beat, where only a fade works.
 * The mix starts at [earliestMs] of the old song or later. When that leaves too little for a long one, a shorter may still fit.
 */
fun autoMix(old: Wave, new: Wave, earliestMs: Double = 0.0): CustomMix? {
    val (out, into) = old.beatsAt(old.endMs) to new.beatsAt(new.startMs)
    if (out.strength < STEADY || into.strength < STEADY) return null
    val doubts = doubts(old, new)
    if (doubts == 0) blend(old, new, earliestMs, 8)?.let { return it }
    if (doubts <= 1) blend(old, new, earliestMs, 4)?.let { return it }
    val cut = CustomMix(0.0, 0.0, out.periodMs, 1f, 2).with(CustomMix.Preset.ECHO)
    val outMs = out.onBar(old.endMs - cut.lengthMs - 2 * out.periodMs, 0, AROUND_MS, old.endMs - cut.lengthMs)
    val starts = into.onBar(new.startMs, 0, new.startMs, new.lengthMs.toDouble())
    return cut.copy(outMs = (old.phrases(outMs, cut.lengthMs / 2).filter { it.first >= earliestMs }.maxByOrNull { it.second } ?: return null).first, inMs = starts - cut.lengthMs / 2).fitted(old, new).takeIf { outMs + cut.lengthMs <= old.lengthMs }
}

/** How many things speak against playing these two at once. More than one is too many. */
private fun doubts(old: Wave, new: Wave): Int {
    val (out, into) = old.beatsAt(old.endMs) to new.beatsAt(new.startMs)
    val stretch = abs(stretchFor(out, into) - 1)
    if (stretch > MOST_STRETCH) return 9
    return listOf(out, into).count { it.strength < SURE_BEAT } + listOf(stretch > 0.06, (keysApart(old, new) ?: 0) >= 3).count { it }
}

/** Below this, the beat of 121 songs was right in six of ten places, and above it in more than eight. */
private const val SURE_BEAT = 1.6

/** Steps around the circle of fifths, up to 6. Null when a song has no key. */
private fun keysApart(old: Wave, new: Wave) = if (old.key == null || new.key == null) null else (old.key - new.key).mod(12).let { minOf(it, 12 - it) }

/** A bar where a song could take over from another, and how good a moment that is. [sung] is where the singing starts. */
internal class Entry(val ms: Double, val score: Double, val sung: Boolean)

/** The bars of the first half minute, up to 16. The best are where something changes, most of all where the singing starts. */
internal fun Wave.entries(): List<Entry> {
    val beats = beatsAt(startMs)
    val bar = beats.periodMs * 4
    val first = beats.firstMs + ceil((startMs - beats.firstMs) / bar) * bar
    val bars = (0..16).map { first + it * bar }.filter { it - startMs <= LATEST_ENTRY_MS && it + 4 * bar < endMs }
    val voice = voiceStart(bars, bar)
    return bars.map { Entry(it, lift(it, bar * 4) + if (it == voice) VOICE_STARTS else 0.0, it == voice) }
}

/** Which of these [bars] the singing starts on. Null when nobody sings yet, or somebody does right away. */
private fun Wave.voiceStart(bars: List<Double>, bar: Double): Double? {
    fun sung(at: Double) = sings(at, at + 2 * bar)
    val heard = bars.indexOfFirst(::sung)
    if (heard < 1) return null
    // Heard over two bars, it can seem to start a bar early.
    return bars.slice(heard..minOf(heard + 1, bars.lastIndex)).maxBy { voiceLevel(it, it + 2 * bar) - voiceLevel(it - 2 * bar, it) }
}

private const val VOICE_STARTS = 0.3
private const val LATEST_ENTRY_MS = 30_000

/** How much a mix may leave out of a quiet beginning or end, because that is part of the song too. */
private const val MOST_QUIET_MS = 10_000

/**
 * Music changes every eight bars or so, and a mix sounds meant when it changes with it. This starts the mix where the
 * old song changes, up to seven bars early, and has the new song take over halfway, on the best of its [entries]. Where the
 * singing starts it is a short mix, and if the old song is still sung there, that stops first. Null when two voices would
 * clash wherever it starts, or when it is too late for one.
 */
private fun blend(old: Wave, new: Wave, earliestMs: Double, bars: Int): CustomMix? {
    val entries = new.entries()
    val bar = new.beatsAt(new.startMs).periodMs * 4
    val singing = entries.find { it.sung }?.ms ?: if (new.sings(new.startMs, new.startMs + 2 * bar)) new.startMs else Double.MAX_VALUE
    val usual = new.loudness(new.startMs, new.endMs)
    fun leavesOutTooMuch(inMs: Double) = inMs > singing + bar || inMs - new.startMs > MOST_QUIET_MS && new.loudness(new.startMs, inMs) < usual / 2
    fun all(first: CustomMix, entries: List<Entry>) = old.phrases(first.outMs).filter { it.first >= earliestMs }.flatMap { (out, change) ->
        entries.mapNotNull { entry ->
            val mix = first.copy(outMs = out, inMs = entry.ms - first.lengthMs / 2).fitted(old, new)
            val moved = abs(entry.ms - entries[0].ms - first.lengthMs / 2) / bar
            val score = change + entry.score - moved * PER_BAR
            when {
                leavesOutTooMuch(mix.inMs) -> null
                !mix.voicesClash(old, new) -> mix to score
                entry.sung -> mix.with(CustomMix.Preset.ECHO) to score - PER_BAR
                else -> null
            }
        }
    }
    val short = CustomMix.first(old, new, 4) ?: return null
    val long = if (bars > 4) CustomMix.first(old, new, bars) else null
    val mix = (if (long == null) all(short, entries) else all(long, entries.filterNot { it.sung }) + all(short, entries).filter { (mix, _) -> entries.any { it.sung && abs(mix.inMs + mix.lengthMs / 2 - it.ms) < bar / 2 } })
        .maxByOrNull { it.second }?.first ?: return null
    if (mix.preset != CustomMix.Preset.BLEND) return mix
    // Without bass in the new song there is nothing to swap to, and taking the old song's away would leave a hole.
    val bass = level(new.bass, mix.inMs + mix.lengthMs / 2, mix.inMs + mix.lengthMs)
    return if (bass < level(new.bass, new.startMs, new.endMs) / 2) mix.with(CustomMix.Preset.FADE) else mix
}

/** Whether both songs are sung in the same half of this mix. */
private fun CustomMix.voicesClash(old: Wave, new: Wave) = listOf(0.0, lengthMs / 2).any {
    old.sings(outMs + it * speed, outMs + (it + lengthMs / 2) * speed) && new.sings(inMs + it, inMs + it + lengthMs / 2)
}

/** [ms] and up to seven bars earlier, each with how well the song changes [after] that. A quiet end is left out already, so then nothing more is. */
private fun Wave.phrases(ms: Double, after: Double = 0.0): List<Pair<Double, Double>> {
    val bar = beatsAt(ms).periodMs * 4
    val most = if (heard().second - endMs > MOST_QUIET_MS - 1000) 0 else 7
    return (0..most).map { ms - it * bar to it }.filter { it.second == 0 || it.first >= AROUND_MS }
        .map { (at, moved) -> at to abs(lift(at + after, bar * 4)) - moved * PER_BAR }
}

/** Where there is any sound at all. */
private fun Wave.heard(): Pair<Double, Double> {
    val sounds = bass.indices.filter { bass[it] > 1 || middle[it] > 1 || treble[it] > 1 }
    return (sounds.firstOrNull() ?: 0) * Wave.COLUMN_MS.toDouble() to ((sounds.lastOrNull() ?: bass.lastIndex) + 1) * Wave.COLUMN_MS.toDouble()
}

private fun Wave.loudness(fromMs: Double, toMs: Double) = listOf(bass, middle, treble).map { level(it, fromMs, toMs) }.average()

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
    val steps = keysApart(old, new) ?: 6
    val change = abs(old.loudness(old.endMs - 30_000, old.endMs) - new.loudness(new.startMs, new.startMs + 30_000))
    return 4 + (if (steps <= 1) KEYS_FIT else 0) + if (change < 0.1) 1 else 0
}

private const val KEYS_FIT = 2

/** Close in tempo and key, so there is no need to look further. */
internal const val GOOD_MATCH = 4 + KEYS_FIT

/** Average loudness from 0 to 1. Outside the song it is silent. */
private fun level(part: ByteArray, fromMs: Double, toMs: Double): Double =
    ((fromMs / Wave.COLUMN_MS).roundToInt() until (toMs / Wave.COLUMN_MS).roundToInt()).map { part.getOrElse(it) { 0 }.toInt() }.average() / 100

/**
 * Where the music starts and stops, leaving out silence and long fades: the first and last half second near normal
 * loudness. Of what is only quiet it leaves out no more than [MOST_QUIET_MS].
 */
internal fun loudPart(sound: Sound): Pair<Double, Double> {
    val step = sound.rate / 2
    val loud = (0 until sound.samples.size / step).map { part ->
        var sum = 0.0
        for (i in part * step until (part + 1) * step) sum += sound.samples[i] * sound.samples[i]
        sqrt(sum / step)
    }
    val usual = loud.sorted().getOrElse(loud.size / 2) { 0.0 }
    fun ends(least: Double) = loud.indexOfFirst { it >= least }.coerceAtLeast(0) to loud.indexOfLast { it >= least } + 1
    val (loudFrom, loudTo) = ends(usual * 0.3)
    val (from, to) = ends(usual * 0.01)
    val quiet = MOST_QUIET_MS / 500
    return sound.startMs + minOf(loudFrom, from + quiet) * 500.0 to sound.startMs + maxOf(loudTo, to - quiet) * 500.0
}
