package app.luna.player

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.time.LocalTime

@Composable
fun HomeScreen() {
    val luna = LocalLuna.current
    val recent by Library.recent.collectAsStateWithLifecycle()
    val settings by Settings.now.collectAsStateWithLifecycle()
    val account by Account.state.collectAsStateWithLifecycle()
    val home = rememberLoaded("home") { YouTube.home() }
    val list = rememberLazyListState()
    // Leaves with the top of the page, and is gone by the time that is, so the songs further down are on the plain sky.
    NightSky(Modifier.height(400.dp).graphicsLayer {
        val top = list.layoutInfo.visibleItemsInfo.firstOrNull()?.takeIf { it.index == 0 }
        translationY = (top?.offset ?: 0).coerceAtMost(0).toFloat()
        alpha = if (top == null) 0f else 1 + translationY / top.size
    })
    LazyColumn(Modifier.fillMaxSize().statusBarsPadding(), list, contentPadding = PaddingValues(bottom = LocalDock.current)) {
        item {
            Row(Modifier.padding(start = Space.edge, end = Space.large, top = Space.large, bottom = Space.small), verticalAlignment = Alignment.CenterVertically) {
                Text(greeting(LocalTime.now().hour), Modifier.weight(1f), style = MaterialTheme.typography.headlineLarge)
                IconButton({ luna.open(Page.Settings) }, Modifier.size(48.dp).semantics { contentDescription = "Account and settings" }) { Avatar(40.dp) }
            }
            if (settings.offerImport && account == Account.State.SignedOut) ImportOffer()
            Shortcuts()
        }
        if (recent.isNotEmpty()) item { ShelfRow(Shelf("Recently played", recent.take(12)), 212.dp) }
        when (home) {
            is Loaded.Loading -> item { ShelvesPlaceholder() }
            is Loaded.Failed -> item { LoadFailed(home) }
            is Loaded.Done -> items(home.value) { ShelfRow(it.copy(items = AiArtists.allowed(it.items))) }
        }
    }
}

/** Shown on Home until the listener signs in or skips it. Settings always has it. */
@Composable
private fun ImportOffer() = Column(
    Modifier.padding(horizontal = Space.edge, vertical = Space.small).fillMaxWidth().clip(RoundedCornerShape(Corner.large)).background(Night.raised).padding(Space.large),
) {
    val luna = LocalLuna.current
    Text("Already use YouTube Music?", style = MaterialTheme.typography.titleMedium)
    Text("Bring your likes, albums and playlists into Luna.", Modifier.padding(top = Space.tiny, bottom = Space.small), color = Night.quiet)
    Row(horizontalArrangement = Arrangement.spacedBy(Space.small)) {
        Button({ luna.open(Page.SignIn) }) { Text("Bring my music") }
        TextButton({ Settings.change(Settings.now.value.copy(offerImport = false)) }) { Text("Skip") }
    }
}

internal fun greeting(hour: Int) = when (hour) {
    in 5..11 -> "Good morning"
    in 12..17 -> "Good afternoon"
    in 18..22 -> "Good evening"
    else -> "Up late?"
}

/** One tap to the listener's own music, two to a row. */
@Composable
private fun Shortcuts() {
    val luna = LocalLuna.current
    val playlists by Library.playlists.collectAsStateWithLifecycle()
    val saved by Library.saved.collectAsStateWithLifecycle()
    val own = playlists.map { Triple(it.name, it.songs.firstOrNull()?.artwork, Page.MyPlaylist(it.id)) } +
        saved.map { Triple(it.title, it.artwork, Page.Details(it)) }
    Column(Modifier.padding(horizontal = Space.edge, vertical = Space.small), Arrangement.spacedBy(Space.small)) {
        Row(horizontalArrangement = Arrangement.spacedBy(Space.small)) {
            Shortcut("Liked", { luna.open(Page.Liked) }) { ShortcutIcon(Icons.Rounded.Favorite) }
            Shortcut("Downloads", { luna.open(Page.Downloaded) }) { ShortcutIcon(Icons.Rounded.Download) }
        }
        own.take(4).chunked(2).forEach { pair ->
            Row(horizontalArrangement = Arrangement.spacedBy(Space.small)) {
                pair.forEach { (name, artwork, page) -> Shortcut(name, { luna.open(page) }) { Cover(artwork, ROW_COVER, shape = RectangleShape) } }
                if (pair.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun RowScope.Shortcut(name: String, onClick: () -> Unit, picture: @Composable () -> Unit) = Row(
    Modifier.weight(1f).clip(RoundedCornerShape(Corner.medium)).background(Night.raised).clickable(onClick = onClick),
    verticalAlignment = Alignment.CenterVertically,
) {
    picture()
    Text(name, Modifier.padding(start = Space.medium, end = Space.small), maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelLarge)
}

@Composable
private fun ShortcutIcon(icon: ImageVector) = Box(Modifier.size(ROW_COVER).background(Night.deepPurple), Alignment.Center) { Icon(icon, null, tint = Night.lilac) }
