package app.luna.player

import org.junit.Assert.assertEquals
import org.junit.Test

class PlaylistMixTest {
    private val a = Song("a", "A", "x")
    private val b = Song("b", "B", "x")

    @Test
    fun aTransitionBelongsToItsPairInItsOrder() {
        val cut = Handover(Handover.Style.CUT_IN, 3)
        val mix = lunaJson.decodeFromString<PlaylistMix>(lunaJson.encodeToString(PlaylistMix(true).with(a, b, cut)))
        assertEquals(cut, mix.between(a, b))
        assertEquals(Handover(), mix.between(b, a))
    }

    @Test
    fun everyStyleEndsWithTheNewSongAtFullVolume() {
        for (style in Handover.Style.entries) assertEquals(style.name, 1f, Handover(style).volumes(1f).second, 0.001f)
    }
}
