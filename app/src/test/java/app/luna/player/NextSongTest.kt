package app.luna.player

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NextSongTest {
    private fun choose(known: Map<String, Int>, others: Map<String, Int>, most: Int = 3): Pair<String?, List<String>> {
        val heard = mutableListOf<String>()
        val best = runBlocking {
            firstGood(listOf("a", "b", "c", "d", "e"), { known[it] }) { if (heard.size == most) null else others.getValue(it).also { _ -> heard += it } }
        }
        return best to heard
    }

    private val none = listOf("a", "b", "c", "d", "e").associateWith { 0 }

    @Test
    fun aGoodSongAlreadyHeardCostsNothing() = assertEquals("d" to emptyList<String>(), choose(mapOf("a" to 4, "d" to GOOD_MATCH), none))

    @Test
    fun stopsListeningAtTheFirstGoodSong() = assertEquals("b" to listOf("a", "b"), choose(emptyMap(), none + ("b" to 7) + ("c" to 7)))

    @Test
    fun listensToOnlyAFewAndTakesTheBest() {
        assertEquals("c" to listOf("a", "b", "c"), choose(emptyMap(), none + ("b" to 4) + ("c" to 5) + ("d" to 7)))
        assertEquals("a song heard before still counts", "e" to listOf("a", "b", "c"), choose(mapOf("e" to 5), none + ("b" to 4)))
    }

    @Test
    fun keepsTheOrderWhenNothingFits() = assertEquals(null, choose(emptyMap(), none).first)

    @Test
    fun tempoComesBeforeKeyAndKeyBeforeEnergy() {
        fun song(bpm: Double, key: Int?, loud: Int = 80, strength: Double = 3.0): Wave {
            val level = ByteArray(200 * 40) { loud.toByte() }
            return Wave(200_000, 0.0, 200_000.0, level, level, level, List(12) { Beats(60_000 / bpm, it * 15_000.0, strength) }, key)
        }
        val old = song(120.0, 11)
        val ranked = listOf(song(122.0, 0), song(122.0, 0, loud = 40), song(122.0, 4), song(122.0, null, loud = 40)).map { match(old, it) }
        assertEquals(ranked.sortedDescending().distinct(), ranked)
        assertTrue(ranked[1] >= GOOD_MATCH && ranked[2] in 1 until GOOD_MATCH)
        assertEquals("half the tempo shares a beat", ranked[0], match(old, song(61.0, 0)))
        assertEquals(0, match(old, song(150.0, 11)))
        assertEquals(0, match(old, song(120.0, 11, strength = 0.0)))
    }
}
