package app.luna.player

import android.net.Uri
import androidx.media3.datasource.FileDataSource
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
class SoundReaderTest {
    /** The file is 6 seconds of Opus in WebM, silent but for a tone from 4.5 s on. */
    @Test
    fun readsOpusFromAnywhereInAFile() {
        val file = Uri.fromFile(java.io.File(javaClass.getResource("/tone.webm")!!.toURI()))
        SoundReader(FileDataSource.Factory(), file).use { reader ->
            assertEquals(6000.0, reader.lengthMs.toDouble(), 20.0)
            for (from in listOf(0L, 3000L)) {
                val sound = reader.read(from, 6000 - from)
                assertEquals(from.toDouble(), sound.startMs, 130.0)
                assertEquals(4500.0, sound.startMs + sound.samples.indexOfFirst { abs(it) > 0.2f } * 1000.0 / sound.rate, 3.0)
            }
        }
    }
}
