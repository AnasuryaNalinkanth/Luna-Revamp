package app.luna.player

import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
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
        main = FakePlayer()
        helper = FakePlayer()
        crossfade = Crossfade(context, main, ProgressiveMediaSource.Factory(FileDataSource.Factory()), scope) { helper.asExoPlayer() }
        main.setMediaItems(listOf("a", "b", "c").map(::song), 0, 0)
        main.prepare()
        main.play()
        helper.setMediaItem(MediaItem.fromUri("file:///clip.wav"))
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

    /** Back to the start for another round. */
    private fun again() {
        change.cancel()
        wait(100)
        start()
    }
}
