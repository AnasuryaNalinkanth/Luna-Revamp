package app.luna.player

import kotlinx.serialization.Serializable
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * A mix made in the editor. It starts at [outMs] of the old song and [inMs] of the new one, and lasts [bars] of four
 * beats. The old song plays at [speed] so that both have a beat every [beatMs]. Playing it needs no analysis.
 */
@Serializable
data class CustomMix(
    val outMs: Double, val inMs: Double, val beatMs: Double, val speed: Float, val bars: Int = 8,
    val volume: Volume = Volume.FADE, val eq: Eq = Eq.NONE, val filter: Filter = Filter.NONE,
) {
    val lengthMs get() = bars * 4 * beatMs

    /** Before the mix, the old song goes to its new [speed] a beat at a time, so the change is not heard as a jump. */
    val rampSpeeds: List<Float> get() {
        if (abs(speed - 1) < 0.003f) return emptyList()
        val steps = ((outMs - AROUND_MS) / (beatMs * speed)).toInt().coerceIn(0, RAMP_BEATS)
        return List(steps) { 1 + (speed - 1) * (it + 0.5f) / steps }
    }

    /** Where in the old song the clip starts. */
    val startsMs get() = outMs - rampSpeeds.size * beatMs * speed - AROUND_MS

    /** How far into the clip the mix starts. */
    val leadMs get() = AROUND_MS + rampSpeeds.sumOf { beatMs * speed / it }

    /** How loud each song is, from 0 to 1, for progress through the mix from 0 to 1. */
    enum class Volume(val title: String, val old: (Float) -> Float, val new: (Float) -> Float) {
        FADE("Fade", ::fadeOut, ::fadeIn),
        OVERLAP("Both full", { 1f }, { 1f }),
        MEET("Meet in the middle", { fadeOut(it * 2 - 1) }, { fadeIn(it * 2) }),
        CUT_IN("Start at full", ::fadeOut, { 1f }),
        FADE_IN("Fade in, then cut", { 1f }, ::fadeIn),
        SWITCH("Switch halfway", { 1 - step(it, 0.5f) }, { step(it, 0.5f) }),
        DROP("Drop at the end", { 1f }, { 0f }),
    }

    /** How much of each song's bass and treble is taken away, from 0 to 1. */
    enum class Eq(
        val title: String, val oldBass: (Float) -> Float = { 0f }, val newBass: (Float) -> Float = { 0f },
        val oldTreble: (Float) -> Float = { 0f }, val newTreble: (Float) -> Float = { 0f },
    ) {
        NONE("Off"),
        BASS_START("Early bass swap", { step(it, 0.25f) }, { 1 - step(it, 0.25f) }),
        BASS_CENTRE("Bass swap", { step(it, 0.5f) }, { 1 - step(it, 0.5f) }),
        BASS_END("Late bass swap", { step(it, 0.75f) }, { 1 - step(it, 0.75f) }),
        BASS_SLOW("Slow bass swap", { it }, { 1 - it }),
        TREBLE("Treble swap", oldTreble = { step(it, 0.5f) }, newTreble = { 1 - step(it, 0.5f) }),
        ALL("Bass and treble swap", { step(it, 0.5f) }, { 1 - step(it, 0.5f) }, { step(it, 0.5f) }, { 1 - step(it, 0.5f) }),
    }

    /** One knob for each song, like on a DJ mixer: towards -1 only the low sounds stay, towards 1 only the high ones. */
    enum class Filter(val title: String, val old: (Float) -> Float = { 0f }, val new: (Float) -> Float = { 0f }) {
        NONE("Off"),
        MUFFLE_OUT("Muffle out", { -it }),
        THIN_OUT("Thin out", { it }),
        MUFFLE_IN("Open up", new = { it - 1 }),
        THIN_IN("Fill in", new = { 1 - it }),
        MUFFLE_BOTH("Underwater", { -it }, { it - 1 }),
        SWEEP("Sweep", { it }, { it - 1 }),
    }

    /** A volume, EQ and filter that go well together. Never saved: a mix matches one or it is your own. */
    enum class Preset(val title: String, val about: String, val volume: Volume, val eq: Eq, val filter: Filter) {
        FADE("Fade", "One song fades out while the other fades in.", Volume.FADE, Eq.NONE, Filter.NONE),
        BLEND("Blend", "Both play together, and the bass changes over halfway.", Volume.MEET, Eq.BASS_CENTRE, Filter.NONE),
        RISE("Rise", "The first song gets thinner while the next one builds up under it.", Volume.FADE_IN, Eq.BASS_END, Filter.THIN_OUT),
        MELT("Melt", "The first song gets muffled and sinks away.", Volume.FADE, Eq.BASS_SLOW, Filter.MUFFLE_OUT),
        WAVE("Wave", "One song sweeps up and out as the next one sweeps in.", Volume.MEET, Eq.NONE, Filter.SWEEP),
        SLAM("Slam", "The first song thins out, then the next one drops in at full volume.", Volume.DROP, Eq.NONE, Filter.THIN_OUT),
    }

    val preset get() = Preset.entries.find { it.volume == volume && it.eq == eq && it.filter == filter }

    fun with(preset: Preset) = copy(volume = preset.volume, eq = preset.eq, filter = preset.filter)

    companion object {
        val LENGTHS = listOf(2, 4, 8, 16)

        /** What to start from: the old song's last bars over the new one's first. Null when a song is too short. */
        fun first(old: Wave, new: Wave): CustomMix? {
            val (speed, beatMs) = match(old.beatsAt(old.endMs), new.beatsAt(new.startMs))
            val mix = CustomMix(0.0, 0.0, beatMs, speed).run { copy(bars = LENGTHS.lastOrNull { it <= 8 && copy(bars = it).fits(old, new) } ?: return null) }
            val out = old.beatsAt(old.endMs).run { firstMs + floor((old.endMs - mix.lengthMs * speed - firstMs) / periodMs / 4) * periodMs * 4 }
            val into = new.beatsAt(new.startMs).run { firstMs + ceil((new.startMs - firstMs) / periodMs / 4) * periodMs * 4 }
            return mix.copy(outMs = out, inMs = into).fitted(old, new).with(Preset.BLEND)
        }
    }
}

/** The clip a mix plays from also holds a little of each song alone, so that joining and leaving it has room for error. */
internal const val AROUND_MS = 3000.0

private const val RAMP_BEATS = 8

/** Beyond this, two tempos are left apart, because the old song would sound wrong before it lined up. */
private const val MOST_STRETCH = 0.12

/** How fast the old song would have to play to share a beat. A song at 85 also fits one at 170. */
internal fun stretchFor(old: Beats, new: Beats) = listOf(0.5, 1.0, 2.0).map { old.periodMs / (new.periodMs * it) }.minBy { abs(it - 1) }

/** The speed of the old song and the beat both then have. */
internal fun match(old: Beats, new: Beats): Pair<Float, Double> {
    if (old.strength < STEADY || new.strength < STEADY) return 1f to (if (old.strength > new.strength) old else new).periodMs
    val speed = stretchFor(old, new)
    return if (abs(speed - 1) > MOST_STRETCH) 1f to old.periodMs else speed.toFloat() to old.periodMs / speed
}

fun CustomMix.fits(old: Wave, new: Wave) = lengthMs * speed + AROUND_MS + 2000 < old.lengthMs && lengthMs + AROUND_MS + 2000 < new.lengthMs

/** The nearest place where both songs start on a beat and the whole mix is inside them. */
fun CustomMix.fitted(old: Wave, new: Wave): CustomMix {
    fun lastOut(mix: CustomMix) = old.lengthMs - mix.lengthMs * mix.speed
    fun lastIn(mix: CustomMix) = new.lengthMs - mix.lengthMs - AROUND_MS
    val out = old.beatsAt(outMs.coerceIn(AROUND_MS, maxOf(AROUND_MS, lastOut(this))))
    val into = new.beatsAt(inMs.coerceIn(0.0, maxOf(0.0, lastIn(this))))
    val (speed, beatMs) = match(out, into)
    val mix = copy(speed = speed, beatMs = beatMs)
    return mix.copy(outMs = onBeat(outMs, out, AROUND_MS, lastOut(mix)), inMs = onBeat(inMs, into, 0.0, lastIn(mix)))
}

/** The bar line nearest to [ms]. */
internal fun Beats.onBar(ms: Double) = firstMs + ((ms - firstMs) / periodMs / 4).roundToInt() * periodMs * 4

private fun onBeat(ms: Double, beats: Beats, from: Double, to: Double): Double {
    val first = ceil((from - beats.firstMs) / beats.periodMs).toInt()
    val last = floor((to - beats.firstMs) / beats.periodMs).toInt()
    return beats.firstMs + ((ms - beats.firstMs) / beats.periodMs).roundToInt().coerceIn(first, maxOf(first, last)) * beats.periodMs
}

/** What the listener should know before choosing this place, or null when the songs suit each other. */
fun CustomMix.warning(old: Wave, new: Wave): String? {
    val (out, into) = old.beatsAt(outMs) to new.beatsAt(inMs)
    val change = ((speed - 1) * 100).roundToInt()
    return when {
        out.strength < STEADY || into.strength < STEADY -> "Luna isn't sure of the beat here, so line the songs up by ear."
        abs(stretchFor(out, into) - 1) > MOST_STRETCH ->
            "${out.bpm.roundToInt()} and ${into.bpm.roundToInt()} BPM are too far apart to line up. A short mix hides it best."
        abs(change) > 4 -> "The first song plays ${abs(change)}% ${if (change > 0) "faster" else "slower"} during the mix to match the beat."
        else -> null
    }
}

/** 0 before [at] and 1 after, over a small part of the mix so that it does not click. */
private fun step(progress: Float, at: Float): Float = ((progress - at) / 0.02f + 0.5f).coerceIn(0f, 1f).let { it * it * (3 - 2 * it) }
