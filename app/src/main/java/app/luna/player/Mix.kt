package app.luna.player

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.annotation.OptIn
import androidx.core.content.edit
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.cache.CacheDataSource
import com.metrolist.innertubex.extraction.AudioQuality
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.serialization.Serializable
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.sqrt

/** What a mix needs to know about a song: where its music starts and ends, and the beat there. Times are from the song's start. */
@Serializable
data class Edges(val startMs: Double, val endMs: Double, val head: Beats?, val tail: Beats?)

/** At [outMs] of the old song, the new one comes in from [inMs]. The old one plays at [speed] so that their beats match. */
data class Mix(val outMs: Long, val inMs: Long, val lengthMs: Long, val speed: Float, val beatMs: Double)

private const val STEADY = 1.5 // six songs scored 1.8 to 3.7 with a clear beat, and 1.2 without
private const val MAX_STRETCH = 0.04 // more than this is heard as a change of speed
private const val MIX_MS = 12_000 // the first seconds go to lining up the beats in silence

/** Null when the two songs do not suit each other, and a plain crossfade is better. */
fun planMix(old: Edges, new: Edges): Mix? {
    val out = old.tail?.takeIf { it.strength >= STEADY } ?: return null
    val into = new.head?.takeIf { it.strength >= STEADY } ?: return null
    // A song at 85 also fits one at 170, with every second beat.
    val speed = listOf(0.5, 1.0, 2.0).map { out.periodMs / (into.periodMs * it) }.minBy { abs(it - 1) }
    if (abs(speed - 1) > MAX_STRETCH) return null
    val beats = (MIX_MS / out.periodMs / 4).roundToInt().coerceAtLeast(1) * 4
    val length = beats * out.periodMs
    val outAt = out.firstMs + floor((old.endMs - length - out.firstMs) / out.periodMs) * out.periodMs
    val inAt = into.firstMs + ceil((new.startMs - into.firstMs) / into.periodMs) * into.periodMs
    if (outAt < length) return null
    return Mix(outAt.roundToLong(), inAt.roundToLong(), (length / speed).toLong(), speed.toFloat(), maxOf(out.periodMs / speed, into.periodMs))
}

/** How much longer the new song has been playing than the old one since the mix began. */
internal fun behind(mix: Mix, oldAt: Long, newAt: Long) = (newAt - mix.inMs) - (oldAt - mix.outMs) / mix.speed.toDouble()

/** The same, counted from the nearest beat: + when the old song is late, - when the new one is. */
internal fun offBeat(mix: Mix, behind: Double) = (behind + mix.beatMs / 2).mod(mix.beatMs) - mix.beatMs / 2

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

/** Listens to each song once, one at a time, and remembers what it heard. */
@OptIn(UnstableApi::class)
class Listener(context: Context, private val scope: CoroutineScope) {
    private val heard = context.getSharedPreferences("edges", Context.MODE_PRIVATE)
    private val failed = mutableSetOf<String>()
    private var listening = false

    // The smallest version is enough to find beats in, and spares mobile data.
    private val source = CacheDataSource.Factory()
        .setCache(Downloads.cache)
        .setUpstreamDataSourceFactory(YouTubeDataSource.Factory(wanted = AudioQuality.LOW))
        .setCacheWriteDataSinkFactory(null)
        .setCacheKeyFactory { if (Downloads.isDone(it.uri)) it.uri.toString() else "stream" }

    /** What is known of this song. When that is nothing yet, starts listening and returns null. */
    fun edges(id: String): Edges? {
        val uri = songUri(id)
        val key = uri.schemeSpecificPart // a fixed song plays another version, with its own beats
        heard.getString(key, null)?.let { json -> runCatching { return lunaJson.decodeFromString<Edges>(json) } }
        if (listening || key in failed) return null
        listening = true
        scope.launch {
            try {
                val edges = runInterruptible(Dispatchers.IO) { listen(uri) }
                heard.edit { putString(key, lunaJson.encodeToString(edges)) }
            } catch (e: Exception) {
                failed += key // tried again the next time Luna starts
                Log.w("LunaMix", "Could not listen to $key: ${e.message}")
            } finally {
                listening = false
            }
        }
        return null
    }

    private fun listen(uri: Uri) = SoundReader(source, uri).use { song ->
        val head = song.read(0, STRETCH_MS)
        val tail = song.read(song.lengthMs - STRETCH_MS, STRETCH_MS)
        fun beats(sound: Sound) = findBeats(sound.samples, sound.rate)?.let { it.copy(firstMs = it.firstMs + sound.startMs) }
        Edges(loudPart(head).first, loudPart(tail).second, beats(head), beats(tail))
    }

    private companion object {
        const val STRETCH_MS = 35_000L
    }
}
