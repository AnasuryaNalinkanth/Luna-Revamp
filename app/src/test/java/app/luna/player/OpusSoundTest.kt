package app.luna.player

import io.github.jaredmdobson.concentus.OpusApplication
import io.github.jaredmdobson.concentus.OpusEncoder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class OpusSoundTest {
    /** Silence until a loud tone starts at [toneMs]. */
    private fun packets(toneMs: Int): Pair<List<ByteArray>, Double> {
        val encoder = OpusEncoder(48_000, 2, OpusApplication.OPUS_APPLICATION_AUDIO).apply { bitrate = 128_000 }
        val out = ByteArray(4000)
        return List(100) { frame ->
            val sound = ShortArray(1920) { i ->
                val at = frame * 960 + i / 2
                if (at < toneMs * 48) 0 else (20_000 * sin(2 * PI * 440 * at / 48_000)).toInt().toShort()
            }
            out.copyOf(encoder.encode(sound, 0, 960, out, 0, out.size))
        } to encoder.lookahead / 48.0
    }

    @Test
    fun soundStaysWhereItWas() {
        val (packets, delayMs) = packets(1000)
        val sound = opusSound(packets.asSequence(), -delayMs, 2000)
        assertEquals(24_000, sound.samples.size)
        val tone = sound.startMs + sound.samples.indexOfFirst { abs(it) > 0.2f } * 1000.0 / sound.rate
        assertEquals(1000.0, tone, 2.0)
        assertEquals(0.61f, sound.samples.max(), 0.05f)
    }

    @Test
    fun nothingToDecodeIsAnError() { assertThrows(IOException::class.java) { opusSound(emptySequence(), 0.0, 1000) } }
}
