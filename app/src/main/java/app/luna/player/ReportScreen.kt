package app.luna.player

import android.content.Intent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Shows exactly what would be shared. Nothing leaves the phone until the listener shares it themselves. */
@Composable
fun ReportScreen() {
    val context = LocalContext.current
    var names by rememberSaveable { mutableStateOf(false) }
    val report by produceState<String?>(null) { value = withContext(Dispatchers.IO) { Crashes.report(context) } }
    val text = remember(report, names) { report?.let { if (names) withSongs(it) else withoutSongs(it) } }
    Column(Modifier.fillMaxSize()) {
        BackBar()
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = Space.edge, end = Space.edge, bottom = LocalDock.current)) {
            item {
                Text("Share a report", style = MaterialTheme.typography.headlineLarge)
                Text(
                    "This is all of it. Your account, searches, links and playlist names are never in it. Nothing is sent until you share it.",
                    Modifier.padding(top = Space.small), style = MaterialTheme.typography.bodyMedium, color = Night.quiet,
                )
                Row(
                    Modifier.fillMaxWidth().toggleable(names, role = Role.Checkbox) { names = it }.padding(vertical = Space.medium),
                    Arrangement.spacedBy(Space.medium), Alignment.CenterVertically,
                ) {
                    Checkbox(names, null)
                    Column(Modifier.weight(1f), Arrangement.spacedBy(Space.tiny)) {
                        Text("Say which songs", style = MaterialTheme.typography.bodyLarge)
                        Text("Otherwise they are called song 1, song 2 and so on", style = MaterialTheme.typography.bodySmall, color = Night.quiet)
                    }
                }
                Button({
                    context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), null))
                }, Modifier.fillMaxWidth().padding(bottom = Space.large), enabled = text != null) { Text("Share") }
            }
            items(text.orEmpty().lines()) { Text(it, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace) }
        }
    }
}
