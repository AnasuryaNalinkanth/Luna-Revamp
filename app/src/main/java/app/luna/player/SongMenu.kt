package app.luna.player

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException

/** What was asked for: the song, and where it was asked from. */
data class SongMenu(val song: Song, val queueIndex: Int? = null, val playlistId: Long? = null)

private enum class Step { ACTIONS, PLAYLISTS, FIX }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SongMenuSheet(menu: SongMenu, onClose: () -> Unit) {
    var step by remember { mutableStateOf(Step.ACTIONS) }
    ModalBottomSheet(onClose, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = Night.card) {
        Row(Modifier.padding(start = Space.edge, end = Space.edge, bottom = Space.medium), verticalAlignment = Alignment.CenterVertically) {
            Cover(menu.song.artwork, ROW_COVER)
            Column(Modifier.padding(start = Space.medium), Arrangement.spacedBy(Space.tiny)) {
                Text(menu.song.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge)
                Text(menu.song.artist, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, color = Night.quiet)
            }
        }
        HorizontalDivider()
        when (step) {
            Step.ACTIONS -> Actions(menu, onClose) { step = it }
            Step.PLAYLISTS -> PickPlaylist(menu.song, onClose)
            Step.FIX -> PickVersion(menu.song, onClose)
        }
    }
}

@Composable
private fun Actions(menu: SongMenu, onClose: () -> Unit, onStep: (Step) -> Unit) {
    val context = LocalContext.current
    val luna = LocalLuna.current
    val song = menu.song
    val download = Downloads.songs.collectAsStateWithLifecycle().value[song.id]
    val liked = Library.liked.collectAsStateWithLifecycle().value.any { it.id == song.id }
    val fixed = song.id in BrokenSongs.fixes.collectAsStateWithLifecycle().value
    val player = luna.player

    @Composable
    fun action(icon: ImageVector, text: String, run: () -> Unit) = ActionRow(icon, text) { run(); onClose() }

    Column(Modifier.verticalScroll(rememberScrollState()).navigationBarsPadding()) {
        if (menu.queueIndex != null && player != null) {
            val index = menu.queueIndex
            if (index > 0) action(Icons.Rounded.ArrowUpward, "Move up") { player.move(index, index - 1) }
            if (index < player.queue.lastIndex) action(Icons.Rounded.ArrowDownward, "Move down") { player.move(index, index + 1) }
            action(Icons.Rounded.RemoveCircleOutline, "Remove from queue") {
                val removed = player.player.getMediaItemAt(index) // it also knows its playlist, which the song doesn't
                player.player.removeMediaItem(index)
                luna.say("Removed from the queue") { player.player.addMediaItem(index.coerceAtMost(player.player.mediaItemCount), removed) }
            }
        } else {
            action(Icons.AutoMirrored.Rounded.PlaylistPlay, "Play next") { player?.playNext(song); luna.say("Plays next", null) }
            action(Icons.AutoMirrored.Rounded.QueueMusic, "Add to queue") { luna.queue(song) }
        }
        action(
            if (liked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
            if (liked) "Remove from liked songs" else "Like",
        ) { Library.setLiked(song, !liked) }
        ActionRow(Icons.AutoMirrored.Rounded.PlaylistAdd, "Add to playlist") { onStep(Step.PLAYLISTS) }
        menu.playlistId?.let { id -> action(Icons.Rounded.RemoveCircleOutline, "Remove from this playlist") {
            Library.removeFromPlaylist(id, song.id)
            luna.say("Removed from the playlist") { Library.addToPlaylist(id, song) }
        } }
        when (download?.state) {
            null -> action(Icons.Rounded.Download, "Download") { Downloads.add(context, song) }
            SongDownload.State.DONE -> action(Icons.Rounded.DeleteOutline, "Remove download") { Downloads.remove(context, song.id) }
            SongDownload.State.FAILED -> {
                action(Icons.Rounded.Refresh, "Retry download") { Downloads.add(context, song) }
                action(Icons.Rounded.DeleteOutline, "Remove download") { Downloads.remove(context, song.id) }
            }
            else -> action(Icons.Rounded.Close, "Cancel download") { Downloads.remove(context, song.id) }
        }
        song.artistId?.let { id ->
            action(Icons.Rounded.Person, "Go to artist") { luna.open(Page.Details(Collection(id, song.artist, "Artist", null, Collection.Kind.ARTIST))) }
        }
        song.albumId?.let { id ->
            action(Icons.Rounded.Album, "Go to album") { luna.open(Page.Details(Collection(id, "", song.artist, song.artwork, Collection.Kind.ALBUM))) }
        }
        action(Icons.Rounded.Share, "Share") {
            val link = Intent(Intent.ACTION_SEND).setType("text/plain")
                .putExtra(Intent.EXTRA_TEXT, "${song.title} by ${song.artist}\nhttps://music.youtube.com/watch?v=${song.id}")
            context.startActivity(Intent.createChooser(link, null))
        }
        ActionRow(Icons.Rounded.Build, "Fix song") { onStep(Step.FIX) }
        if (fixed) action(Icons.AutoMirrored.Rounded.Undo, "Use original version") { applyFix(context, player?.player, song, download, null) }
        Spacer(Modifier.height(Space.medium))
    }
}

@Composable
fun ActionRow(icon: ImageVector, text: String, onClick: () -> Unit) =
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = Space.edge, vertical = Space.large), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = Night.lilac)
        Text(text, Modifier.padding(start = Space.large), style = MaterialTheme.typography.bodyLarge)
    }

@Composable
private fun PickPlaylist(song: Song, onClose: () -> Unit) {
    val playlists by Library.playlists.collectAsStateWithLifecycle()
    var naming by remember { mutableStateOf(false) }
    LazyColumn(Modifier.navigationBarsPadding()) {
        item { ActionRow(Icons.Rounded.Add, "New playlist") { naming = true } }
        items(playlists, key = { it.id }) { playlist ->
            val there = playlist.songs.any { it.id == song.id }
            ActionRow(if (there) Icons.Rounded.Check else Icons.AutoMirrored.Rounded.QueueMusic, playlist.name + if (there) " (already added)" else "") {
                Library.addToPlaylist(playlist.id, song)
                onClose()
            }
        }
    }
    if (naming) NameDialog("New playlist", "", "Create", { naming = false }) {
        Library.createPlaylist(it, listOf(song))
        onClose()
    }
}

/** Other versions of a song to play in its place. The listener picks, because a wrong guess could be a cover or a live take. */
@Composable
private fun PickVersion(song: Song, onClose: () -> Unit) {
    val context = LocalContext.current
    val player = LocalLuna.current.player?.player
    val fix = BrokenSongs.fixes.collectAsStateWithLifecycle().value[song.id]
    val download = Downloads.songs.collectAsStateWithLifecycle().value[song.id]
    Text("Pick the version to play instead", Modifier.padding(Space.edge), style = MaterialTheme.typography.titleLarge)
    when (val found = rememberLoaded("versions of ${song.id}") { YouTube.searchSongs("${song.title} ${song.artist}") }) {
        is Loaded.Loading -> SongRowsPlaceholder(4)
        is Loaded.Failed -> LoadFailed(found)
        is Loaded.Done -> LazyColumn(Modifier.navigationBarsPadding()) {
            items(found.value.filter { it.id != song.id && it.id != fix }, key = { it.id }) { version ->
                Row(
                    Modifier.fillMaxWidth().clickable { applyFix(context, player, song, download, version.id); onClose() }
                        .padding(horizontal = Space.edge, vertical = Space.small),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Cover(version.artwork, ROW_COVER)
                    Column(Modifier.padding(start = Space.medium), Arrangement.spacedBy(Space.tiny)) {
                        Text(version.title, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge)
                        Text(version.artist, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, color = Night.quiet)
                    }
                }
            }
        }
    }
}

/** Saves the fix, then rebuilds everything that still has the old address: the queue and any download. */
private fun applyFix(context: Context, player: androidx.media3.common.Player?, song: Song, download: SongDownload?, videoId: String?) {
    BrokenSongs.fix(song.id, videoId)
    if (player != null) {
        val playing = player.currentMediaItem?.mediaId == song.id
        for (index in 0 until player.mediaItemCount) {
            val item = player.getMediaItemAt(index)
            if (item.mediaId == song.id) player.replaceMediaItem(index, item.withAddress())
        }
        if (playing) {
            player.prepare()
            player.play()
        }
    }
    if (download != null) {
        Downloads.remove(context, song.id)
        Downloads.add(context, song)
    }
}
