package app.luna.player

import android.net.ConnectivityManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers

private fun count(songs: Int) = if (songs == 1) "1 song" else "$songs songs"

private val shelves = listOf("Playlists" to Collection.Kind.PLAYLIST, "Albums" to Collection.Kind.ALBUM, "Artists" to Collection.Kind.ARTIST)

@Composable
fun LibraryScreen() {
    val luna = LocalLuna.current
    val liked by Library.liked.collectAsStateWithLifecycle()
    val playlists by Library.playlists.collectAsStateWithLifecycle()
    val saved by Library.saved.collectAsStateWithLifecycle()
    val downloads by Downloads.songs.collectAsStateWithLifecycle()
    var kind by rememberSaveable { mutableStateOf(Collection.Kind.PLAYLIST) }
    var naming by remember { mutableStateOf(false) }
    val own = if (kind == Collection.Kind.PLAYLIST) playlists else emptyList()
    val others = saved.filter { it.kind == kind }
    LazyVerticalGrid(
        GridCells.Adaptive(150.dp), Modifier.fillMaxSize().statusBarsPadding(),
        contentPadding = PaddingValues(start = Space.edge, end = Space.edge, top = Space.large, bottom = LocalDock.current),
        horizontalArrangement = Arrangement.spacedBy(Space.medium), verticalArrangement = Arrangement.spacedBy(Space.wide),
    ) {
        fun wide(content: @Composable () -> Unit) = item(span = { GridItemSpan(maxLineSpan) }) { content() }
        wide {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Library", Modifier.weight(1f), style = MaterialTheme.typography.headlineLarge)
                IconAction(Icons.Rounded.Add, "New playlist", { naming = true }, Modifier.size(48.dp).background(Night.raised, CircleShape), Night.moon)
            }
        }
        wide {
            Row(horizontalArrangement = Arrangement.spacedBy(Space.medium)) {
                Pile("Liked", liked, Modifier.weight(1f)) { luna.open(Page.Liked) }
                Pile("Downloads", downloads.values.map { it.song }, Modifier.weight(1f)) { luna.open(Page.Downloaded) }
            }
        }
        wide { Row(horizontalArrangement = Arrangement.spacedBy(Space.small)) { shelves.forEach { (name, value) -> Choice(name, kind == value) { kind = value } } } }
        items(own, key = { it.id }) { playlist ->
            GridCard(playlist.name, count(playlist.songs.size), playlist.songs.firstOrNull()?.artwork, false, Modifier.animateItem()) { luna.open(Page.MyPlaylist(playlist.id)) }
        }
        items(others, key = { it.id }) { GridCard(it.title, it.subtitle, it.artwork, kind == Collection.Kind.ARTIST, Modifier.animateItem()) { luna.open(Page.Details(it)) } }
        if (own.isEmpty() && others.isEmpty()) wide {
            Text(
                when (kind) {
                    Collection.Kind.PLAYLIST -> "Tap + to make your first playlist."
                    Collection.Kind.ALBUM -> "Open an album and save it, and it shows up here."
                    Collection.Kind.ARTIST -> "Open an artist and save them, and they show up here."
                },
                color = Night.quiet,
            )
        }
    }
    if (naming) NameDialog("New playlist", "", "Create", { naming = false }) { Library.createPlaylist(it) }
}

@Composable
private fun GridCard(title: String, about: String, artwork: String?, round: Boolean, modifier: Modifier, onClick: () -> Unit) = BoxWithConstraints(modifier) {
    val width = maxWidth
    // off grid: rounder at the bottom would cut into the text
    Column(Modifier.clip(RoundedCornerShape(Corner.medium, Corner.medium, 4.dp, 4.dp)).clickable(onClick = onClick), horizontalAlignment = if (round) Alignment.CenterHorizontally else Alignment.Start) {
        Cover(artwork, width, shape = if (round) CircleShape else RoundedCornerShape(Corner.medium))
        Text(title, Modifier.padding(top = Space.medium), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge)
        Text(about, Modifier.padding(vertical = Space.tiny), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, color = Night.quiet)
    }
}

/** A tile with its newest covers fanned out. */
@Composable
private fun Pile(title: String, songs: List<Song>, modifier: Modifier, onClick: () -> Unit) =
    Column(modifier.height(152.dp).clip(RoundedCornerShape(Corner.large)).background(Night.raised).clickable(onClick = onClick).padding(Space.medium)) {
        Box(Modifier.fillMaxWidth().weight(1f)) {
            songs.take(3).withIndex().reversed().forEach { (index, song) ->
                // off grid: the 3 is an outline, not a gap
                Cover(song.artwork, 64.dp, Modifier.align(Alignment.TopEnd).offset(x = -26.dp * index).border(3.dp, Night.raised, RoundedCornerShape(Corner.small + 3.dp)).padding(3.dp), RoundedCornerShape(Corner.small))
            }
        }
        Text(title, style = MaterialTheme.typography.titleLarge)
        Text(count(songs.size), style = MaterialTheme.typography.bodySmall, color = Night.quiet)
    }

@Composable
fun LikedScreen() {
    val luna = LocalLuna.current
    val focus = LocalFocusManager.current
    val songs by Library.liked.collectAsStateWithLifecycle()
    var text by rememberSaveable { mutableStateOf("") }
    val found by produceState(songs, songs, text) { value = withContext(Dispatchers.Default) { songs.search(text) } }
    SongsPage("Liked", count(songs.size), songs) {
        if (songs.isEmpty()) item { Message(Icons.Rounded.FavoriteBorder, "No liked songs yet", "Tap the heart on a song and it shows up here.") }
        else item { SearchField(text, "Search your likes", { text = it }, { text = "" }, Modifier.padding(top = Space.tiny, bottom = Space.large)) { focus.clearFocus() } }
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
    BrokenSongs.fixes.collectAsStateWithLifecycle().value // read, so the mixes shown follow a fix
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
                Log.w("LunaMix", "No tempo for ${song.id}", e)
            }
        }
    }
    SongsPage(playlist.name, count(songs.size), songs, playlist = id, list = list, actions = {
        if (moving) return@SongsPage DialogButton("Done") { moving = false }
        if (songs.size > 1) IconAction(Icons.Rounded.SwapVert, "Reorder songs", { moving = true })
        if (songs.size > 1) IconAction(
            Icons.Rounded.Tune, if (mix.on) "Turn off mix" else "Mix this playlist", { Library.changeMix(id) { it.copy(on = !mix.on) } },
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
                if (mix.on && index < songs.lastIndex) HandoverRow(mix.between(song, songs[index + 1]), index > 0 && !mix.leavesRoom(songs[index - 1], song, songs[index + 1])) { editing = index }
            }
        }
    }
    editing?.takeIf { it < songs.lastIndex }?.let { index ->
        val (old, new) = songs[index] to songs[index + 1]
        HandoverSheet(
            old, new, mix.between(old, new), { to -> Library.changeMix(id) { it.with(old, new, to) } },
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
    LazyColumn(Modifier.fillMaxSize(), list, contentPadding = PaddingValues(bottom = LocalDock.current)) {
        item {
            Row(Modifier.padding(start = Space.edge, end = Space.edge, bottom = Space.large), verticalAlignment = Alignment.CenterVertically) {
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
    Row(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = Space.small, vertical = Space.tiny), verticalAlignment = Alignment.CenterVertically) {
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
    val tint = rememberTint(shown.artwork ?: item.artwork)
    Box(Modifier.background(Brush.verticalGradient(0f to tint.raised, 0.6f to Night.sky))) {
        Column {
            BackBar {
                if (loaded != null) IconAction(
                    if (saved) Icons.Rounded.BookmarkAdded else Icons.Rounded.BookmarkAdd, if (saved) "Remove from library" else "Save to library",
                    { Library.setSaved(shown.copy(id = item.id), !saved) }, tint = if (saved) Night.lilac else Night.moon,
                )
            }
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = LocalDock.current)) {
                item {
                    Column(Modifier.fillMaxWidth().padding(horizontal = Space.edge), horizontalAlignment = Alignment.CenterHorizontally) {
                        Cover(shown.artwork ?: item.artwork, 200.dp, shape = if (item.kind == Collection.Kind.ARTIST) CircleShape else RoundedCornerShape(Corner.large))
                        Text(shown.title, Modifier.padding(top = Space.large), style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
                        Text(shown.subtitle, Modifier.padding(top = Space.tiny, bottom = Space.large), color = Night.quiet, textAlign = TextAlign.Center)
                        PlayButtons(loaded?.songs.orEmpty(), Modifier.padding(bottom = Space.medium))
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
