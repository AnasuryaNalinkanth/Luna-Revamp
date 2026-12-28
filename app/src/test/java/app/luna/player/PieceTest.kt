package app.luna.player

import org.junit.Assert.assertEquals
import org.junit.Test

class PieceTest {
    @Test
    fun piecesCoverTheSongExactlyOnce() {
        var position = 0L
        val sizes = buildList {
            while (position < 250) pieceAt(position, 250, 100).let { add(it); position += it }
        }
        assertEquals(listOf(100L, 100L, 50L), sizes)
    }
}
