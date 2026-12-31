package app.luna.player

import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.FileDataSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.After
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
import java.time.Duration
import kotlin.math.abs

/** What the two players do during a change of songs when the listener does something in the middle of it. */
@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class HandoverTest {
    private val scope = CoroutineScope(Dispatchers.Main)
    private lateinit var main: FakePlayer
    private lateinit var helper: FakePlayer
    private lateinit var crossfade: Crossfade
    private lateinit var change: Job

    // The mix is heard from 100 s of the old song and from 0 s of the new one, for 16 s. The clip starts 6 s before that.
    private val mix = CustomMix(100_000.0, 0.0, 500.0, 1f)

    private fun wait(ms: Int) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms.toLong()))
    private fun song(id: String) = Song(id, id, "x").toMediaItem()
    private fun now() = main.currentMediaItem?.mediaId

    @Before
    fun start() {
        val context = RuntimeEnvironment.getApplication()
        Settings.init(context)
        Settings.change(Settings.Values())
        Loudness.init(context)
        SleepTimer.stop.value = null
        main = FakePlayer()
        helper = FakePlayer()
        crossfade = Crossfade(context, main, ProgressiveMediaSource.Factory(FileDataSource.Factory()), scope) { helper.asExoPlayer() }
        main.setMediaItems(listOf("a", "b", "c").map(::song), 0, 0)
        main.prepare()
        main.play()
        helper.setMediaItem(song("a")) // a clip or the old song, which is the same to a player
        helper.prepare()
    }

    @After
    fun stop() = scope.cancel()

    private fun clip() {
        main.seekTo(mix.startsMs.toLong())
        change = scope.launch { crossfade.playClip(mix) }
    }

    private fun fade() {
        main.seekTo(94_000)
        change = scope.launch { crossfade.blend(100_000, 6000, Handover(Handover.Style.FADE)) }
    }

    @Test
    fun `an undisturbed mix ends in the next song, at full volume`() {
        clip()
        wait(5000)
        assertEquals("a" to 1f, now() to main.volume)
        wait(9000)
        assertEquals("b" to 0f, now() to main.volume)
        assertEquals(1f, helper.volume)
        wait(20_000)
        assertTrue(change.isCompleted)
        assertEquals("b" to 1f, now() to main.volume)
        assertTrue("${main.currentPosition}", abs(main.currentPosition - 28_000) < 300)
    }

    @Test
    fun `a mix is dropped when another song is put next just before it`() {
        for (begin in listOf(::clip, ::fade)) {
            begin()
            wait(4000)
            main.addMediaItem(1, song("wanted"))
            wait(8000)
            assertTrue(change.isCompleted)
            assertEquals("a" to 1f, now() to main.volume)
            assertNull(Mixing.now.value)
            again()
        }
    }

    @Test
    fun `a mix is dropped when the last song after it is taken out`() {
        for (begin in listOf(::clip, ::fade)) {
            begin()
            wait(4000)
            main.removeMediaItems(1, main.mediaItemCount)
            wait(8000)
            assertFalse(change.isCancelled) // it did not crash
            assertEquals("a" to 1f, now() to main.volume)
            again()
        }
    }

    @Test
    fun `the same song queued again is another one`() {
        clip()
        wait(4000)
        main.removeMediaItem(1)
        main.addMediaItem(1, song("b"))
        wait(8000)
        assertEquals("a" to 1f, now() to main.volume)
    }

    @Test
    fun `a pause in a mix goes on where it was`() {
        for (hold in listOf<(Boolean) -> Unit>({ if (it) main.pause() else main.play() }, { main.suppressed = it })) for (begin in listOf(::clip, ::fade)) {
            begin()
            wait(8000)
            assertEquals("b", now())
            hold(true)
            wait(100)
            assertFalse("the helper is silent too", helper.playWhenReady)
            val at = helper.currentPosition to main.currentPosition
            wait(600_000)
            assertEquals(at, helper.currentPosition to main.currentPosition)
            assertFalse(change.isCompleted)
            hold(false)
            wait(100)
            assertTrue(helper.isPlaying && !change.isCompleted)
            wait(30_000)
            assertTrue(change.isCompleted)
            assertEquals("b" to 1f, now() to main.volume)
            again()
        }
    }

    @Test
    fun `skipping during a paused mix ends it`() {
        clip()
        wait(10_000)
        main.pause()
        wait(1000)
        main.seekToNextMediaItem()
        wait(100)
        assertTrue(change.isCompleted)
        assertEquals("c" to 1f, now() to main.volume)
        assertFalse(helper.playWhenReady)
    }

    @Test
    fun `stopping at the end of this song calls off the mix, until the next one has taken over`() {
        clip()
        wait(4000)
        SleepTimer.stop.value = SleepTimer.SongEnd
        wait(8000)
        assertEquals("a" to 1f, now() to main.volume)
        SleepTimer.stop.value = null
        again()
        clip()
        wait(8000)
        SleepTimer.stop.value = SleepTimer.SongEnd
        wait(1000)
        assertEquals("b", now())
        assertFalse(change.isCompleted)
    }

    @Test
    fun `loud songs are turned down before, during and after a fade`() {
        Loudness.learn("a", 6.0206) // twice as loud as usual
        Loudness.learn("b", 12.0412)
        crossfade.applyVolume()
        assertEquals(0.5f, main.volume, 0.001f)
        fade()
        wait(6100)
        assertEquals("the old song goes on as loud as it was", 0.5f, helper.volume, 0.02f)
        wait(3000)
        assertTrue("${main.volume}", main.volume in 0.1f..0.24f)
        crossfade.sleep = 0.5f
        wait(6000)
        assertEquals("b", now())
        assertEquals(0.125f, main.volume, 0.001f)
        crossfade.sleep = 1f
        assertEquals(0.25f, main.volume, 0.001f)
        Settings.change(Settings.now.value.copy(evenLoudness = false))
        crossfade.applyVolume()
        assertEquals(1f, main.volume, 0.001f)
    }

    @Test
    fun `an older download is asked about once, before it plays`() {
        val asked = mutableListOf<String>()
        suspend fun ask(id: String) { asked += id; if (id == "old2") throw java.io.IOException("offline") else Loudness.learn(id, 6.0206) }
        scope.launch { repeat(2) { for (id in listOf("old1", "old2")) Loudness.learnAhead(id, "a", ::ask) } }
        wait(100)
        assertEquals(listOf("old1", "old2"), asked)
        assertEquals(0.5f, Loudness.gain("old1"), 0.001f)
        assertEquals("it plays as it is", 1f, Loudness.gain("old2"), 0.001f)
    }

    @Test
    fun `a song that also comes next doesn't get quieter while it plays`() {
        val asked = mutableListOf<String>()
        fun next(id: String, playing: String) {
            scope.launch { Loudness.learnAhead(id, playing) { asked += it; Loudness.learn(it, 6.0206) } }
            wait(100)
        }
        next("twice", playing = "twice")
        assertEquals(emptyList<String>(), asked)
        assertEquals(1f, Loudness.gain("twice"), 0.001f)
        next("twice", playing = "other") // later, when it can do no harm
        assertEquals(listOf("twice"), asked)
    }

    /** Back to the start for another round. */
    private fun again() {
        change.cancel()
        wait(100)
        start()
    }
}
