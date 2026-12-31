package app.luna.player

import android.app.ActivityManager
import android.app.Application
import android.app.ApplicationExitInfo
import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowActivityManager
import java.io.File
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class LogTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val song = "dQw4w9WgXcQ"
    private val other = "-_a1b2c3d4-"

    @Before
    fun start() {
        BrokenSongs.init(context)
        Log.init(context)
        songUri(song)
        songUri(other)
    }

    private fun report() = Crashes.report(context)

    @Test
    fun `two files rotate, and the oldest lines go first`() {
        val folder = File(context.cacheDir, "log").apply { mkdirs() }
        val log = LogFile(folder, 1000)
        for (i in 1..500) log.add("line $i")
        assertTrue(folder.listFiles()!!.sumOf { it.length() } < 2100)
        assertEquals(2, folder.listFiles()!!.size)
        val lines = log.last(100_000).trimEnd().lines()
        assertEquals("line 500", lines.last())
        assertEquals("no line is missing in between", (500 - lines.size + 1..500).map { "line $it" }, lines)
        assertEquals("only whole lines", "line 499\nline 500\n", log.last(20))
    }

    @Test
    fun `a play button that does nothing is in the report`() {
        val player = FakePlayer()
        player.allowed = player.allowed.buildUpon().remove(androidx.media3.common.Player.COMMAND_PLAY_PAUSE).build()
        PlayerUi(player).toggle()
        assertTrue(report(), "The player refused to play" in report())
    }

    @Test
    fun `a phone that can't write costs the log, not Luna`() {
        val log = LogFile(File(context.cacheDir, "nothing/here"))
        log.add("lost")
        assertEquals("", log.last(100))
        File(context.filesDir, "problem.txt").mkdirs() // so it can't be written
        Crashes.note(context, "lost")
        assertNull(Crashes.last(context))
    }

    @Test
    fun `private things are taken out of a line`() {
        for (line in listOf(
            "failed https://rr3---sn-4g5e6nzz.googlevideo.com/videoplayback?expire=1&sig=SECRET",
            "Unable to resolve host \"SECRET.googlevideo.com\"", "no address for SECRET.googlevideo.com", "opened HTTPS://youtu.be/SECRET",
            "Cookie: a=b; SECRET", "sent SAPISID=SECRET; now", "__Secure-3PSID=SECRET", "authorization=SAPISIDHASH SECRET", "for SECRET@gmail.com", "signed in as @SECRET",
            "Unexpected token at path: $\nJSON input: {\"name\":\"SECRET", "row {\"name\":\"SECRET\"}", "searched for \"SECRET", "searched for 'SECRET'",
        )) assertFalse(clean(line), "SECRET" in clean(line))
    }

    @Test
    fun `ordinary lines stay as they are`() {
        for (line in listOf(
            "Auto Mix chose CustomMix(outMs=234176.6, inMs=-3627.8, beatMs=458.5, speed=1.04, bars=8, volume=MEET, bass=HALFWAY)", "Clip and song are -12 ms apart",
            "Can't use the models", "Skipped a Song that can't be read", "InnerTube: search failed after 3 attempts (SocketTimeoutException)", "authenticated config page unavailable; retrying without cookies",
        )) assertEquals(line, clean(line))
    }

    @Test
    fun `an error keeps its kind and place, not what it quotes`() {
        val text = trace(IOException("the song SECRET", IllegalStateException("SECRET")))
        assertFalse("SECRET" in text)
        assertTrue(text, text.startsWith("java.io.IOException\n    at app.luna.player.LogTest."))
        assertTrue("Caused by java.lang.IllegalStateException\n" in text)
        assertFalse("org.junit" in text)
        // A crash says more, but only where Android wrote the message.
        assertTrue(": Index 5 out of bounds" in trace(IndexOutOfBoundsException("Index 5 out of bounds"), all = true))
        assertFalse("SECRET" in trace(IllegalStateException("SECRET"), all = true))
    }

    @Test
    fun `the same song has the same number everywhere, and words are left alone`() {
        Log.i("LunaMix", "Next after $song: $other of [$other, $song], unavailable, interrupted")
        Log.w("LunaMix", "File ${song}_3 and luna:$other/$song")
        val report = report()
        val shared = withoutSongs(report)
        assertTrue(shared, "Next after song 1: song 2 of [song 2, song 1], unavailable, interrupted" in shared)
        assertTrue(shared, "File song 1_3 and luna:song 2/song 1" in shared)
        assertFalse(song in shared || other in shared)
        assertTrue("Next after $song: $other of [$other, $song], unavailable" in withSongs(report))
    }

    @Test
    fun `a song is still known after Luna starts again`() {
        val line = Log.marked("Playing $song")
        assertEquals("Playing song 1", withoutSongs(line))
        assertEquals("Playing unknown-id_", Log.marked("Playing unknown-id_"))
    }

    @Test
    fun `a report from a signed-in phone holds nothing private`() {
        val private = listOf("SAPISIDvalue", "Ada Lovelace", "yt3.ggpht.com", "Songs for the divorce", "how to cook rice", "videoplayback", song, other)
        // What the app itself does with them.
        Library.init(context)
        Library.createPlaylist("Songs for the divorce", listOf(Song(song, "A", "B")))
        Settings.init(context)
        Settings.change(Settings.Values(searches = listOf("how to cook rice")))
        readable<Profile>("""{"name":"Ada Lovelace","photo":5""")
        val quoting = IOException("""{"name":"Ada Lovelace","photo":"https://yt3.ggpht.com/a"}""", IllegalStateException("Songs for the divorce, how to cook rice"))
        Log.w("LunaLibrary", "Could not read or save the library", quoting)
        Log.w("LunaMix", "Could not make the mix: ${IOException("Cookie: SAPISID=SAPISIDvalue").message}")
        Log.w("LunaMix", "Could not hear whether $other fits: Can't open https://rr1.googlevideo.com/videoplayback?id=$song")
        val android = Thread.getDefaultUncaughtExceptionHandler()
        try {
            Thread.setDefaultUncaughtExceptionHandler(null)
            Crashes.watch(context)
            Thread.getDefaultUncaughtExceptionHandler()!!.uncaughtException(Thread.currentThread(), RuntimeException("playing $song", quoting))
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(android)
        }
        val report = withoutSongs(report())
        for (thing in private) assertFalse("$thing is in\n$report", thing in report)
        assertTrue(report, "java.lang.RuntimeException" in report && "Could not make the mix" in report && "Luna " in report)
    }

    @Test
    fun `a crash keeps the lines before it when the log moves on`() {
        Log.i("Luna", "just before")
        Crashes.note(context, "crash")
        File(context.filesDir, "log.txt").delete()
        Log.i("Luna", "much later")
        assertEquals(1, report().split("just before").size - 1)
        assertTrue("much later" in report())
    }

    @Test
    fun `lines in a problem are not told twice, and the whole fits in a share`() {
        repeat(3000) { Log.i("Luna", "line number $it of many that say nothing much") }
        Crashes.note(context, "x\n".repeat(30_000))
        val report = report()
        assertTrue(report.length <= 30_100)
        val lines = report.lines().filter { "line number" in it }
        assertEquals(lines.distinct(), lines)
    }

    private fun exit(reason: Int, at: Long, trace: String? = null) = shadowOf(context.getSystemService(ActivityManager::class.java)).addApplicationExitInfo(
        ShadowActivityManager.ApplicationExitInfoBuilder.newBuilder().setProcessName(context.packageName).setReason(reason).setTimestamp(at).setStatus(6)
            .apply { if (trace != null) setTraceInputStream(trace.byteInputStream()) }.build(),
    )

    @Test
    fun `a freeze is noted once, with the thread that froze`() {
        val start = System.currentTimeMillis()
        exit(ApplicationExitInfo.REASON_ANR, start - 100_000, "\"main\" old")
        Crashes.askAndroid(context)
        assertNull("from before Luna kept a log", Crashes.last(context))

        exit(ApplicationExitInfo.REASON_USER_REQUESTED, start + 10_000)
        Crashes.askAndroid(context)
        assertNull("closing Luna is no problem", Crashes.last(context))

        exit(ApplicationExitInfo.REASON_ANR, start + 20_000, "----- pid 1 -----\n\n\"main\" prio=5 tid=1 Native\n  at app.luna.player.Frozen.here(Frozen.kt:1)\n\n\"other\" tid=2\n  at not.This\n")
        Crashes.askAndroid(context)
        val noted = Crashes.last(context)!!
        assertTrue(noted, "Stopped answering" in noted && "Frozen.here" in noted)
        assertFalse("not.This" in noted)

        Crashes.forget(context)
        Crashes.askAndroid(context)
        assertNull("once is enough", Crashes.last(context))

        exit(ApplicationExitInfo.REASON_CRASH_NATIVE, start + 30_000)
        Crashes.askAndroid(context)
        assertTrue("signal 6" in Crashes.last(context)!!)
    }

    @Test
    fun `reports and logs stay out of the backup`() {
        for (name in listOf("backup", "backup_before_12")) {
            val copied = Regex("""domain="(\w+)" path="([^"]+)"""").findAll(File("src/main/res/xml/$name.xml").readText()).map { it.groupValues[1] to it.groupValues[2] }.toSet()
            assertEquals(setOf("damaged"), copied.filter { it.first == "file" }.map { it.second }.toSet())
            assertEquals(setOf("settings.xml", "fixes.xml"), copied.filter { it.first == "sharedpref" }.map { it.second }.toSet())
            assertFalse(copied.any { it.first == "root" })
        }
    }
}
