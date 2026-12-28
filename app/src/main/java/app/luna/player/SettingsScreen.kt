package app.luna.player

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

@Composable
fun SettingsScreen() = Column(Modifier.fillMaxSize()) {
    BackBar()
    Column(Modifier.verticalScroll(rememberScrollState())) {
        Text("Settings", Modifier.padding(start = 20.dp, bottom = 8.dp), style = MaterialTheme.typography.headlineLarge)
        SectionTitle("Playback")
        val autoSkip by BrokenSongs.autoSkip.collectAsStateWithLifecycle()
        SwitchRow("Skip broken songs", "Move on when a song won't play", autoSkip, BrokenSongs::setAutoSkip)
    }
}

@Composable
private fun SwitchRow(title: String, text: String, on: Boolean, onChange: (Boolean) -> Unit) =
    Row(Modifier.fillMaxWidth().clickable { onChange(!on) }.padding(horizontal = 20.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 16.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(text, style = MaterialTheme.typography.bodySmall, color = Night.quiet)
        }
        Switch(on, null)
    }
