package app.luna.player

import android.content.Context

/**
 * Artists known to make their music with AI. Matched by id and never by name, because hiding a real artist who shares a
 * name is the worse mistake. YouTube has its own label, but reading it takes a 350 KB request for every song.
 * shortcut: the list is as old as this version of Luna, download it if new artists slip through too often.
 */
object AiArtists {
    private var ids = emptySet<String>()

    fun init(context: Context) {
        ids = context.resources.openRawResource(R.raw.ai_artists).bufferedReader().useLines { readAiArtists(it) }
    }

    operator fun contains(item: MusicItem) = (if (item is Song) item.artistId else item.id) in ids

    /** What Luna may suggest by itself. Whatever the listener looks up is always shown. */
    fun <T : MusicItem> allowed(items: List<T>) = if (Settings.now.value.hideAi) items.filter { it !in this } else items
}

internal fun readAiArtists(lines: Sequence<String>) = lines.filter { it.isNotBlank() && !it.startsWith("#") }.toSet()
