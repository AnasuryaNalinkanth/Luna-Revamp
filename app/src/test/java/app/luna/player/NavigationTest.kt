package app.luna.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class NavigationTest {
    @Test
    fun eachTabKeepsItsPagesAndBackEndsAtHome() {
        val album = Page.Details(Collection("id", "Album", "Artist", null, Collection.Kind.ALBUM))
        var now = Navigation().switchTo(1).open(album).open(album).switchTo(2).open(Page.Liked)
        assertEquals(now, lunaJson.decodeFromString<Navigation>(lunaJson.encodeToString(now)))
        assertEquals(album, now.switchTo(1).page)
        now = now.back()
        assertEquals(null, now.page)
        now = now.back()
        assertEquals(0, now.tab)
        assertFalse(now.canGoBack)
        assertEquals(null, now.switchTo(1).switchTo(1).page)
    }
}
