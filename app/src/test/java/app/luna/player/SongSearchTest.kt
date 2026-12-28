package app.luna.player

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SongSearchTest {
    @Test
    fun findsSongsByAnyWordsOfTitleAndArtist() {
        val song = Song("a", "Army of Me", "Björk")
        listOf("", "army", "bjork ARMY", "björk", "me ").forEach { assertTrue(it, song.matches(it)) }
        assertFalse(song.matches("army beyonce"))
    }
}
