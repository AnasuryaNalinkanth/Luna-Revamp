package app.luna.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RefusalsTest {
    private var time = 1_000L
    private val refusals = Refusals({ time }, { time })

    @Test
    fun oneSongIsOnlyThatSong() {
        repeat(4) { assertFalse(refusals.refused("a")) }
        assertFalse(refusals.isPaused())
        refusals.answered()
        assertFalse(refusals.refused("b"))
    }

    @Test
    fun twoSongsPauseForLongerEachTime() {
        refusals.refused("a")
        assertTrue(refusals.refused("b"))
        for (pause in listOf(30_000L, 60_000, 120_000, 240_000, 480_000, 480_000)) {
            assertTrue(refusals.refused("c")) // several requests under way count once
            assertEquals(time + pause, refusals.askAgainAt.value)
            time += pause - 1
            assertTrue(refusals.isPaused())
            time++
            assertFalse(refusals.isPaused())
            assertTrue(refusals.refused("b"))
        }
        refusals.answered()
        assertNull(refusals.askAgainAt.value)
        assertFalse(refusals.isPaused())
        assertFalse(refusals.refused("a"))
    }

    @Test
    fun onlyAskingForAnAccountIsARefusal() {
        assertTrue(asksForAccount(listOf("selection:login required", "playability:UNPLAYABLE", "playability:LOGIN_REQUIRED")))
        assertFalse(asksForAccount(listOf("selection:login required", "playability:UNPLAYABLE", "playability:ERROR")))
    }
}
