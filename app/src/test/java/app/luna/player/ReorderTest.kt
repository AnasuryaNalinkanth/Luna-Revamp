package app.luna.player

import androidx.compose.foundation.lazy.LazyListState
import org.junit.Assert.assertEquals
import org.junit.Test

class ReorderTest {
    private fun songs(ids: String) = ids.map { Song(it.toString(), it.toString(), "") }
    private fun Reorder.keys() = order.map { it.key }

    @Test
    fun songsKeepTheirKeysWhenTheListChanges() {
        val reorder = Reorder(LazyListState())
        reorder.show(songs("abca"))
        assertEquals(listOf(0, 1, 2, 3), reorder.keys())
        reorder.show(songs("cabda"))
        assertEquals(listOf(2, 0, 1, 4, 3), reorder.keys())
        assertEquals(listOf(0, 1, 2, 3, 4), reorder.order.map { it.index })
    }

    @Test
    fun aDropSaysWhichSongMovedWhereAndKeepsWhatIsShown() {
        val reorder = Reorder(LazyListState())
        reorder.show(songs("abc"))
        reorder.dragged = 0
        reorder.order.add(2, reorder.order.removeAt(0)) // dragged to the end
        val moves = mutableListOf<Pair<Int, Int>>()
        reorder.drop { from, to -> moves += from to to }
        reorder.show(songs("bca")) // what the owner says once it has moved the song
        assertEquals(listOf(0 to 2), moves)
        assertEquals(listOf(1, 2, 0), reorder.keys())
        reorder.dragged = 1
        reorder.drop { _, _ -> error("Nothing moved") }
    }
}
