package app.luna.player

import com.metrolist.innertubex.models.response.GetSearchSuggestionsResponse
import org.junit.Assert.assertEquals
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

    @Test
    fun forgivesOneWrongLetterWhenNothingMatches() {
        val (halo, army, hello) = listOf(Song("a", "Halo", "Beyoncé"), Song("b", "Army of Me", "Björk"), Song("c", "Hello", "Adele"))
        val songs = listOf(halo, army, hello)
        for (typed in listOf("beyonse", "beyocne", "beyonnce", "beynce", "neyonce", "beyons", "halo beyonse")) assertEquals(typed, listOf(halo), songs.search(typed))
        assertEquals(listOf(hello), songs.search("adel")) // exact, so Halo's near misses stay out
        for (typed in listOf("beyomse", "hxl", "army beyonse")) assertEquals(typed, emptyList<Song>(), songs.search(typed))
        assertEquals(songs, songs.search(""))
    }

    @Test
    fun readsSuggestionsAndSkipsTheRest() {
        val answer = """{"contents":[{"searchSuggestionsSectionRenderer":{"contents":[
            {"searchSuggestionRenderer":{"suggestion":{"runs":[{"text":"ad","bold":true},{"text":"ele"}]}}},{"musicResponsiveListItemRenderer":{}}]}},{"other":1}]}"""
        assertEquals(listOf("adele"), lunaJson.decodeFromString<GetSearchSuggestionsResponse>(answer).words())
    }
}
