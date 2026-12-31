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
    val volume: Volume = Volume.FADE, val bass: Swap = Swap.NONE, val treble: Swap = Swap.NONE, val filter: Filter = Filter.NONE,
) {
    val lengthMs get() = bars * 4 * beatMs

    /** How far into the mix the new song can first be heard. That moment has to be on a bar, even when the tempos differ. */
    val entryMs get() = when (volume) { Volume.SWITCH -> lengthMs / 2; Volume.DROP -> lengthMs; else -> 0.0 }

    /** Before the mix, the old song goes to its new [speed] a beat at a time, so the change is not heard as a jump. */
    val rampSpeeds: List<Float> get() {
        if (abs(speed - 1) < 0.003f) return emptyList()
        val steps = ((outMs - AROUND_MS) / (beatMs * speed)).toInt().coerceIn(0, RAMP_BEATS)
        return List(steps) { 1 + (speed - 1) * (it + 0.5f) / steps }
    }

    /** Where in the old song the clip starts. */
    val startsMs get() = outMs - rampSpeeds.size * beatMs * speed - MEET_MS

    /** How far into the clip the mix starts. */
    val leadMs get() = MEET_MS + rampSpeeds.sumOf { beatMs * speed / it }

    /** How long the clip goes on after the mix. A short mix, or one the new song enters late, leaves too little time to load that song and line it up. */
    val tailMs get() = maxOf(AROUND_MS, 2 * MEET_MS - (lengthMs + minOf(inMs, 0.0)))

    /** The last moment of the old song at which the clip can still take over. */
    val latestMs get() = startsMs + MEET_MS - 2000

    /** Whether [next], out of the song this one goes into, can still start once this one is over. */
    fun leavesRoomFor(next: CustomMix) = inMs + lengthMs + tailMs <= next.latestMs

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

    /** How much of the bass or the treble is taken away from each song, from 0 to 1. */
    enum class Swap(val title: String, val old: (Float) -> Float, val new: (Float) -> Float = { 1 - old(it) }) {
        NONE("No change", { 0f }, { 0f }),
        EARLY("Early swap", { step(it, 0.25f) }),
        HALFWAY("Swap halfway", { step(it, 0.5f) }),
        LATE("Late swap", { step(it, 0.75f) }),
        SLOW("Slow swap", { it }),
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
        ECHO("Echo out"), // not a knob: [render] repeats the old song's beat before halfway, quieter each time
    }

    /** A volume, bass swap and filter that go well together. Never saved: a mix matches one or it is your own. */
    enum class Preset(val title: String, val about: String, val volume: Volume, val bass: Swap, val filter: Filter) {
        FADE("Fade", "One song fades out while the other fades in.", Volume.FADE, Swap.NONE, Filter.NONE),
        BLEND("Blend", "Both play together, and the bass changes over halfway.", Volume.MEET, Swap.HALFWAY, Filter.NONE),
        RISE("Rise", "The first song gets thinner while the next one builds up under it.", Volume.FADE_IN, Swap.LATE, Filter.THIN_OUT),
        MELT("Melt", "The first song gets muffled and sinks away.", Volume.FADE, Swap.SLOW, Filter.MUFFLE_OUT),
        WAVE("Wave", "One song sweeps up and out as the next one sweeps in.", Volume.MEET, Swap.NONE, Filter.SWEEP),
        SLAM("Slam", "The first song thins out, then the next one drops in at full volume.", Volume.DROP, Swap.NONE, Filter.THIN_OUT),
        ECHO("Echo", "The first song stops halfway and its last beat echoes away under the next one.", Volume.SWITCH, Swap.NONE, Filter.ECHO),
    }

    val preset get() = Preset.entries.find { treble == Swap.NONE && it.volume == volume && it.bass == bass && it.filter == filter }

    fun with(preset: Preset) = copy(volume = preset.volume, bass = preset.bass, treble = Swap.NONE, filter = preset.filter)

    companion object {
        val LENGTHS = listOf(2, 4, 8, 16)

        /** What to start from: the old song's last bars over the new one's first. Null when a song is too short. */
        fun first(old: Wave, new: Wave, most: Int = 8): CustomMix? {
            val (speed, beatMs) = match(old.beatsAt(old.endMs), new.beatsAt(new.startMs))
            val mix = CustomMix(0.0, 0.0, beatMs, speed).run { copy(bars = LENGTHS.lastOrNull { it <= most && copy(bars = it).fits(old, new) } ?: return null) }
            val out = old.beatsAt(old.endMs).run { firstMs + floor((old.endMs - mix.lengthMs * speed - firstMs) / periodMs / 4) * periodMs * 4 }
            val into = new.beatsAt(new.startMs).run { firstMs + ceil((new.startMs - firstMs) / periodMs / 4) * periodMs * 4 }
            return mix.copy(outMs = out, inMs = into).fitted(old, new).with(Preset.BLEND)
        }
    }
}

/** A mix stays this far from both ends of a song. */
internal const val AROUND_MS = 3000.0

/** The clip a mix plays from also holds some of each song alone. Two players need up to this long to line up, with a correction and another look. Loading takes the same again at worst. */
internal const val MEET_MS = 6000.0

private const val RAMP_BEATS = 8

/** Beyond this, two tempos are left apart, because the old song would sound wrong before it lined up. */
internal const val MOST_STRETCH = 0.1 // 1,557 real DJ mixes kept to this 94.5% of the time (Kim et al., ISMIR 2020)

/** How fast the old song would have to play to share a beat. A song at 85 also fits one at 170. */
internal fun stretchFor(old: Beats, new: Beats) = listOf(0.5, 1.0, 2.0).map { old.periodMs / (new.periodMs * it) }.minBy { abs(it - 1) }

/** The speed of the old song and the beat both then have. */
internal fun match(old: Beats, new: Beats): Pair<Float, Double> {
    if (old.strength < STEADY || new.strength < STEADY) return 1f to (if (old.strength > new.strength) old else new).periodMs
    val speed = stretchFor(old, new)
    return if (abs(speed - 1) > MOST_STRETCH) 1f to old.periodMs else speed.toFloat() to old.periodMs / speed
}

fun CustomMix.fits(old: Wave, new: Wave) = lengthMs * speed + AROUND_MS + 2000 < old.lengthMs && lengthMs + AROUND_MS + 2000 < new.lengthMs

/** The beats each song has during the mix, going by the middle of the part that is heard. */
internal fun CustomMix.outBeats(old: Wave) = old.beatsAt(outMs + lengthMs * speed / 2)
internal fun CustomMix.inBeats(new: Wave) = new.beatsAt(inMs + (entryMs + lengthMs) / 2)

/** Which beat of the bar this is, from 0 to 3. */
internal fun Beats.beatOf(ms: Double) = ((ms - firstMs) / periodMs).roundToInt().mod(4)

/** The beats of their bars that both songs come together on. */
fun CustomMix.beats(old: Wave, new: Wave) = outBeats(old).beatOf(outMs) to inBeats(new).beatOf(inMs + entryMs)

/**
 * The nearest place where the whole mix is inside both songs and they come together on these [beats]. Those are the first
 * of their bars, unless the listener moved a song by beats because Luna guessed its bars wrong. The new song may start after the mix does.
 */
fun CustomMix.fitted(old: Wave, new: Wave, beats: Pair<Int, Int> = beats(old, new)): CustomMix {
    fun lastOut(mix: CustomMix) = old.lengthMs - mix.lengthMs * mix.speed
    fun lastIn(mix: CustomMix) = new.lengthMs - mix.lengthMs - AROUND_MS
    val out = copy(outMs = outMs.coerceIn(AROUND_MS, maxOf(AROUND_MS, lastOut(this)))).outBeats(old)
    val into = copy(inMs = inMs.coerceIn(-maxOf(lengthMs / 2, entryMs), maxOf(0.0, lastIn(this)))).inBeats(new)
    val (speed, beatMs) = match(out, into)
    val mix = copy(speed = speed, beatMs = beatMs)
    return mix.copy(
        outMs = out.onBar(outMs, beats.first, AROUND_MS, lastOut(mix)),
        inMs = into.onBar(inMs + mix.entryMs, beats.second, minOf(0.0, mix.entryMs - mix.lengthMs / 2), lastIn(mix) + mix.entryMs) - mix.entryMs,
    )
}

/**
 * This mix with one of the songs moved by [beats], for when Luna guessed its bars wrong. Null when the song has no room
 * for that, because the nearest place that fits would then be up to three beats the other way.
 */
fun CustomMix.movedByBeats(old: Wave, new: Wave, oldSong: Boolean, beats: Int): CustomMix? {
    val by = beats * (if (oldSong) outBeats(old) else inBeats(new)).periodMs
    val wanted = if (oldSong) copy(outMs = outMs + by) else copy(inMs = inMs + by)
    val mix = wanted.fitted(old, new, wanted.beats(old, new))
    return mix.takeIf { maxOf(abs(it.outMs - wanted.outMs), abs(it.inMs - wanted.inMs)) < abs(by) / 2 }
}

/** Songs were heard up to this much too early before version 8 of [Waves], with a little room for error. */
private const val MISHEARD_MS = 120

/**
 * The same mix with both songs moved onto the beats now heard there. Anything but a small move would be a guess, so then
 * nothing changes: without a beat to trust, when the tempos now ask for another speed, or when no beat is near.
 */
fun CustomMix.aligned(old: Wave, new: Wave): CustomMix {
    if (outBeats(old).strength < STEADY || inBeats(new).strength < STEADY) return this
    return fitted(old, new).takeIf { abs(it.speed - speed) < 0.02f && abs(it.outMs - outMs) < MISHEARD_MS && abs(it.inMs - inMs) < MISHEARD_MS } ?: this
}

/**
 * Mixes saved before 2.0.0 beta 2 had one choice for bass and treble together. Quotes inside saved text are escaped, so
 * only that choice can look like this.
 */
internal fun splitEq(json: String) = Regex(""""eq":"([A-Z_]+)"""").replace(json) {
    when (it.groupValues[1]) {
        "BASS_START" -> """"bass":"EARLY""""
        "BASS_CENTRE" -> """"bass":"HALFWAY""""
        "BASS_END" -> """"bass":"LATE""""
        "BASS_SLOW" -> """"bass":"SLOW""""
        "TREBLE" -> """"treble":"HALFWAY""""
        "ALL" -> """"bass":"HALFWAY","treble":"HALFWAY""""
        else -> """"bass":"NONE""""
    }
}

/** This [beat] of whichever bar is nearest to [ms], among those from [from] to [to]. */
internal fun Beats.onBar(ms: Double, beat: Int, from: Double, to: Double): Double {
    val start = firstMs + beat * periodMs
    val bar = periodMs * 4
    val first = ceil((from - start) / bar - 1e-6).toInt() // the margin keeps rounding from losing a bar that just fits
    val last = floor((to - start) / bar + 1e-6).toInt()
    return start + ((ms - start) / bar).roundToInt().coerceIn(first, maxOf(first, last)) * bar
}

/** What the listener should know before choosing this place, or null when the songs suit each other. */
fun CustomMix.warning(old: Wave, new: Wave): String? {
    val (out, into) = outBeats(old) to inBeats(new)
    val change = ((speed - 1) * 100).roundToInt()
    return when {
        out.strength < STEADY || into.strength < STEADY -> "Luna isn't sure of the beat here, so line the songs up by ear."
        entryMs > 0 -> null // they are never heard together
        abs(stretchFor(out, into) - 1) > MOST_STRETCH ->
            "${out.bpm.roundToInt()} and ${into.bpm.roundToInt()} BPM are too far apart to line up. A short mix hides it best."
        abs(change) > 4 -> "The first song plays ${abs(change)}% ${if (change > 0) "faster" else "slower"} during the mix to match the beat."
        else -> null
    }
}

/** 0 before [at] and 1 after, over a small part of the mix so that it does not click. */
private fun step(progress: Float, at: Float): Float = ((progress - at) / 0.02f + 0.5f).coerceIn(0f, 1f).let { it * it * (3 - 2 * it) }
