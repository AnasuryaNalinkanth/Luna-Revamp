package app.luna.player

import android.net.ConnectivityManager
import android.util.Log
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException

private fun count(songs: Int) = if (songs == 1) "1 song" else "$songs songs"

@Composable
fun LibraryScreen() {
    val luna = LocalLuna.current
    val liked by Library.liked.collectAsStateWithLifecycle()
    val playlists by Library.playlists.collectAsStateWithLifecycle()
    val saved by Library.saved.collectAsStateWithLifecycle()
    val downloads by Downloads.songs.collectAsStateWithLifecycle()
    var naming by remember { mutableStateOf(false) }
    LazyColumn(Modifier.fillMaxSize().statusBarsPadding(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item { Text("Library", Modifier.padding(start = 20.dp, top = 20.dp, bottom = 16.dp), style = MaterialTheme.typography.headlineLarge) }
        item {
            Row(Modifier.padding(horizontal = 20.dp), Arrangement.spacedBy(12.dp)) {
                BigTile(Icons.Rounded.Favorite, "Liked", count(liked.size), Modifier.weight(1f)) { luna.open(Page.Liked) }
                BigTile(Icons.Rounded.Download, "Downloads", count(downloads.size), Modifier.weight(1f)) { luna.open(Page.Downloaded) }
            }
        }
        item {
            Row(Modifier.padding(end = 8.dp), verticalAlignment = Alignment.Bottom) {
                SectionTitle("Playlists", Modifier.weight(1f))
                IconAction(Icons.Rounded.Add, "New playlist", { naming = true }, tint = Night.lilac)
            }
        }
        if (playlists.isEmpty()) item { Text("Tap + to make your first one.", Modifier.padding(horizontal = 20.dp), color = Night.quiet) }
        items(playlists, key = { it.id }) { playlist ->
            Row(
                Modifier.animateItem().fillMaxWidth().clickable { luna.open(Page.MyPlaylist(playlist.id)) }.padding(horizontal = 20.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Cover(playlist.songs.firstOrNull()?.artwork, 60.dp)
                Column(Modifier.padding(start = 14.dp)) {
                    Text(playlist.name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge)
                    Text(count(playlist.songs.size), style = MaterialTheme.typography.bodySmall, color = Night.quiet)
                }
            }
        }
        if (saved.isNotEmpty()) item { SectionTitle("Saved") }
        items(saved, key = { it.id }) { CollectionRow(it) }
    }
    if (naming) NameDialog("New playlist", "", "Create", { naming = false }) { Library.createPlaylist(it) }
}

@Composable
private fun BigTile(icon: ImageVector, title: String, text: String, modifier: Modifier, onClick: () -> Unit) =
    Column(modifier.clip(RoundedCornerShape(20.dp)).background(Night.deepPurple).clickable(onClick = onClick).padding(18.dp)) {
        Icon(icon, null, Modifier.size(28.dp), Night.lilac)
        Text(title, Modifier.padding(top = 22.dp), style = MaterialTheme.typography.titleLarge)
        Text(text, style = MaterialTheme.typography.bodySmall, color = Night.moon.copy(alpha = 0.7f))
    }

@Composable
fun LikedScreen() {
    val luna = LocalLuna.current
    val focus = LocalFocusManager.current
    val songs by Library.liked.collectAsStateWithLifecycle()
    var text by rememberSaveable { mutableStateOf("") }
    val found = remember(songs, text) { songs.filter { it.matches(text) } }
    SongsPage("Liked", count(songs.size), songs) {
        if (songs.isEmpty()) item { Message(Icons.Rounded.FavoriteBorder, "No liked songs yet", "Tap the heart on a song and it shows up here.") }
        else item { SearchField(text, "Search your likes", { text = it }, { text = "" }) { focus.clearFocus() } }
        if (songs.isNotEmpty() && found.isEmpty()) item { Message(Icons.Rounded.SearchOff, "Nothing found", "None of your liked songs match.") }
        // Plays on through all the likes, not only the ones that match.
        items(found, key = { it.id }) { song -> SongRow(song, { luna.player?.play(songs, songs.indexOf(song)) }, Modifier.animateItem()) }
    }
}

@Composable
fun DownloadsScreen() {
    val luna = LocalLuna.current
    val all = Downloads.songs.collectAsStateWithLifecycle().value.values.toList()
    val done = all.filter { it.state == SongDownload.State.DONE }.map { it.song }
    SongsPage("Downloads", count(all.size), done) {
        if (all.isEmpty()) item { Message(Icons.Rounded.Download, "No downloads yet", "Downloaded songs play without internet.") }
        items(all, key = { it.song.id }) { download ->
            SongRow(download.song, { done.indexOf(download.song).takeIf { it >= 0 }?.let { luna.player?.play(done, it) } }, Modifier.animateItem())
        }
    }
}

@Composable
fun PlaylistScreen(id: Long) {
    val luna = LocalLuna.current
    val playlist = Library.playlists.collectAsStateWithLifecycle().value.find { it.id == id } ?: return
    var renaming by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    var moving by rememberSaveable { mutableStateOf(false) }
    var editing by remember { mutableStateOf<Int?>(null) } // the first song of the pair
    val songs = playlist.songs
    val mix = playlist.mix
    val list = rememberLazyListState()
    val reorder = rememberReorder(songs, list)
    BackHandler(moving) { moving = false }
    val tempos by Waves.tempos.collectAsStateWithLifecycle()
    val context = LocalContext.current
    // Listens ahead for the editor and the tempos, but only while this is open, and never on mobile data.
    LaunchedEffect(mix.on, songs) {
        if (!mix.on) return@LaunchedEffect
        val network = context.getSystemService(ConnectivityManager::class.java)
        for (song in songs) {
            if (Waves.key(song.id) in Waves.tempos.value) continue
            if (network.isActiveNetworkMetered && !Downloads.isDone(songUri(song.id))) continue
            try {
                Waves.of(song.id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("LunaMix", "No tempo for ${song.id}: ${e.message}")
            }
        }
    }
    SongsPage(playlist.name, count(songs.size), songs, playlist = id, list = list, actions = {
        if (moving) return@SongsPage DialogButton("Done") { moving = false }
        if (songs.size > 1) IconAction(Icons.Rounded.SwapVert, "Reorder songs", { moving = true })
        if (songs.size > 1) IconAction(
            Icons.Rounded.Tune, if (mix.on) "Turn off mix" else "Mix this playlist", { Library.setMix(id, mix.copy(on = !mix.on)) },
            tint = if (mix.on) Night.lilac else Night.quiet,
        )
        IconAction(Icons.Rounded.Edit, "Rename playlist", { renaming = true })
        IconAction(Icons.Rounded.DeleteOutline, "Delete playlist", { deleting = true })
    }) {
        if (songs.isEmpty()) item { Message(Icons.AutoMirrored.Rounded.QueueMusic, "Nothing here yet", "Open a song's menu and choose Add to playlist.") }
        if (moving) return@SongsPage reorderable(reorder, { from, to -> Library.moveInPlaylist(id, songs[from].id, to) }) { index, song ->
            SongRow(song, { luna.player?.play(songs, index, id) }, Modifier.weight(1f), SongMenu(song, playlistId = id))
        }
        itemsIndexed(songs, key = { _, song -> song.id }) { index, song ->
            Column(Modifier.animateItem()) {
                SongRow(song, { luna.player?.play(songs, index, id) }, menu = SongMenu(song, playlistId = id), note = if (mix.on) tempos[Waves.key(song.id)]?.let { "$it BPM" } else null)
                if (mix.on && index < songs.lastIndex) HandoverRow(mix.between(song, songs[index + 1])) { editing = index }
            }
        }
    }
    editing?.takeIf { it < songs.lastIndex }?.let { index ->
        val (old, new) = songs[index] to songs[index + 1]
        HandoverSheet(
            old, new, mix.between(old, new), { Library.setMix(id, mix.with(old, new, it)) },
            { luna.player?.playEnd(songs, index, id) },
            { editing = null; luna.open(Page.MixEditor(id, old, new)) }, { editing = null },
        )
    }
    if (renaming) NameDialog("Rename playlist", playlist.name, "Save", { renaming = false }) { Library.renamePlaylist(id, it) }
    if (deleting) AlertDialog(
        onDismissRequest = { deleting = false },
        confirmButton = { DialogButton("Delete") { luna.back(); Library.deletePlaylist(id) } },
        dismissButton = { DialogButton("Cancel") { deleting = false } },
        title = { Text("Delete ${playlist.name}?") }, text = { Text("The songs stay in your likes and downloads.") },
    )
}

@Composable
private fun SongsPage(title: String, about: String, playable: List<Song>, playlist: Long? = null, list: LazyListState = rememberLazyListState(), actions: @Composable RowScope.() -> Unit = {}, content: LazyListScope.() -> Unit) = Column {
    BackBar(actions)
    LazyColumn(Modifier.fillMaxSize(), list, contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            Row(Modifier.padding(start = 20.dp, end = 20.dp, bottom = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(title, style = MaterialTheme.typography.headlineLarge)
                    Text(about, color = Night.quiet)
                }
                PlayButtons(playable, playlist = playlist)
            }
        }
        content()
    }
}

@Composable
fun BackBar(actions: @Composable RowScope.() -> Unit = {}) {
    val luna = LocalLuna.current
    Row(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconAction(Icons.AutoMirrored.Rounded.ArrowBack, "Back", luna.back, tint = Night.moon)
        Spacer(Modifier.weight(1f))
        actions()
    }
}

/** An album, artist or playlist from YouTube Music. */
@Composable
fun DetailsScreen(item: Collection) {
    val saved = Library.saved.collectAsStateWithLifecycle().value.any { it.id == item.id }
    val details = rememberLoaded(item.kind to item.id) { YouTube.details(item.kind, item.id) }
    val loaded = (details as? Loaded.Done)?.value
    val shown = loaded?.item ?: item
    Box {
        NightSky(Modifier.height(360.dp))
        Column {
            BackBar {
                if (loaded != null) IconAction(
                    if (saved) Icons.Rounded.BookmarkAdded else Icons.Rounded.BookmarkAdd, if (saved) "Remove from library" else "Save to library",
                    { Library.setSaved(shown.copy(id = item.id), !saved) }, tint = if (saved) Night.lilac else Night.moon,
                )
            }
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
                item {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Cover(shown.artwork ?: item.artwork, 200.dp, shape = if (item.kind == Collection.Kind.ARTIST) CircleShape else RoundedCornerShape(20.dp))
                        Text(shown.title, Modifier.padding(top = 18.dp), style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
                        Text(shown.subtitle, Modifier.padding(top = 4.dp, bottom = 16.dp), color = Night.quiet, textAlign = TextAlign.Center)
                        PlayButtons(loaded?.songs.orEmpty(), Modifier.padding(bottom = 12.dp))
                    }
                }
                when (details) {
                    is Loaded.Loading -> item { SongRowsPlaceholder() }
                    is Loaded.Failed -> item { LoadFailed(details) }
                    is Loaded.Done -> {
                        songs(details.value.songs)
                        items(details.value.shelves) { ShelfRow(it) }
                    }
                }
            }
        }
    }
}
