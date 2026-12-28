package app.luna.player

import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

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
        Spacer(Modifier.height(16.dp))
        SearchField(text, "Songs, albums, artists", { text = it }, { text = ""; query = "" }) { search(text.trim()) }
        if (query.isEmpty() && settings.searches.isEmpty()) return@Column Message(Icons.Rounded.Search, "Find something to play", "Search for a song, album, artist or playlist.")
        if (query.isEmpty()) return@Column LazyColumn(contentPadding = PaddingValues(bottom = LocalDock.current)) {
            item {
                Row(Modifier.fillMaxWidth().padding(end = 12.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                    SectionTitle("Recent searches")
                    DialogButton("Clear") { Settings.change(settings.copy(searches = emptyList())) }
                }
            }
            items(settings.searches) { ActionRow(Icons.Rounded.History, it) { search(it) } }
        }
        LazyRow(contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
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

@Composable
fun SearchField(text: String, hint: String, onChange: (String) -> Unit, onClear: () -> Unit, onSearch: () -> Unit) = TextField(
    text, onChange, Modifier.fillMaxWidth().padding(horizontal = 20.dp),
    textStyle = MaterialTheme.typography.bodyLarge, placeholder = { Text(hint) }, singleLine = true, shape = CircleShape,
    leadingIcon = { Icon(Icons.Rounded.Search, null) },
    trailingIcon = { if (text.isNotEmpty()) IconAction(Icons.Rounded.Close, "Clear", onClear, tint = Night.sky) },
    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
    keyboardActions = KeyboardActions(onSearch = { onSearch() }),
    colors = TextFieldDefaults.colors(
        focusedContainerColor = Night.moon, unfocusedContainerColor = Night.moon, cursorColor = Night.purple,
        focusedTextColor = Night.sky, unfocusedTextColor = Night.sky, focusedPlaceholderColor = Night.deepPurple, unfocusedPlaceholderColor = Night.deepPurple,
        focusedLeadingIconColor = Night.sky, unfocusedLeadingIconColor = Night.sky,
        focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
    ),
)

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
        Modifier.fillMaxWidth().clickable { luna.open(Page.Details(item)) }.padding(horizontal = 20.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Cover(item.artwork, 60.dp, shape = if (item.kind == Collection.Kind.ARTIST) CircleShape else RoundedCornerShape(10.dp))
        Column(Modifier.padding(start = 14.dp)) {
            Text(item.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge)
            Text(item.subtitle, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, color = Night.quiet)
        }
    }
}
