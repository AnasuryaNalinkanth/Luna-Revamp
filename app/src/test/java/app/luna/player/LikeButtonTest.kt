package app.luna.player

import android.app.Application
import android.content.Context
import android.os.Bundle
import android.os.Looper
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.CommandButton
import androidx.media3.session.MediaController
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionResult
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class LikeButtonTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val a = Song("a", "A", "x")
    private val b = Song("b", "B", "x")
    private val current = MutableStateFlow<String?>(null)
    private lateinit var player: ExoPlayer
    private lateinit var session: MediaSession

    @Before
    fun start() {
        BrokenSongs.init(context)
        Library.init(context)
        settle()
        player = ExoPlayer.Builder(context).build()
        player.setMediaItems(listOf(a.toMediaItem(), b.toMediaItem()))
        session = MediaSession.Builder(context, player).setCallback(PlaybackService.Callback()).build()
    }

    @After
    fun end() {
        session.release()
        player.release()
    }

    private fun settle() = runBlocking { Library.scope.coroutineContext.job.children.toList().joinAll() }

    private fun icon() = runBlocking { likeButton(current).first().singleOrNull()?.icon }

    private fun <T> ListenableFuture<T>.now(): T {
        repeat(100) { if (!isDone) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(10) } }
        return get()
    }

    @Test
    fun `the heart follows the song and the library`() {
        assertEquals("nothing to like", null, icon())
        current.value = "a"
        assertEquals(CommandButton.ICON_HEART_UNFILLED, icon())
        Library.setLiked(a, true) // from inside Luna
        settle()
        assertEquals(CommandButton.ICON_HEART_FILLED, icon())
        current.value = "b"
        assertEquals(CommandButton.ICON_HEART_UNFILLED, icon())
    }

    @Test
    fun `previous and next keep their places`() = runBlocking {
        current.value = "a"
        assertEquals(listOf(CommandButton.SLOT_OVERFLOW), likeButton(current).first().single().slots.asList())
    }

    @Test
    fun `tapping it likes the song that plays, and tapping again takes that back`() {
        val screen = MediaController.Builder(context, session.token).buildAsync().now()
        assertTrue(screen.isSessionCommandAvailable(LIKE))
        assertEquals(SessionResult.RESULT_SUCCESS, screen.sendCustomCommand(LIKE, Bundle.EMPTY).now().resultCode)
        settle()
        assertEquals(listOf(a), Library.liked.value)
        player.seekToNextMediaItem()
        screen.sendCustomCommand(LIKE, Bundle.EMPTY).now()
        settle()
        assertEquals(setOf(a, b), Library.liked.value.toSet())
        screen.sendCustomCommand(LIKE, Bundle.EMPTY).now()
        settle()
        assertEquals(listOf(a), Library.liked.value)
        screen.release()
    }

    @Test
    fun `the screen can still play, pause, skip and queue`() {
        val screen = MediaController.Builder(context, session.token).buildAsync().now()
        for (command in listOf(Player.COMMAND_PLAY_PAUSE, Player.COMMAND_PREPARE, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM, Player.COMMAND_SET_MEDIA_ITEM, Player.COMMAND_CHANGE_MEDIA_ITEMS, Player.COMMAND_GET_TIMELINE)) {
            assertTrue("command $command", screen.isCommandAvailable(command))
        }
        screen.seekToNextMediaItem()
        screen.play()
        repeat(20) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(10) }
        assertEquals("b" to true, player.currentMediaItem?.mediaId to player.playWhenReady)
        screen.release()
    }

    @Test
    fun `an app Android doesn't trust gets what it always did, and can't like`() {
        fun connect(trusted: Boolean) = PlaybackService.Callback().onConnect(session, MediaSession.ControllerInfo.createTestOnlyControllerInfo("com.example", 1, 2, 1, 1, trusted, Bundle.EMPTY, true))
        assertTrue(connect(true).availableSessionCommands.contains(LIKE))
        assertTrue(connect(true).availablePlayerCommands.contains(Player.COMMAND_PLAY_PAUSE))
        val stranger = MediaSession.ControllerInfo.createTestOnlyControllerInfo("com.example", 1, 2, 1, 1, false, Bundle.EMPTY, true)
        val usual = MediaSession.ConnectionResult.AcceptedResultBuilder(session, stranger).build()
        assertEquals(usual.availablePlayerCommands to usual.availableSessionCommands, connect(false).run { availablePlayerCommands to availableSessionCommands })
        assertFalse(connect(false).availableSessionCommands.contains(LIKE))
    }
}
