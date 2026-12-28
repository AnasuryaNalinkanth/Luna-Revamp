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
import androidx.compose.animation.animateColorAsState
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.LibraryMusic
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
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

/** How much of the bottom the floating bar covers. Lists leave this much room at their end and scroll behind it. */
val LocalDock = compositionLocalOf { 0.dp }

/** For pages that must not run behind the floating bar. */
@Composable
private fun AboveDock(page: @Composable () -> Unit) = Box(Modifier.padding(bottom = LocalDock.current)) { page() }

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
        var dock by remember { mutableStateOf(0.dp) }
        val density = LocalDensity.current
        Box(if (playerOpen && player?.song != null) Modifier.clearAndSetSemantics {} else Modifier) {
            AnimatedContent(
                navigation, Modifier.fillMaxSize(),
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
                pages.SaveableStateProvider("${shown.tab}/${shown.depth}/${shown.page}") { CompositionLocalProvider(LocalDock provides dock + 16.dp) {
                    when (val page = shown.page) {
                        null -> when (shown.tab) {
                            0 -> HomeScreen()
                            1 -> SearchScreen()
                            else -> LibraryScreen()
                        }
                        is Page.Details -> DetailsScreen(page.item)
                        is Page.MyPlaylist -> PlaylistScreen(page.id)
                        is Page.MixEditor -> AboveDock { MixEditorScreen(page) }
                        Page.Liked -> LikedScreen()
                        Page.Downloaded -> DownloadsScreen()
                        Page.Settings -> AboveDock { SettingsScreen() }
                        Page.SignIn -> AboveDock { SignInScreen() }
                    }
                } }
            }
            Dock(Modifier.align(Alignment.BottomCenter).onSizeChanged { dock = with(density) { it.height.toDp() } }) {
                if (player?.song != null && navigation.page !is Page.MixEditor) MiniPlayer(player) { playerOpen = true }
                Tabs(navigation.tab) { go(navigation.switchTo(it)) }
            }
        }
        AnimatedVisibility(
            playerOpen && player?.song != null,
            enter = slideInVertically(tween(300)) { it }, exit = slideOutVertically(tween(260)) { it },
        ) { if (player != null) PlayerScreen(player) { playerOpen = false } }
        Box(Modifier.fillMaxSize().padding(bottom = dock), Alignment.BottomCenter) { Messages(messages) }
        UpdateOffer()
        menu?.let { SongMenuSheet(it) { menu = null } }
    }
}

@Composable
fun Messages(state: SnackbarHostState) = SnackbarHost(state) {
    Snackbar(it, containerColor = Night.moon, contentColor = Night.sky, actionColor = Night.purple, shape = CircleShape)
}

/** The floating bar: what is playing, and the tabs. */
@Composable
private fun Dock(modifier: Modifier, content: @Composable ColumnScope.() -> Unit) = Box(
    modifier.fillMaxWidth().background(Brush.verticalGradient(0f to Color.Transparent, 0.5f to Night.sky)).navigationBarsPadding().padding(start = 12.dp, end = 12.dp, top = 24.dp, bottom = 8.dp),
    Alignment.Center,
) {
    Surface(Modifier.widthIn(max = 560.dp), RoundedCornerShape(34.dp), Night.raised, Night.moon) { Column(Modifier.padding(8.dp), content = content) }
}

private class Tab(val name: String, val icon: ImageVector, val chosen: ImageVector)

private val tabs = listOf(
    Tab("Home", Icons.Outlined.Home, Icons.Rounded.Home), Tab("Search", Icons.Outlined.Search, Icons.Rounded.Search),
    Tab("Library", Icons.Outlined.LibraryMusic, Icons.Rounded.LibraryMusic),
)

@Composable
private fun Tabs(current: Int, onTab: (Int) -> Unit) = Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(4.dp)) {
    tabs.forEachIndexed { index, tab ->
        val chosen = index == current
        val fill by animateColorAsState(if (chosen) Night.purple else Night.raised, tween(200), label = "tab")
        val ink = if (chosen) Night.moon else Night.quiet
        Row(
            Modifier.weight(1f).height(52.dp).clip(CircleShape).background(fill).selectable(chosen, role = Role.Tab) { onTab(index) },
            Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally), Alignment.CenterVertically,
        ) {
            Icon(if (chosen) tab.chosen else tab.icon, null, Modifier.size(23.dp), ink)
            Text(tab.name, color = ink, maxLines = 1, style = MaterialTheme.typography.labelLarge)
        }
    }
}

@Composable
private fun MiniPlayer(ui: PlayerUi, onOpen: () -> Unit) {
    val song = ui.song ?: return
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(26.dp)).clickable(onClickLabel = "Open player", onClick = onOpen), verticalAlignment = Alignment.CenterVertically) {
        Cover(song.artwork, 52.dp, shape = CircleShape)
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(song.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge)
            Text(
                if (ui.error != null) errorText(song) else song.artist, maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodySmall, color = if (ui.error != null) Night.warning else Night.quiet,
            )
        }
        IconAction(Icons.Rounded.SkipNext, "Next", ui::next, tint = Night.moon, size = 28.dp)
        PlayPause(ui, 52.dp, Night.purple, Night.moon)
    }
    MiniProgress(ui)
}

/** How far the song is. Kept separate so the ticking position redraws only this line. */
@Composable
private fun MiniProgress(ui: PlayerUi) {
    val position = rememberPosition(ui)
    val duration = ui.player.duration
    Box(Modifier.padding(horizontal = 14.dp, vertical = 8.dp).fillMaxWidth().height(3.dp).clip(CircleShape).background(Night.deepPurple).drawBehind {
        if (duration > 0) drawRect(Night.lilac, size = Size(size.width * (position.toFloat() / duration).coerceIn(0f, 1f), size.height))
    })
}

@Composable
fun errorText(song: Song) =
    BrokenSongs.failed.collectAsStateWithLifecycle().value[song.id]?.let { "Couldn't play this song: $it" } ?: "No internet connection"
