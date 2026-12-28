package app.luna.player

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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
    Box {
        NightSky(Modifier.height(320.dp))
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
            item {
                Row(Modifier.statusBarsPadding().padding(start = 20.dp, end = 14.dp, top = 20.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(greeting(LocalTime.now().hour), Modifier.weight(1f), style = MaterialTheme.typography.headlineLarge)
                    IconButton({ luna.open(Page.Settings) }, Modifier.semantics { contentDescription = "Account and settings" }) { Avatar(36.dp) }
                }
            }
            if (settings.offerImport && account == Account.State.SignedOut) item { ImportOffer() }
            if (recent.isNotEmpty()) item { RecentGrid(recent.take(6)) }
            when (home) {
                is Loaded.Loading -> item { ShelvesPlaceholder() }
                is Loaded.Failed -> item { LoadFailed(home) }
                is Loaded.Done -> items(home.value) { ShelfRow(it.copy(items = AiArtists.allowed(it.items))) }
            }
        }
    }
}

/** Shown on Home until the listener signs in or skips it. Settings always has it. */
@Composable
private fun ImportOffer() = Column(
    Modifier.padding(horizontal = 20.dp, vertical = 8.dp).fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Night.moon.copy(alpha = 0.09f)).padding(16.dp),
) {
    val luna = LocalLuna.current
    Text("Already use YouTube Music?", style = MaterialTheme.typography.titleMedium)
    Text("Bring your likes, albums and playlists into Luna.", Modifier.padding(top = 4.dp, bottom = 8.dp), color = Night.quiet)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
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

/** The last songs played, two to a row. */
@Composable
private fun RecentGrid(songs: List<Song>) = Column(Modifier.padding(horizontal = 20.dp, vertical = 8.dp), Arrangement.spacedBy(10.dp)) {
    val luna = LocalLuna.current
    songs.chunked(2).forEach { pair ->
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            pair.forEach { song ->
                Row(
                    Modifier.weight(1f).clip(RoundedCornerShape(12.dp)).background(Night.moon.copy(alpha = 0.09f))
                        .clickable { luna.player?.play(listOf(song)) },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Cover(song.artwork, 56.dp, shape = RoundedCornerShape(0.dp))
                    Text(song.title, Modifier.padding(horizontal = 10.dp), maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelLarge)
                }
            }
            if (pair.size == 1) Spacer(Modifier.weight(1f))
        }
    }
}
