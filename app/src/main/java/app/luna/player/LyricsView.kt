package app.luna.player

import android.view.accessibility.AccessibilityManager
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException

/** The current song's lyrics, in place of its cover. Everything that runs for them stops when this leaves the screen. */
@Composable
fun LyricsView(ui: PlayerUi, song: Song, tint: Tint, modifier: Modifier) {
    val settings by Settings.now.collectAsStateWithLifecycle()
    val fixes by BrokenSongs.fixes.collectAsStateWithLifecycle()
    val version = remember(song.id, fixes) { Waves.key(song.id) }
    // Belongs to this version, so a slow answer for the last song is dropped with it.
    val loaded = rememberLoaded(Triple("lyrics", version, settings.lrclib)) { Lyrics.of(version, song, settings.lrclib) { ui.lengthOf(song) } }
    val ink by rememberUpdatedState(tint.moon)
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        when (loaded) {
            Loaded.Loading -> Note(tint, "Looking for lyrics…")
            is Loaded.Failed -> Note(
                tint, if (loaded.offline) "You're offline" else "Couldn't look for lyrics",
                if (loaded.offline) "Luna needs internet to look for these lyrics." else "They may be there another time.", loaded.retry,
            )
            is Loaded.Done -> if (loaded.value.lines.isEmpty()) {
                Note(tint, "No lyrics", if (settings.lrclib) "YouTube Music and LRCLIB have none for this song." else "YouTube Music has none for this song.")
            } else {
                key(loaded.value) { Lines(ui, loaded.value, settings.lyricsSize, { ink }, Modifier.weight(1f)) }
                Text(
                    "Lyrics from ${loaded.value.source?.title}" + if (loaded.value.timed) "" else " · not timed",
                    Modifier.padding(start = Space.edge, end = Space.edge, top = Space.tiny, bottom = Space.small), tint.quiet, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}

/** How long the version that plays is, which is only known once it has loaded. */
private suspend fun PlayerUi.lengthOf(song: Song): Long = withTimeoutOrNull(10_000) {
    while (player.currentMediaItem?.mediaId != song.id || player.duration <= 0) delay(250)
    player.duration
} ?: throw IOException("The song hasn't loaded")

@Composable
private fun ColumnScope.Note(tint: Tint, title: String, text: String? = null, onRetry: (() -> Unit)? = null) = Column(
    Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = Space.edge).semantics { liveRegion = LiveRegionMode.Polite },
    Arrangement.spacedBy(Space.small, Alignment.CenterVertically), Alignment.CenterHorizontally,
) {
    Text(title, color = tint.moon, textAlign = TextAlign.Center, style = MaterialTheme.typography.titleLarge)
    if (text != null) Text(text, color = tint.quiet, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyMedium)
    if (onRetry != null) TextButton(onRetry, colors = ButtonDefaults.textButtonColors(tint.raised, tint.moon)) { Text("Try again") }
}

/**
 * Drawing holds up what lines up two songs during a mix. So only the current line animates, the list jumps instead of
 * gliding and only when that line gets too low, and [ink] is read while drawing because it fades with every new cover.
 */
@Composable
private fun Lines(ui: PlayerUi, lyrics: SongLyrics, size: LyricsSize, ink: () -> Color, modifier: Modifier) {
    val lines = lyrics.lines
    // Once the queue moves on in a mix, the player's position is that of the new song, even while the clip is what is heard.
    var current by remember { mutableIntStateOf(if (lyrics.timed) lines.at(ui.player.currentPosition) else -1) }
    val list = remember { LazyListState((current - 1).coerceAtLeast(0)) }
    var held by remember { mutableStateOf(false) }
    if (lyrics.timed) {
        val screen = LocalLifecycleOwner.current
        LaunchedEffect(ui.playing, ui.jumps) {
            screen.repeatOnLifecycle(Lifecycle.State.STARTED) {
                do {
                    val position = ui.player.currentPosition
                    current = lines.at(position)
                    // Up to the next line, but the player may correct itself on the way.
                    delay(((lines.getOrNull(current + 1)?.startMs ?: Long.MAX_VALUE) - position).coerceIn(50, 1000))
                } while (ui.playing)
            }
        }
        LaunchedEffect(Unit) {
            list.interactionSource.interactions.collectLatest {
                if (it is DragInteraction.Start) held = true else {
                    snapshotFlow { list.isScrollInProgress }.first { moving -> !moving }
                    delay(READ_MS)
                    held = false
                }
            }
        }
        // A jump would take the line a screen reader is on away from it.
        val context = LocalContext.current
        val touchReader = remember { context.getSystemService(AccessibilityManager::class.java).isTouchExplorationEnabled }
        LaunchedEffect(held) { if (!held && !touchReader) snapshotFlow { current }.collect { if (it >= 0) list.follow(it) } }
    }
    val style = if (size == LyricsSize.LARGE) MaterialTheme.typography.headlineLarge else MaterialTheme.typography.titleLarge
    LazyColumn(modifier.widthIn(max = 560.dp).fillMaxWidth(), list, PaddingValues(bottom = Space.wide)) {
        itemsIndexed(lines) { index, line ->
            val here by remember(index) { derivedStateOf { !lyrics.timed || current == index } }
            LyricsLine(line.text, here, style, ink, if (!lyrics.timed) null else ({ ui.player.seekTo(line.startMs.coerceAtLeast(0)); held = false }))
        }
    }
}

/** How long a listener who scrolled can look around before the lyrics follow the song again. */
private const val READ_MS = 4000L

/** Moves the list only when the line is out of view or low, and then puts it near the top so that the next ones fit too. */
private suspend fun LazyListState.follow(index: Int) {
    val height = snapshotFlow { layoutInfo.viewportSize.height }.first { it > 0 } // not laid out yet when it has just opened
    val line = layoutInfo.visibleItemsInfo.find { it.index == index }
    if (line != null && line.offset >= 0 && line.offset + line.size <= height * 0.6f) return
    scrollToItem(index, -(height / 4).coerceAtMost((height - (line?.size ?: 0)).coerceAtLeast(0)))
}

/** [onClick] jumps to the line. It is null when nobody knows when it is sung. */
@Composable
private fun LyricsLine(text: String, here: Boolean, style: TextStyle, ink: () -> Color, onClick: (() -> Unit)?) {
    val light = animateFloatAsState(if (here) 1f else 0.6f, if (here) tween(250) else snap(), label = "line")
    val tap = if (onClick == null) Modifier else Modifier.clickable(onClickLabel = "Play from here", onClick = onClick).semantics {
        if (here) stateDescription = "Current line"
        if (text.isEmpty()) contentDescription = "Music"
    }
    BasicText(
        if (onClick != null) text.ifEmpty { "♪" } else text,
        Modifier.fillMaxWidth().then(tap).padding(horizontal = Space.edge, vertical = if (onClick == null) Space.tiny else Space.medium)
            .graphicsLayer { alpha = light.value; compositingStrategy = CompositingStrategy.ModulateAlpha },
        style, color = ink,
    )
}
