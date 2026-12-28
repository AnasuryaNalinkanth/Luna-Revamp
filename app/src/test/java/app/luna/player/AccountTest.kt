package app.luna.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AccountTest {
    @Test fun `only a signed-in session counts`() {
        assertTrue(isSession("PREF=a; SAPISID=abc/def; SID=x"))
        assertFalse(isSession("PREF=a; VISITOR_INFO1_LIVE=b"))
        assertFalse(isSession("SAPISID=; SID=x"))
        assertFalse(isSession("__Secure-3PAPISID=abc"))
    }

    @Test fun `an empty library is said plainly`() {
        assertTrue(Found(emptyList(), emptyList(), emptyList()).summary().startsWith("Nothing found"))
        val saved = listOf(Collection("a", "A", "", null, Collection.Kind.ALBUM), Collection("b", "B", "", null, Collection.Kind.ARTIST))
        assertEquals("Found 0 likes, 1 albums, 1 artists and 0 playlists", Found(emptyList(), saved, emptyList()).summary())
    }
}
