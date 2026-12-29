package app.luna.player

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

data class Playlist(val id: Long, val name: String, val songs: List<Song>, val mix: PlaylistMix = PlaylistMix())

/** Likes, playlists, saved albums and history. The database owns them, and screens only see what was read back from it. */
object Library {
    private lateinit var db: SQLiteDatabase
    // One at a time, so two quick taps are saved in the order they were made.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))

    private val _liked = MutableStateFlow(emptyList<Song>())
    private val _playlists = MutableStateFlow(emptyList<Playlist>())
    private val _saved = MutableStateFlow(emptyList<Collection>())
    private val _recent = MutableStateFlow(emptyList<Song>())

    /** Newest first. */
    val liked: StateFlow<List<Song>> = _liked
    val playlists: StateFlow<List<Playlist>> = _playlists
    val saved: StateFlow<List<Collection>> = _saved
    val recent: StateFlow<List<Song>> = _recent

    fun init(context: Context) {
        scope.launch {
            db = Tables(context).writableDatabase
            reload()
        }
    }

    fun setLiked(song: Song, liked: Boolean) = change {
        if (liked) {
            save(song)
            db.replace("likes", null, values("songId" to song.id, "at" to System.currentTimeMillis()))
        } else {
            db.delete("likes", "songId = ?", arrayOf(song.id))
        }
        remember("like/${song.id}", removed = !liked)
    }

    fun played(song: Song) = change {
        save(song)
        db.replace("history", null, values("songId" to song.id, "at" to System.currentTimeMillis()))
    }

    fun setSaved(item: Collection, saved: Boolean) = change {
        if (saved) {
            db.replace("saved", null, values("id" to item.id, "json" to lunaJson.encodeToString(item), "at" to System.currentTimeMillis()))
        } else {
            db.delete("saved", "id = ?", arrayOf(item.id))
        }
        remember("saved/${item.id}", removed = !saved)
    }

    fun createPlaylist(name: String, songs: List<Song> = emptyList()) = change {
        val id = db.insertOrThrow("playlists", null, values("name" to name))
        songs.forEach { add(id, it) }
    }

    fun renamePlaylist(id: Long, name: String) = change { db.update("playlists", values("name" to name), "id = $id", null) }

    /**
     * Adds what is not in Luna yet, and removes nothing. A playlist copied before gets its new songs.
     * What the listener removed in Luna stays away, even though it is still in the account.
     */
    fun import(found: Found) = change {
        val now = System.currentTimeMillis()
        val removed = read("SELECT id FROM removed") { it.getString(0) }.toSet()
        found.liked.forEachIndexed { index, song ->
            if ("like/${song.id}" in removed) return@forEachIndexed
            save(song)
            addNew("likes", values("songId" to song.id, "at" to now - index, "imported" to 1L))
        }
        found.saved.forEachIndexed { index, item ->
            if ("saved/${item.id}" in removed) return@forEachIndexed
            addNew("saved", values("id" to item.id, "json" to lunaJson.encodeToString(item), "at" to now - index, "imported" to 1L))
        }
        found.playlists.asReversed().forEach { list ->
            if ("playlist/${list.id}" in removed) return@forEach
            val id = read("SELECT id FROM playlists WHERE source = ?", list.id) { it.getLong(0) }.firstOrNull()
                ?: db.insertOrThrow("playlists", null, values("name" to list.name, "source" to list.id))
            list.songs.forEach { if ("playlist/${list.id}/${it.id}" !in removed) add(id, it) }
        }
    }

    /** Takes out everything copied from an account, and starts afresh if one is copied again. */
    fun removeImported() = change {
        db.delete("likes", "imported = 1", null)
        db.delete("saved", "imported = 1", null)
        db.delete("playlist_songs", "playlistId IN (SELECT id FROM playlists WHERE source IS NOT NULL)", null)
        db.delete("playlists", "source IS NOT NULL", null)
        db.delete("removed", null, null)
    }

    private fun remember(what: String, removed: Boolean) {
        if (removed) db.replace("removed", null, values("id" to what)) else db.delete("removed", "id = ?", arrayOf(what))
    }

    /** What a playlist, or one song in it, is called in the list of removals. Null for playlists made in Luna. */
    private fun imported(playlistId: Long, songId: String? = null) = read("SELECT source FROM playlists WHERE id = $playlistId") { it.getString(0) }
        .firstOrNull()?.let { listOfNotNull("playlist", it, songId).joinToString("/") }

    private fun addNew(table: String, row: ContentValues) = db.insertWithOnConflict(table, null, row, SQLiteDatabase.CONFLICT_IGNORE)

    fun setMix(id: Long, mix: PlaylistMix) = change { db.update("playlists", values("mix" to lunaJson.encodeToString(mix)), "id = $id", null) }

    /** Works on what is saved now, not on what a screen or the player last saw, so it never undoes a newer change. */
    fun alignMix(id: Long, old: Song, new: Song, heard: Pair<Wave, Wave>) = change {
        val mix = read("SELECT mix FROM playlists WHERE id = $id") { it.getString(0) }.firstOrNull()?.let { lunaJson.decodeFromString<PlaylistMix>(it) } ?: return@change
        db.update("playlists", values("mix" to lunaJson.encodeToString(mix.aligned(old, new, heard))), "id = $id", null)
    }

    fun deletePlaylist(id: Long) = change {
        imported(id)?.let { remember(it, removed = true) }
        db.delete("playlist_songs", "playlistId = $id", null)
        db.delete("playlists", "id = $id", null)
    }

    fun addToPlaylist(id: Long, song: Song) = change {
        add(id, song)
        imported(id, song.id)?.let { remember(it, removed = false) }
    }

    fun removeFromPlaylist(id: Long, songId: String) = change {
        db.delete("playlist_songs", "playlistId = $id AND songId = ?", arrayOf(songId))
        imported(id, songId)?.let { remember(it, removed = true) }
    }

    /** Moves one song, instead of saving the order the screen last saw, which could already be out of date. */
    fun moveInPlaylist(id: Long, songId: String, to: Int) = change {
        val order = read("SELECT songId FROM playlist_songs WHERE playlistId = $id ORDER BY position") { it.getString(0) }.toMutableList()
        if (!order.remove(songId)) return@change
        order.add(to.coerceAtMost(order.size), songId)
        order.forEachIndexed { index, song -> db.update("playlist_songs", values("position" to index + 1L), "playlistId = $id AND songId = ?", arrayOf(song)) }
    }

    private fun add(playlistId: Long, song: Song) {
        save(song)
        db.execSQL(
            "INSERT OR IGNORE INTO playlist_songs SELECT ?, ?, COALESCE(MAX(position), 0) + 1 FROM playlist_songs WHERE playlistId = ?",
            arrayOf<Any>(playlistId, song.id, playlistId),
        )
    }

    private fun save(song: Song) = db.replace("songs", null, values("id" to song.id, "json" to lunaJson.encodeToString(song)))

    private fun change(work: () -> Unit) {
        scope.launch {
            db.beginTransaction()
            try {
                work()
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
            reload()
        }
    }

    // shortcut: reads everything back after each change, reload only what changed if libraries reach many thousands of songs
    private fun reload() {
        _liked.value = songs("likes JOIN songs ON id = songId ORDER BY at DESC")
        _recent.value = songs("history JOIN songs ON id = songId ORDER BY at DESC LIMIT 50")
        _saved.value = read("SELECT json FROM saved ORDER BY at DESC") { lunaJson.decodeFromString<Collection>(it.getString(0)) }
        _playlists.value = read("SELECT id, name, mix FROM playlists ORDER BY id DESC") {
            val id = it.getLong(0)
            Playlist(id, it.getString(1), songs("playlist_songs JOIN songs ON id = songId WHERE playlistId = $id ORDER BY position"), it.getString(2)?.let(lunaJson::decodeFromString) ?: PlaylistMix())
        }
    }

    private fun songs(from: String) = read("SELECT json FROM $from") { lunaJson.decodeFromString<Song>(it.getString(0)) }

    private fun <T> read(sql: String, vararg args: String, row: (Cursor) -> T): List<T> =
        db.rawQuery(sql, args).use { rows -> buildList { while (rows.moveToNext()) add(row(rows)) } }

    private fun values(vararg pairs: Pair<String, Any>) = ContentValues().apply {
        pairs.forEach { (name, value) -> if (value is Long) put(name, value) else put(name, value.toString()) }
    }

    /** Songs and albums are kept as JSON, so new fields do not need a new table layout. */
    private class Tables(context: Context) : SQLiteOpenHelper(context, "library.db", null, 4) {
        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL("CREATE TABLE songs (id TEXT PRIMARY KEY, json TEXT NOT NULL)")
            db.execSQL("CREATE TABLE likes (songId TEXT PRIMARY KEY, at INTEGER NOT NULL, imported INTEGER NOT NULL DEFAULT 0)")
            db.execSQL("CREATE TABLE history (songId TEXT PRIMARY KEY, at INTEGER NOT NULL)")
            db.execSQL("CREATE TABLE saved (id TEXT PRIMARY KEY, json TEXT NOT NULL, at INTEGER NOT NULL, imported INTEGER NOT NULL DEFAULT 0)")
            db.execSQL("CREATE TABLE playlists (id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT NOT NULL, mix TEXT, source TEXT)")
            db.execSQL("CREATE TABLE playlist_songs (playlistId INTEGER, songId TEXT, position INTEGER, PRIMARY KEY (playlistId, songId))")
            db.execSQL(REMOVED)
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            if (oldVersion < 2) db.execSQL("ALTER TABLE playlists ADD COLUMN mix TEXT")
            if (oldVersion < 3) db.execSQL("ALTER TABLE playlists ADD COLUMN source TEXT") // its ID on YouTube Music, when it was copied from there
            if (oldVersion < 4) {
                db.execSQL("ALTER TABLE likes ADD COLUMN imported INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE saved ADD COLUMN imported INTEGER NOT NULL DEFAULT 0")
                db.execSQL(REMOVED)
            }
        }

        private companion object {
            const val REMOVED = "CREATE TABLE removed (id TEXT PRIMARY KEY)"
        }
    }
}
