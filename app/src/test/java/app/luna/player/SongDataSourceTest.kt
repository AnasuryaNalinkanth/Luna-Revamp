package app.luna.player

import android.app.Application
import android.net.Uri
import androidx.media3.common.C
import androidx.core.net.toUri
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.CacheWriter
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import com.metrolist.innertubex.extraction.AudioQuality
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import kotlin.random.Random

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SongDataSourceTest {
    private val context = RuntimeEnvironment.getApplication()
    private val database = StandaloneDatabaseProvider(context)
    private val downloads = SimpleCache(File(context.filesDir, "d"), NoOpCacheEvictor(), database)
    private val streamed = SimpleCache(File(context.cacheDir, "s"), LeastRecentlyUsedCacheEvictor(3_000_000), database)
    private val address = "luna:song".toUri()
    private val first = Random(1).nextBytes(1_300_000)
    private val second = Random(2).nextBytes(1_200_000)

    private var onYouTube = first
    private var offline = false
    private var asked = 0
    private var downloaded = false

    private fun version(of: ByteArray) = "140/${of.size}"

    @After
    fun close() { downloads.release(); streamed.release() }

    private fun source() = SongDataSource(downloads, streamed, AudioQuality.AUTO, { downloaded }, { asked++; if (offline) throw IOException("offline"); version(onYouTube) }) { version ->
        object : DataSource by ByteArrayDataSource({ onYouTube }) {
            val bytes = ByteArrayDataSource { onYouTube }
            override fun open(dataSpec: DataSpec): Long {
                if (offline) throw IOException("offline")
                if (version != version(onYouTube)) throw SongChanged()
                return bytes.open(dataSpec)
            }
            override fun read(buffer: ByteArray, offset: Int, length: Int) = bytes.read(buffer, offset, length)
            override fun getUri() = bytes.uri
            override fun close() = bytes.close()
        }
    }

    private fun DataSource.bytes(from: Int, count: Int? = null): ByteArray {
        val size = open(DataSpec(address, from.toLong(), count?.toLong() ?: C.LENGTH_UNSET.toLong())).toInt()
        val out = ByteArray(size)
        try {
            var done = 0
            while (done < size) done += read(out, done, size - done)
            assertEquals(C.RESULT_END_OF_INPUT, read(ByteArray(1), 0, 1))
        } finally {
            close()
        }
        return out
    }

    private fun download(song: ByteArray) {
        val source = CacheDataSource(downloads, ByteArrayDataSource(song))
        CacheWriter(source, DataSpec.Builder().setUri(address).setKey(address.toString()).build(), null, null).cache()
        downloaded = true
    }

    @Test
    fun `a song streamed once plays again without YouTube`() {
        assertArrayEquals(first, source().bytes(0))
        offline = true
        assertArrayEquals(first, source().bytes(0))
        assertArrayEquals(first.copyOfRange(700_000, 900_000), source().bytes(700_000, 200_000))
        assertEquals(1, asked)
    }

    @Test
    fun `half a song is not taken for a whole one`() {
        source().bytes(0, 600_000)
        offline = true
        assertThrows(IOException::class.java) { source().bytes(0) }
        offline = false
        assertArrayEquals(first, source().bytes(0))
        assertEquals(1, asked)
    }

    @Test
    fun `two files of a song are never joined`() {
        val playing = source()
        playing.bytes(0, 600_000)
        onYouTube = second
        assertThrows(SongChanged::class.java) { playing.bytes(600_000) }
        assertArrayEquals(second, source().bytes(0)) // starting over plays the new one
        assertEquals(1, streamed.keys.size)
    }

    @Test
    fun `a download that finishes or goes away changes nothing halfway`() {
        val streaming = source()
        streaming.bytes(0, 100_000)
        download(second)
        assertArrayEquals(first.copyOfRange(100_000, first.size), streaming.bytes(100_000))
        val saved = source()
        assertArrayEquals(second, saved.bytes(0))
        downloads.removeResource(address.toString())
        assertThrows(SongChanged::class.java) { saved.bytes(0) }
        assertArrayEquals(first, source().bytes(0))
    }

    @Test
    fun `only the size costs no sound, and the oldest songs make room`() {
        assertEquals(first.size.toLong(), source().run { open(DataSpec(address)).also { close() } })
        assertEquals(0, streamed.cacheSpace)
        for (name in listOf("a", "b", "c", "d")) {
            val other = source()
            other.open(DataSpec("luna:$name".toUri()))
            val buffer = ByteArray(9000)
            while (other.read(buffer, 0, buffer.size) > 0) Unit
            other.close()
        }
        assert(streamed.cacheSpace <= 3_000_000)
        assert(streamed.keys.none { it.startsWith("luna:a ") })
    }

    @Test
    fun `a paused player doesn't keep the rest of the song from others`() {
        val paused = source()
        paused.open(DataSpec(address))
        paused.read(ByteArray(10), 0, 10)
        source().bytes(0)
        offline = true
        assertArrayEquals(first.copyOfRange(600_000, first.size), source().bytes(600_000))
        paused.close()
    }
}
