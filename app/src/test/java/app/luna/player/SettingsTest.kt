package app.luna.player

import org.junit.Assert.assertEquals
import org.junit.Test

class SettingsTest {
    @Test
    fun `a mini player style that no longer exists doesn't reset the other settings`() {
        val read = lunaJson.decodeFromString<Settings.Values>("""{"crossfadeSeconds":9,"miniPlayer":"GONE"}""")
        assertEquals(Settings.Values(crossfadeSeconds = 9), read)
    }
}
