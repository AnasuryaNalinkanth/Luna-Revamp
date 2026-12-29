package app.luna.player

import android.content.Intent
import android.os.Build
import androidx.compose.material3.AlertDialog
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.metrolist.innertubex.extraction.AudioQuality
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

@Composable
fun SettingsScreen() = Column(Modifier.fillMaxSize()) {
    val context = LocalContext.current
    val links = LocalUriHandler.current
    val scope = rememberCoroutineScope()
    val now by Settings.now.collectAsStateWithLifecycle()
    var checked by remember { mutableStateOf("Luna ${Updates.version(context)}") }
    BackBar()
    Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = Space.wide)) {
        Text("Account and settings", Modifier.padding(start = Space.edge), style = MaterialTheme.typography.headlineLarge)
        AccountSettings()
        SectionTitle("Sound")
        Quality("Streaming quality", now.streaming) { Settings.change(now.copy(streaming = it)) }
        Quality("Download quality", now.downloading) { Settings.change(now.copy(downloading = it)) }
        SectionTitle("Playback")
        Transitions(now)
        MixTimes()
        SettingRow("Keep running when closed", "Music and downloads carry on after you swipe Luna away", { Settings.change(now.copy(runWhenClosed = !now.runWhenClosed)) }) { Switch(now.runWhenClosed, null) }
        SettingRow("Skip broken songs", "Move on when a song won't play", { Settings.change(now.copy(autoSkip = !now.autoSkip)) }) { Switch(now.autoSkip, null) }
        SettingRow("Leave out AI songs", "Keeps known AI artists out of Home and similar songs", { Settings.change(now.copy(hideAi = !now.hideAi)) }) { Switch(now.hideAi, null) }
        SectionTitle("Mini player")
        MiniStyles(now.miniPlayer) { Settings.change(now.copy(miniPlayer = it)) }
        SectionTitle("About")
        SettingRow("Check for updates", checked, {
            scope.launch {
                checked = "Checking…"
                checked = try {
                    if (Updates.check(context)) "There's a new version" else "Luna ${Updates.version(context)} is the newest version"
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    "Couldn't reach GitHub. Try again later."
                }
            }
        })
        SettingRow("AI artist list", "From Ammit, with data from Soul Over AI and loved.music (CC BY 4.0) and others", { links.openUri("https://github.com/AnasuryaNalinkanth/Luna-Revamp/blob/main/app/src/main/res/raw/ai_artists.txt") })
        SettingRow("Source code", "Luna is free software under the GPL-3.0", { links.openUri("https://github.com/AnasuryaNalinkanth/Luna-Revamp") })
    }
}

@Composable
private fun AccountSettings() {
    val luna = LocalLuna.current
    val account by Account.state.collectAsStateWithLifecycle()
    val profile by Account.profile.collectAsStateWithLifecycle()
    var leaving by remember { mutableStateOf(false) }
    Row(Modifier.padding(start = Space.edge, end = Space.edge, top = Space.edge, bottom = Space.small), Arrangement.spacedBy(Space.large), Alignment.CenterVertically) {
        Avatar(64.dp)
        Column(verticalArrangement = Arrangement.spacedBy(Space.tiny)) {
            Text(if (account == Account.State.SignedOut) "Not signed in" else profile?.name ?: "Signed in", style = MaterialTheme.typography.titleLarge)
            Text("YouTube Music", style = MaterialTheme.typography.bodySmall, color = Night.quiet)
        }
    }
    when (val now = account) {
        Account.State.SignedOut -> SettingRow("Sign in", "Copy your likes, albums and playlists into Luna", { luna.open(Page.SignIn) })
        is Account.State.Importing -> SettingRow("Bringing in your music", now.step, {}) { CircularProgressIndicator(Modifier.size(24.dp)) }
        is Account.State.SignedIn -> SettingRow("Refresh your music", now.about, Account::import)
    }
    if (account != Account.State.SignedOut) SettingRow("Sign out", "Forgets the sign-in", { leaving = true })
    if (leaving) AlertDialog(
        onDismissRequest = { leaving = false },
        confirmButton = { DialogButton("Keep") { leaving = false; Account.signOut() } },
        dismissButton = { DialogButton("Remove") { leaving = false; Account.signOut(removeMusic = true) } },
        title = { Text("Keep your copied music?") },
        text = { Text("Luna can keep the likes, albums, artists and playlists it copied, or remove them. Songs you added to a copied playlist go with it. Downloads stay, and nothing changes in YouTube Music.") },
    )
}

/** How well the last mixes stayed on the beat on this phone. Shown once there is one to report. */
@Composable
private fun MixTimes() {
    val context = LocalContext.current
    val times by MixTiming.last.collectAsStateWithLifecycle()
    if (times.isNotEmpty()) SettingRow("Mix timing", "${summary(times)}. Tap to share the details.", {
        val text = "${summary(times)} on ${Build.MODEL}\n" + times.joinToString("\n") { "${it.worstMs} ms: ${it.songs}" }
        context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), null))
    })
}

@Composable
private fun Transitions(now: Settings.Values) {
    Choice("Between songs", listOf(Transition.OFF to "Off", Transition.CROSSFADE to "Crossfade", Transition.MIX to "Auto Mix"), now.transition) { Settings.change(now.copy(transition = it)) }
    if (now.transition == Transition.MIX) Text(
        "Lines up the beats when two songs have a similar tempo. Other songs get a plain crossfade, and albums play as they are.",
        Modifier.padding(horizontal = Space.edge), style = MaterialTheme.typography.bodySmall, color = Night.quiet,
    )
    if (now.transition != Transition.OFF) Column(Modifier.padding(start = Space.edge, end = Space.edge, top = Space.small)) {
        Text("${if (now.transition == Transition.MIX) "Crossfade other songs" else "Blend"} for ${now.crossfadeSeconds} seconds", style = MaterialTheme.typography.bodySmall, color = Night.quiet)
        Slider(
            now.crossfadeSeconds.toFloat(), { Settings.change(now.copy(crossfadeSeconds = it.roundToInt())) },
            Modifier.semantics { contentDescription = "Crossfade seconds" }, valueRange = 1f..12f, steps = 10,
        )
    }
}

@Composable
private fun Quality(title: String, chosen: AudioQuality, onChoose: (AudioQuality) -> Unit) =
    Choice(title, listOf(AudioQuality.LOW to "Save data", AudioQuality.AUTO to "Automatic", AudioQuality.HIGH to "Best"), chosen, onChoose)

@Composable
private fun <T> Choice(title: String, names: List<Pair<T, String>>, chosen: T, onChoose: (T) -> Unit) {
    Column(Modifier.padding(horizontal = Space.edge, vertical = Space.medium)) {
        Text(title, Modifier.padding(bottom = Space.medium), style = MaterialTheme.typography.bodyLarge)
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            names.forEachIndexed { index, (value, name) ->
                SegmentedButton(value == chosen, { onChoose(value) }, SegmentedButtonDefaults.itemShape(index, names.size)) { Text(name, maxLines = 1) }
            }
        }
    }
}

@Composable
private fun SettingRow(title: String, text: String, onClick: () -> Unit, end: @Composable () -> Unit = {}) =
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = Space.edge, vertical = Space.medium), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = Space.large), Arrangement.spacedBy(Space.tiny)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(text, style = MaterialTheme.typography.bodySmall, color = Night.quiet)
        }
        end()
    }
