package app.luna.player

import android.app.Application
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.net.UnknownHostException

/** Every line here is made up. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class LyricsTest {
    @get:Rule val temporary = TemporaryFolder()
    private lateinit var kept: File
    private lateinit var cached: File

    private val youTube = SongLyrics.Source.YOUTUBE
    private val found = plainLyrics("Paper boats on the ceiling", youTube)!!
    private val none = SongLyrics(emptyList(), askedLrclib = true)
    private val song = Song("a", "Paper Boats", "The Teapots")

    @Before
    fun open() {
        kept = File(temporary.root, "kept")
        cached = File(temporary.root, "cached")
        Lyrics.open(kept, cached)
    }

    private fun starts(text: String) = parseLrc(text).map { it.startMs to it.text }

    @Test
    fun readsTimes() {
        assertEquals(listOf(62_340L to "One kettle"), starts("[01:02.34] One kettle"))
        assertEquals(listOf(62_300L to "a", 62_345L to "b", 62_000L to "c", 62_500L to "d"), starts("[01:02.3]a\n[01:02.345]b\r\n[1:2]c\n[01:02,5]d"))
        assertEquals(listOf(3_723_500L to "Late kettle", 4_500_000L to "Later"), starts("[01:02:03.50]Late kettle\n[75:00.00]Later"))
        assertEquals(listOf(1000L to "Again", 9000L to "Again"), starts("[00:01.00][00:09.00] Again"))
        assertEquals(listOf(1000L to "Two spoons"), starts("\uFEFF[00:01.00] <00:01.00>Two <00:01.50>spoons"))
    }

    @Test
    fun movesByTheOffset() {
        assertEquals(listOf(1500L to "a"), starts("[offset:+500]\n[00:02.00]a"))
        assertEquals(listOf(2500L to "a"), starts("[00:02.00]a\n[Offset: -500]"))
    }

    @Test
    fun leavesOutWhatItCannotRead() {
        assertEquals(listOf(3000L to "[aside] Good"), starts("[ar:The Teapots]\nno time\n[00:xx.00]bad\n[00:75.00]bad\n[00:02.00 bad\n\n[00:03.00][aside] Good"))
        assertNull(timedLyrics(parseLrc("[ar:The Teapots]\nnothing timed"), youTube))
        assertNull(timedLyrics(parseLrc("[00:01.00]\n[00:05.00] ♪"), youTube))
    }

    @Test
    fun putsLinesInOrderWithOneBlankAtMost() {
        val lines = timedLyrics(parseLrc("[00:09.00]Last\n[00:01.00]First\n[00:01.00]Second voice\n[00:04.00]\n[00:05.00]♪"), youTube)!!.lines
        assertEquals(listOf(1000L to "First\nSecond voice", 4000L to "", 9000L to "Last"), lines.map { it.startMs to it.text })
    }

    @Test
    fun knowsTheCurrentLine() {
        val lines = listOf(1000L, 2000, 5000).map { SongLyrics.Line(it, "x") }
        assertEquals(listOf(-1, 0, 0, 1, 2, 2), listOf(0L, 1000, 1999, 2000, 5000, 900_000).map(lines::at))
        assertEquals(-1, emptyList<SongLyrics.Line>().at(5))
    }

    private fun track(title: String, artist: String, seconds: Double?, plain: String? = "Plain", timed: String? = null) = Lrclib.Track(title, artist, seconds, plain, timed)
    private fun picked(song: Song, vararg tracks: Lrclib.Track) = Lrclib.pick(tracks.toList(), song, 200_000)?.lines?.first()?.text

    @Test
    fun matchesTitleArtistAndLength() {
        assertEquals("Plain", picked(song, track("paper boats", "Teapot, The Teapots", 202.0)))
        assertNull(picked(song, track("Paper Boats", "The Teapots", 202.1)))
        assertNull(picked(song, track("Paper Boats", "The Teapots", null)))
        assertNull(picked(song, track("Paper Boats", "The Kettles", 200.0)))
        assertNull(picked(song, track("Paper Boats (Live)", "The Teapots", 200.0)))
        assertNull(picked(song, track("Paper Boats", "The Teapots", 200.0, plain = null)))
        assertEquals("Plain", picked(Song("a", "Páper Boats (feat. Spoon) [Official Video]", "The Téapots & Spoon"), track("Paper Boats", "The Teapots feat. Spoon", 199.0)))
        assertEquals("Plain", picked(Song("a", "!!!", "???"), track("!!!", "???", 200.0)))
        assertNull(picked(Song("a", "!!!", "The Teapots"), track("???", "The Teapots", 200.0)))
    }

    @Test
    fun prefersLyricsThatFollowTheSong() {
        val near = track("Paper Boats", "The Teapots", 200.0)
        val timed = track("Paper Boats", "The Teapots", 201.0, timed = "[00:01.00]Timed")
        assertEquals("Timed", picked(song, near, timed))
        assertEquals("Plain", picked(song, timed.copy(syncedLyrics = "broken")))
    }

    @Test
    fun noneOnlyCountsWhenEverybodyAnswered() = runBlocking {
        assertEquals(none, firstLyrics({ null }, { null }))
        assertEquals(none.copy(askedLrclib = false), firstLyrics({ null }, null))
        assertEquals(found, firstLyrics({ found }, { error("not asked") }))
        assertEquals(found, firstLyrics({ throw IOException("odd answer") }, { found }))
        assertThrows(IOException::class.java) { runBlocking { firstLyrics({ throw IOException("odd answer") }, { null }) } }
        assertThrows(IOException::class.java) { runBlocking { firstLyrics({ null }, { throw IOException("LRCLIB answered 503") }) } }
        assertThrows(UnknownHostException::class.java) { runBlocking { firstLyrics({ throw UnknownHostException() }, { error("not asked") }) } }
        Unit
    }

    @Test
    fun remembersNoneForAWeek() = runBlocking {
        Lyrics.save("a", none)
        val now = System.currentTimeMillis()
        assertEquals(none, Lyrics.saved("a", true, now + 6 * DAY))
        assertNull(Lyrics.saved("a", true, now + 8 * DAY))
        Lyrics.save("a", none.copy(askedLrclib = false))
        assertNotNull(Lyrics.saved("a", false))
        assertNull(Lyrics.saved("a", true)) // LRCLIB was turned on since
        Lyrics.save("a", found)
        assertEquals(found, Lyrics.saved("a", true, now + 800 * DAY))
    }

    @Test
    fun aFixedSongHasLyricsOfItsOwn() = runBlocking {
        Lyrics.save("a", found)
        assertNull(Lyrics.saved("a/b", true))
        Lyrics.save("a/b", none)
        assertEquals(found, Lyrics.saved("a", true))
        assertEquals(none, Lyrics.saved("a/b", true))
    }

    @Test
    fun theCacheHasALimit() = runBlocking {
        cached.mkdirs()
        repeat(520) { File(cached, "old$it").run { writeText("{}"); setLastModified(1_000_000L + it * 1000) } }
        Lyrics.save("new", found)
        assertEquals(500, cached.list()!!.size)
        assertEquals(found, Lyrics.saved("new", true))
        assertTrue(File(cached, "old519").exists())
    }

    @Test
    fun keepsLyricsAsLongAsTheDownload() = runBlocking {
        Lyrics.save("seen", found)
        val asked = mutableListOf<String>()
        val ask = { key: String, _: Song -> asked += key; if (key == "offline") throw UnknownHostException() else found }
        Lyrics.keep(mapOf("seen" to song, "busy" to null, "a/b" to song, "offline" to song, "after" to song), true, ask)
        assertEquals(listOf("a/b", "offline"), asked) // no use asking for more without a connection
        cached.deleteRecursively() // Android clears it when the phone is full
        assertEquals(found, Lyrics.saved("seen", true))
        assertEquals(found, Lyrics.saved("a/b", true))
        assertNull(Lyrics.saved("offline", true))

        Lyrics.save("busy", found) // opened by the listener while it downloads
        Lyrics.keep(mapOf("busy" to song), true, ask)
        assertEquals(listOf("busy"), kept.list()!!.toList())
        assertEquals(2, asked.size)
    }

    private companion object {
        const val DAY = 24 * 60 * 60_000L
    }
}
