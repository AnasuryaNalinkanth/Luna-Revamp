package app.luna.player

import android.app.Application
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class LibraryTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val file = context.getDatabasePath("library.db")
    private val a = Song("a", "A", "x")
    private val b = Song("b", "B", "x")
    private val c = Song("c", "C", "x")
    private val mix = CustomMix(100_000.0, 2000.0, 500.0, 1f)

    @Before
    fun start() = BrokenSongs.init(context)

    private fun settle() = runBlocking { Library.scope.coroutineContext.job.children.toList().joinAll() }

    private fun open() { Library.init(context); settle() }

    private fun shown() = listOf(Library.liked.value, Library.recent.value, Library.saved.value, Library.playlists.value)

    /** What Luna writes directly into the file, or what an older Luna left there. */
    private fun file(work: SQLiteDatabase.() -> Unit) {
        file.parentFile!!.mkdirs()
        SQLiteDatabase.openOrCreateDatabase(file, null).use(work)
    }

    /** A library as [version] made it, with something of everything in it. */
    private fun made(version: Int) = file {
        val imported = if (version >= 4) ", imported INTEGER NOT NULL DEFAULT 0" else ""
        execSQL("CREATE TABLE songs (id TEXT PRIMARY KEY, json TEXT NOT NULL)")
        execSQL("CREATE TABLE likes (songId TEXT PRIMARY KEY, at INTEGER NOT NULL$imported)")
        execSQL("CREATE TABLE history (songId TEXT PRIMARY KEY, at INTEGER NOT NULL)")
        execSQL("CREATE TABLE saved (id TEXT PRIMARY KEY, json TEXT NOT NULL, at INTEGER NOT NULL$imported)")
        execSQL("CREATE TABLE playlists (id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT NOT NULL${if (version >= 2) ", mix TEXT" else ""}${if (version >= 3) ", source TEXT" else ""})")
        execSQL("CREATE TABLE playlist_songs (playlistId INTEGER, songId TEXT, position INTEGER, PRIMARY KEY (playlistId, songId))")
        if (version >= 4) execSQL("CREATE TABLE removed (id TEXT PRIMARY KEY)")
        for (song in listOf(a, b)) execSQL("INSERT INTO songs VALUES (?, ?)", arrayOf(song.id, lunaJson.encodeToString(song)))
        execSQL("INSERT INTO likes (songId, at) VALUES ('a', 1), ('b', 2)")
        execSQL("INSERT INTO history VALUES ('a', 1)")
        execSQL("INSERT INTO saved (id, json, at) VALUES ('d', ?, 1)", arrayOf(lunaJson.encodeToString(Collection("d", "D", "", null, Collection.Kind.ALBUM))))
        execSQL("INSERT INTO playlists (name) VALUES ('Mine')")
        if (version >= 2) execSQL("UPDATE playlists SET mix = ?", arrayOf("""{"on":true,"pairs":{"a>b":{"style":"CUSTOM","custom":${lunaJson.encodeToString(mix)}}}}"""))
        execSQL("INSERT INTO playlist_songs VALUES (1, 'b', 2), (1, 'a', 1)")
        this.version = version
    }

    @Test
    fun `a library from every older version opens with everything in it`() {
        for (version in 1..4) {
            context.deleteDatabase("library.db")
            made(version)
            open()
            assertEquals("likes of $version", listOf(b, a), Library.liked.value)
            assertEquals("history of $version", listOf(a), Library.recent.value)
            assertEquals("saved of $version", listOf("d"), Library.saved.value.map { it.id })
            val playlist = Library.playlists.value.single()
            assertEquals("playlist of $version", listOf(a, b), playlist.songs)
            if (version >= 2) assertEquals("mix of $version", mix, playlist.mix.between(a, b).custom)
            Library.setLiked(c, true)
            Library.createPlaylist("New", listOf(c))
            settle()
            assertEquals("can still be changed from $version", listOf(c, b, a) to 2, Library.liked.value to Library.playlists.value.size)
        }
    }

    @Test
    fun `an older mix belongs to the version that played when Luna was updated`() {
        BrokenSongs.fix("b", "live")
        made(4)
        open()
        fun between() = Library.playlists.value.single().mix.between(a, b)
        assertEquals(mix, between().custom)
        BrokenSongs.fix("b", null)
        assertNull(between().custom)
        BrokenSongs.fix("b", "live")
        assertEquals(mix, between().custom)
    }

    @Test
    fun `one bad row hides only itself`() {
        made(4)
        file {
            execSQL("UPDATE songs SET json = '{broken' WHERE id = 'a'")
            execSQL("INSERT INTO saved (id, json, at) VALUES ('e', '{}', 5)")
            execSQL("INSERT INTO playlists (name, mix) VALUES ('Other', 'nonsense')")
        }
        open()
        assertEquals(listOf(b), Library.liked.value)
        assertEquals(listOf("d"), Library.saved.value.map { it.id })
        assertEquals(listOf("Other" to 0, "Mine" to 1), Library.playlists.value.map { it.name to it.songs.size })
        Library.setLiked(a, true) // a good copy puts it right again
        settle()
        assertEquals(listOf(a, b), Library.liked.value)
    }

    @Test
    fun `a damaged file is kept aside, and Luna goes on`() {
        file.parentFile!!.mkdirs()
        file.writeText("this is not a database, however long it is made. ".repeat(100))
        open()
        assertTrue(Library.liked.value.isEmpty())
        Library.setLiked(a, true)
        settle()
        assertEquals(listOf(a), Library.liked.value)
        val kept = File(context.filesDir, "damaged").walk().filter { it.isFile }.toList()
        assertTrue("$kept", kept.any { it.name == "library.db" && it.readText().startsWith("this is not") })
        assertTrue(Crashes.last(context)!!.contains("damaged"))
    }

    @Test
    fun `damage found while Luna runs loses one change at most`() {
        open()
        repeat(300) { Library.setLiked(Song("s$it", "T".repeat(300), "x"), true) }
        settle()
        file.outputStream().use { out -> repeat(200) { out.write(ByteArray(1024) { 7 }) } }
        Library.setLiked(a, true)
        settle()
        Library.setLiked(b, true)
        settle()
        assertTrue("${Library.liked.value.size}", b in Library.liked.value)
    }

    @Test
    fun `after every change the screens show what is saved`() {
        val album = Collection("d", "D", "", null, Collection.Kind.ALBUM)
        fun id(name: String) = Library.playlists.value.first { it.name == name }.id
        open()
        val changes = listOf<Pair<String, () -> Unit>>(
            "like" to { Library.setLiked(a, true) },
            "play" to { Library.played(b) },
            "save" to { Library.setSaved(album, true) },
            "create" to { Library.createPlaylist("P", listOf(a, b)) },
            "rename" to { Library.renamePlaylist(id("P"), "Q") },
            "add" to { Library.addToPlaylist(id("Q"), c) },
            "move" to { Library.moveInPlaylist(id("Q"), "c", 0) },
            "mix" to { Library.changeMix(id("Q")) { it.copy(on = true).with(a, b, Handover(custom = mix)) } },
            "a song played under a new title" to { Library.played(a.copy(title = "A, remastered")) },
            "import" to { Library.import(Found(listOf(b), listOf(album.copy(id = "e")), listOf(FoundPlaylist("s", "Copied", listOf(b, c))))) },
            "take out" to { Library.removeFromPlaylist(id("Q"), "a") },
            "remove imported" to { Library.removeImported() },
            "delete" to { Library.deletePlaylist(id("Q")) },
            "unsave" to { Library.setSaved(album, false) },
            "unlike" to { Library.setLiked(a, false) },
        )
        for ((name, change) in changes) {
            val before = shown()
            change()
            settle()
            val after = shown()
            assertFalse("$name shows", before == after)
            open() // reads everything
            assertEquals(name, shown(), after)
        }
    }

    @Test
    fun `two changes to a mix right after each other are both kept`() {
        open()
        Library.createPlaylist("P", listOf(a, b, c))
        settle()
        val id = Library.playlists.value.first().id
        // Neither has seen the other, like the editor and the player.
        Library.changeMix(id) { it.with(a, b, Handover(Handover.Style.FADE)) }
        Library.changeMix(id) { it.with(b, c, Handover(Handover.Style.NONE)) }
        settle()
        val mix = Library.playlists.value.first().mix
        assertEquals(Handover.Style.FADE to Handover.Style.NONE, mix.between(a, b).style to mix.between(b, c).style)
    }

    @Test
    fun `a shared report holds no links`() {
        assertEquals("at [link] and ([link])", withoutLinks("at https://r1.googlevideo.com/x?sig=a&ip=1.2.3.4 and (http://b.c/d)"))
    }
}
