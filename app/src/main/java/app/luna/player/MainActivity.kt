package app.luna.player

import android.content.Intent
import android.os.Bundle
import android.text.format.DateFormat
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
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
        if (savedInstanceState == null) {
            Downloads.resume(this)
            Links.take(intent)
        }
        Updates.onInstallResult(this, intent)
        setContent { LunaTheme { Surface(Modifier.fillMaxSize()) { App() } } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        Links.take(intent)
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

    val link by Links.waiting.collectAsStateWithLifecycle()
    LaunchedEffect(link, player) { Links.follow(link ?: return@LaunchedEffect, luna, player ?: return@LaunchedEffect) }

    val refusing = YouTube.refusals.askAgainAt.collectAsStateWithLifecycle().value != null
    LaunchedEffect(refusing) {
        if (refusing) messages.showSnackbar("YouTube is refusing songs right now. Your downloads still play.")
    }

    val playerUp = playerOpen && player?.song != null
    val flight = remember { CoverFlight(playerUp) }
    LaunchedEffect(playerUp) { flight.progress.animateTo(if (playerUp) 1f else 0f, tween(if (playerUp) 340 else 280)) }
    val playerSeen by remember { derivedStateOf { flight.progress.value > 0 } }

    CompositionLocalProvider(LocalLuna provides luna, LocalFlight provides flight) {
        BackHandler(navigation.canGoBack) { go(navigation.back()) }
        val pages = rememberSaveableStateHolder()
        // Screen readers must not wander into the screens behind the player.
        var dock by remember { mutableStateOf(0.dp) }
        val density = LocalDensity.current
        Box(if (playerUp) Modifier.clearAndSetSemantics {} else Modifier) {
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
                        is Page.MixEditor -> Box(Modifier.navigationBarsPadding()) { MixEditorScreen(page) }
                        Page.Liked -> LikedScreen()
                        Page.Downloaded -> DownloadsScreen()
                        Page.Settings -> AboveDock { SettingsScreen() }
                        Page.AudioCheck -> AudioCheckScreen()
                        is Page.ChangeOfSongs -> ChangeScreen(page.at)
                        is Page.SettingsPart -> AboveDock { SettingsCategoryScreen(page.part) }
                        Page.Report -> ReportScreen()
                        Page.SignIn -> AboveDock { SignInScreen() }
                    }
                } }
            }
            // The mixing editor needs the room, and a tap on a tab would leave a mix that isn't saved.
            if (navigation.page !is Page.MixEditor) Dock(
                player, navigation.tab, { go(navigation.switchTo(it)) }, { playerOpen = true },
                Modifier.align(Alignment.BottomCenter).onSizeChanged { dock = with(density) { it.height.toDp() } },
            )
        }
        if (player != null && (playerUp || playerSeen)) PlayerScreen(player) { playerOpen = false }
        Box(Modifier.fillMaxSize().padding(bottom = dock), Alignment.BottomCenter) { Messages(messages) }
        UpdateOffer()
        menu?.let { SongMenuSheet(it) { menu = null } }
    }
}

@Composable
fun Messages(state: SnackbarHostState) = SnackbarHost(state) {
    Snackbar(it, containerColor = Night.moon, contentColor = Night.sky, actionColor = Night.purple, shape = CircleShape)
}

@Composable
fun errorText(song: Song): String {
    val problem = BrokenSongs.failed.collectAsStateWithLifecycle().value[song.id]
    val askAgainAt = YouTube.refusals.askAgainAt.collectAsStateWithLifecycle().value
    val time = DateFormat.getTimeFormat(LocalContext.current)
    return when {
        problem != null -> "Couldn't play this song: $problem"
        // A minute later, because the time is shown without its seconds.
        askAgainAt != null -> "YouTube is refusing songs right now. Try again at ${time.format(askAgainAt + 60_000)}."
        else -> "No internet connection"
    }
}
