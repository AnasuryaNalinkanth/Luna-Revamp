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

    @Test
    fun aMixThatStartsBeforeTheLastOneIsOverIsPointedOut() {
        val c = Song("c", "C", "x")
        fun mix(outMs: Double, inMs: Double) = Handover(Handover.Style.CUSTOM, custom = CustomMix(outMs, inMs, 500.0, 1f)) // 16 seconds
        val into = PlaylistMix(true).with(a, b, mix(180_000.0, 30_000.0))
        assertEquals(true, into.leavesRoom(a, b, c))
        assertEquals(false, into.with(b, c, mix(40_000.0, 0.0)).leavesRoom(a, b, c))
        assertEquals(true, into.with(b, c, mix(60_000.0, 0.0)).leavesRoom(a, b, c))
        // One that isn't used takes no room.
        assertEquals(true, into.with(b, c, mix(40_000.0, 0.0).copy(style = Handover.Style.FADE)).leavesRoom(a, b, c))
    }
}
