package app.luna.player

import android.util.Log
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SearchOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

private val kinds = listOf(null to "Songs", Collection.Kind.ALBUM to "Albums", Collection.Kind.ARTIST to "Artists", Collection.Kind.PLAYLIST to "Playlists")

@Composable
fun SearchScreen() {
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    var text by rememberSaveable { mutableStateOf("") }
    var query by rememberSaveable { mutableStateOf("") }
    var kind by rememberSaveable { mutableStateOf<Collection.Kind?>(null) }
    val settings by Settings.now.collectAsStateWithLifecycle()
    fun search(words: String) {
        keyboard?.hide()
        focus.clearFocus()
        text = words
        query = words
        if (words.isNotEmpty()) Settings.change(settings.copy(searches = (listOf(words) + settings.searches).distinctBy { it.lowercase() }.take(12)))
    }
    // Focusable so focus lands here, not back in the search box, once a search is done.
    Column(Modifier.fillMaxSize().statusBarsPadding().focusable()) {
        Spacer(Modifier.height(Space.large))
        SearchField(text, "Songs, albums, artists", { text = it }, { text = ""; query = "" }) { search(text.trim()) }
        if (text.isBlank() && query.isEmpty() && settings.searches.isEmpty()) return@Column Message(Icons.Rounded.Search, "Find something to play", "Search for a song, album, artist or playlist.")
        val typed = text.trim()
        if (typed.isNotEmpty() && typed != query) return@Column Suggestions(typed, settings) { search(it) }
        if (query.isEmpty()) return@Column LazyColumn(contentPadding = PaddingValues(bottom = LocalDock.current)) {
            item {
                Row(Modifier.fillMaxWidth().padding(end = Space.small), Arrangement.SpaceBetween, Alignment.Bottom) {
                    SectionTitle("Recent searches")
                    DialogButton("Clear") { Settings.change(settings.copy(searches = emptyList())) }
                }
            }
            items(settings.searches) { ActionRow(Icons.Rounded.History, it) { search(it) } }
        }
        LazyRow(contentPadding = PaddingValues(horizontal = Space.edge, vertical = Space.medium), horizontalArrangement = Arrangement.spacedBy(Space.small)) {
            items(kinds) { (value, name) -> Choice(name, kind == value) { kind = value } }
        }
        val chosen = kind
        val found = rememberLoaded("search $chosen $query") { if (chosen == null) YouTube.searchSongs(query) else YouTube.search(query, chosen) }
        when (found) {
            is Loaded.Loading -> SongRowsPlaceholder(8)
            is Loaded.Failed -> LoadFailed(found)
            is Loaded.Done -> if (found.value.isEmpty()) {
                Message(Icons.Rounded.SearchOff, "Nothing found", "Check the spelling, or try another word.")
            } else {
                Results(found.value)
            }
        }
    }
}

/** The listener's own earlier searches first, then what YouTube Music suggests. Without an answer it only shows the first. */
@Composable
private fun Suggestions(typed: String, settings: Settings.Values, onPick: (String) -> Unit) {
    val answers = remember { mutableMapOf<String, List<String>>() } // so deleting a letter doesn't ask again
    // A new letter cancels the request for the last one, so an old answer can't replace a newer one.
    val suggested by produceState(emptyList<String>(), typed, settings.suggestSearches) {
        value = if (!settings.suggestSearches) emptyList() else answers[typed] ?: try {
            delay(200)
            YouTube.suggestions(typed).also { answers[typed] = it }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("LunaSearch", "No suggestions: ${e.javaClass.simpleName}")
            emptyList()
        }
    }
    val before = settings.searches.filter { it.contains(typed, ignoreCase = true) }.take(3)
    LazyColumn(contentPadding = PaddingValues(top = Space.small, bottom = LocalDock.current)) {
        items(before) { ActionRow(Icons.Rounded.History, it) { onPick(it) } }
        items(suggested.filter { words -> before.none { it.equals(words, ignoreCase = true) } }) { ActionRow(Icons.Rounded.Search, it) { onPick(it) } }
    }
}

/** Quiet until it is used, so it doesn't outshine what is on the page. The outline shows it is listening. */
@Composable
fun SearchField(text: String, hint: String, onChange: (String) -> Unit, onClear: () -> Unit, modifier: Modifier = Modifier, onSearch: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val edge by animateColorAsState(if (focused) Night.lilac else Color.Transparent, tween(150), label = "edge")
    BasicTextField(
        text, onChange,
        modifier.fillMaxWidth().padding(horizontal = Space.edge).onFocusChanged { focused = it.isFocused }.clip(CircleShape).background(Night.raised).border(2.dp, edge, CircleShape),
        textStyle = MaterialTheme.typography.bodyLarge.copy(color = Night.moon), singleLine = true, cursorBrush = SolidColor(Night.lilac),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search), keyboardActions = KeyboardActions(onSearch = { onSearch() }),
    ) { field ->
        Row(Modifier.heightIn(min = 52.dp).padding(start = Space.large, end = Space.tiny), Arrangement.spacedBy(Space.medium), Alignment.CenterVertically) {
            Icon(Icons.Rounded.Search, null, Modifier.size(24.dp), if (focused) Night.lilac else Night.quiet)
            Box(Modifier.weight(1f)) {
                if (text.isEmpty()) Text(hint, color = Night.quiet, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge)
                field()
            }
            if (text.isNotEmpty()) IconAction(Icons.Rounded.Close, "Clear", onClear)
        }
    }
}

@Composable
private fun Results(found: List<MusicItem>) {
    val luna = LocalLuna.current
    LazyColumn(contentPadding = PaddingValues(bottom = LocalDock.current)) {
        items(found) { item ->
            when (item) {
                // Playing one result starts a queue of similar songs, not the other search results.
                is Song -> SongRow(item, { luna.player?.play(listOf(item)) })
                is Collection -> CollectionRow(item)
            }
        }
    }
}

@Composable
fun CollectionRow(item: Collection) {
    val luna = LocalLuna.current
    Row(
        Modifier.fillMaxWidth().clickable { luna.open(Page.Details(item)) }.padding(horizontal = Space.edge, vertical = Space.small),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Cover(item.artwork, ROW_COVER, shape = if (item.kind == Collection.Kind.ARTIST) CircleShape else RoundedCornerShape(Corner.small))
        Column(Modifier.padding(start = Space.medium), Arrangement.spacedBy(Space.tiny)) {
            Text(item.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge)
            Text(item.subtitle, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, color = Night.quiet)
        }
    }
}
