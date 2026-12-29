package app.luna.player

import android.app.Application
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class CoversTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test
    fun keepsTheCoversOfDownloadsAndNothingElse() = runBlocking {
        val folder = temporary.newFolder()
        Covers.open(folder)
        val asked = mutableListOf<String>()
        val fetch = { address: String -> asked += address; if ("offline" in address) throw IOException() else address.toByteArray() }
        Covers.keep(setOf("https://a/one=w60-h60", "https://a/two=w60-h60", "https://a/offline=w60-h60"), fetch)
        assertEquals("https://a/one=w544-h544", Covers.kept("https://a/one=w120-h120")!!.readText())
        assertNull(Covers.kept("https://a/one=w1080-h1080")) // the player's own size is better when there is internet
        assertNull(Covers.kept("https://a/offline=w60-h60"))

        asked.clear()
        Covers.keep(setOf("https://a/one=w60-h60", "https://a/offline=w60-h60"), fetch)
        assertEquals(listOf("https://a/offline=w544-h544"), asked) // only what is still missing
        assertNull(Covers.kept("https://a/two=w60-h60"))
        assertEquals(1, folder.list()!!.size)
    }
}
