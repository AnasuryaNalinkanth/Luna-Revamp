package app.luna.player

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.sqrt

internal const val STEADY = 1.5 // six songs scored 1.8 to 3.7 with a clear beat, and 1.2 without
private const val AUTO_STRETCH = 0.08 // DJs change the tempo by less than 5% in six of seven mixes, and by less than 10% in nearly all

/**
 * What a DJ would do with these two. Close tempos get eight bars together: the old song eases to the new tempo, and the
 * bass changes over halfway, because two basslines at once turn to mud. Tempos too far apart are never heard together:
 * the old song thins out for two bars and the new one starts on the next bar. Null without a clear beat, where only a fade works.
 */
fun autoMix(old: Wave, new: Wave): CustomMix? {
    val (out, into) = old.beatsAt(old.endMs) to new.beatsAt(new.startMs)
    if (out.strength < STEADY || into.strength < STEADY) return null
    if (stretchFor(out, into) in 1 - AUTO_STRETCH..1 + AUTO_STRETCH) return CustomMix.first(old, new)
    val cut = CustomMix(0.0, 0.0, out.periodMs, 1f, 2).with(CustomMix.Preset.SLAM)
    val bar = out.periodMs * 4
    val outMs = out.firstMs + floor((old.endMs - cut.lengthMs - out.firstMs) / bar) * bar
    val starts = into.firstMs + ceil((new.startMs - into.firstMs) / into.periodMs / 4) * into.periodMs * 4
    return cut.copy(outMs = outMs, inMs = starts - cut.lengthMs).takeIf { outMs >= AROUND_MS }
}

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
