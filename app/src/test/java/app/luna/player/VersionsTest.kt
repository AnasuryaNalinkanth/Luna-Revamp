package app.luna.player

import org.junit.Assert.assertEquals
import org.junit.Test

class VersionsTest {
    @Test
    fun ordersReleases() {
        val ordered = listOf("2.0.0-alpha.4", "v2.0.0-alpha.10", "v2.0.0-beta.1", "2.0.0", "2.0.1-alpha.1", "v2.1.0")
        assertEquals(ordered, ordered.shuffled().sortedWith(::compareVersions))
        assertEquals(0, compareVersions("v2.0.0-alpha.4", "2.0.0-alpha.4"))
    }
}
