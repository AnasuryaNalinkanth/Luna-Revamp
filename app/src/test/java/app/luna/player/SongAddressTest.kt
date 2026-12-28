package app.luna.player

import org.junit.Assert.assertEquals
import org.junit.Test

class SongAddressTest {
    @Test
    fun aFixedSongKeepsItsIdButStreamsTheReplacement() {
        assertEquals("a-_1", videoIn(songAddress("a-_1", null).removePrefix("luna:")))
        assertEquals("b", videoIn(songAddress("a-_1", "b").removePrefix("luna:")))
    }
}
