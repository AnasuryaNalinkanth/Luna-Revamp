package app.luna.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class AiArtistsTest {
    @Test
    fun theListHoldsOnlyChannelIds() {
        val ids = File("src/main/res/raw/ai_artists.txt").useLines { readAiArtists(it) }
        assertTrue(ids.size > 1000)
        assertEquals(emptyList<String>(), ids.filterNot { Regex("UC[\\w-]{22}").matches(it) })
    }
}
