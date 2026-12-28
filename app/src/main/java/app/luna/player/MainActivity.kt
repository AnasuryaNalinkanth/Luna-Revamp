package app.luna.player

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val bars = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT) // Luna is always dark, whatever the phone is set to
        enableEdgeToEdge(bars, bars)
        if (savedInstanceState == null) Downloads.resume(this)
        Updates.onInstallResult(this, intent)
        setContent { LunaTheme { Surface(Modifier.fillMaxSize()) { App() } } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        Updates.onInstallResult(this, intent)
    }
}

/** What every screen can reach: the player, opening a page, and a song's menu. */
class Luna(
    val player: PlayerUi?, val open: (Page) -> Unit, val back: () -> Unit, val showMenu: (SongMenu) -> Unit,
    val messages: SnackbarHostState, private val scope: CoroutineScope,
) {
    /** A short note at the bottom, with Undo if there is something to undo. */
    fun say(text: String, undo: (() -> Unit)?) {
        scope.launch {
            messages.currentSnackbarData?.dismiss()
            if (messages.showSnackbar(text, undo?.let { "Undo" }, duration = SnackbarDuration.Short) == SnackbarResult.ActionPerformed) undo?.invoke()
        }
    }

    fun queue(song: Song) {
        player?.addToQueue(song) ?: return
        say("Added to the queue", null)
    }
}

val LocalLuna = staticCompositionLocalOf<Luna> { error("Only inside App") }

@Composable
private fun App() {
    val context = LocalContext.current
    val player = rememberPlayerUi()
    var saved by rememberSaveable { mutableStateOf(lunaJson.encodeToString(Navigation())) }
    val navigation = remember(saved) { lunaJson.decodeFromString<Navigation>(saved) }
    fun go(to: Navigation) { saved = lunaJson.encodeToString(to) }
    var playerOpen by rememberSaveable { mutableStateOf(false) }
    var menu by remember { mutableStateOf<SongMenu?>(null) }
    // Built once per player, so opening a page does not redraw every screen that can open one.
    val current by rememberUpdatedState(navigation)
    val messages = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val luna = remember(player) {
        Luna(player, { playerOpen = false; go(current.open(it)) }, { go(current.back()) }, { menu = it }, messages, scope)
    }

    val downloads by Downloads.songs.collectAsStateWithLifecycle()
    val busy = downloads.values.any { it.state == SongDownload.State.DOWNLOADING }
    LaunchedEffect(busy) {
        while (busy) {
            delay(500)
            Downloads.refresh()
        }
    }
    LaunchedEffect(Unit) {
        try {
            YouTube.prewarm()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Only a head start. A real problem shows up when searching or playing.
        }
    }

    CompositionLocalProvider(LocalLuna provides luna) {
        BackHandler(navigation.canGoBack) { go(navigation.back()) }
        val pages = rememberSaveableStateHolder()
        // Screen readers must not wander into the screens behind the player.
        Column(if (playerOpen && player?.song != null) Modifier.clearAndSetSemantics {} else Modifier) {
            AnimatedContent(
                navigation, Modifier.weight(1f),
                transitionSpec = {
                    if (initialState.tab != targetState.tab) {
                        fadeIn(tween(180)) togetherWith fadeOut(tween(120))
                    } else {
                        val direction = if (targetState.depth > initialState.depth) 1 else -1
                        (slideInHorizontally(tween(260)) { it / 4 * direction } + fadeIn(tween(200))) togetherWith
                            (slideOutHorizontally(tween(260)) { -it / 4 * direction } + fadeOut(tween(160)))
                    }
                },
                contentKey = { it.tab to it.depth },
                label = "page",
            ) { shown ->
                pages.SaveableStateProvider("${shown.tab}/${shown.depth}/${shown.page}") {
                    when (val page = shown.page) {
                        null -> when (shown.tab) {
                            0 -> HomeScreen()
                            1 -> SearchScreen()
                            else -> LibraryScreen()
                        }
                        is Page.Details -> DetailsScreen(page.item)
                        is Page.MyPlaylist -> PlaylistScreen(page.id)
                        is Page.MixEditor -> MixEditorScreen(page)
                        Page.Liked -> LikedScreen()
                        Page.Downloaded -> DownloadsScreen()
                        Page.Settings -> SettingsScreen()
                        Page.SignIn -> SignInScreen()
                    }
                }
            }
            if (player?.song != null && navigation.page !is Page.MixEditor) MiniPlayer(player) { playerOpen = true }
            NavigationBar(navigation.tab) { go(navigation.switchTo(it)) }
        }
        AnimatedVisibility(
            playerOpen && player?.song != null,
            enter = slideInVertically(tween(300)) { it }, exit = slideOutVertically(tween(260)) { it },
        ) { if (player != null) PlayerScreen(player) { playerOpen = false } }
        Box(Modifier.fillMaxSize().navigationBarsPadding().padding(bottom = 136.dp), Alignment.BottomCenter) { Messages(messages) }
        UpdateOffer()
        menu?.let { SongMenuSheet(it) { menu = null } }
    }
}

@Composable
fun Messages(state: SnackbarHostState) = SnackbarHost(state) {
    Snackbar(it, containerColor = Night.moon, contentColor = Color.Black, actionColor = Night.purple, shape = CircleShape)
}

@Composable
private fun NavigationBar(tab: Int, onTab: (Int) -> Unit) = Row(
    Modifier.fillMaxWidth().navigationBarsPadding().height(64.dp), Arrangement.SpaceEvenly, Alignment.CenterVertically,
) {
    listOf("Home" to Icons.Rounded.Home, "Search" to Icons.Rounded.Search, "Library" to Icons.Rounded.LibraryMusic).forEachIndexed { index, (name, icon) ->
        val tint = if (index == tab) Night.lilac else Night.quiet
        Column(
            Modifier.weight(1f).fillMaxHeight().selectable(index == tab, null, ripple(false, 40.dp), role = Role.Tab) { onTab(index) },
            Arrangement.Center, Alignment.CenterHorizontally,
        ) {
            Icon(icon, null, Modifier.size(26.dp), tint)
            Text(name, color = tint, style = MaterialTheme.typography.labelSmall)
        }
    }
}

@Composable
private fun MiniPlayer(ui: PlayerUi, onOpen: () -> Unit) {
    val song = ui.song ?: return
    Row(
        Modifier.padding(horizontal = 10.dp, vertical = 4.dp).fillMaxWidth().height(64.dp).clip(CircleShape)
            .background(Night.raised).miniProgress(ui).clickable(onClickLabel = "Open player", onClick = onOpen).padding(start = 8.dp, end = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Cover(song.artwork, 48.dp, shape = CircleShape)
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(song.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelLarge)
            Text(
                if (ui.error != null) errorText(song) else song.artist, maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodySmall, color = if (ui.error != null) Night.warning else Night.quiet,
            )
        }
        PlayPause(ui, 28.dp, Modifier.size(48.dp), Night.moon)
        IconAction(Icons.Rounded.SkipNext, "Next", ui::next, tint = Night.moon, size = 28.dp)
    }
}

/** How far the song is, as a deeper purple filling the pill. */
@Composable
private fun Modifier.miniProgress(ui: PlayerUi): Modifier {
    val position = rememberPosition(ui)
    val duration = ui.player.duration
    return drawBehind {
        if (duration > 0) drawRect(Night.deepPurple, size = Size(size.width * (position.toFloat() / duration).coerceIn(0f, 1f), size.height))
    }
}

@Composable
fun errorText(song: Song) =
    BrokenSongs.failed.collectAsStateWithLifecycle().value[song.id]?.let { "Couldn't play this song: $it" } ?: "No internet connection"
