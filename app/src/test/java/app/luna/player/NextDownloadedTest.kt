package app.luna.player

import org.junit.Assert.assertEquals
import org.junit.Test

class NextDownloadedTest {
    @Test
    fun skipsSongsThatNeedInternetAndNeverGoesBack() {
        val queue = listOf("a", "b", "c", "d")
        assertEquals(3, nextDownloaded(queue, 1, setOf("a", "d")))
        assertEquals(null, nextDownloaded(queue, 1, setOf("a", "b")))
        assertEquals(null, nextDownloaded(queue, 3, setOf("d")))
    }
}
