package app.luna.player

import androidx.compose.material3.AlertDialog
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.ListAlt
import androidx.compose.material.icons.automirrored.rounded.Login
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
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

/** The rows on the settings page, in order. A new one needs a line here and its page in [SettingsCategoryScreen]. */
enum class SettingsCategory(val group: String, val icon: ImageVector, val title: String, val about: String) {
    ACCOUNT("Account", Icons.Rounded.AccountCircle, "YouTube Music", "Sign in and bring your music over"),
    APPEARANCE("Interface", Icons.Rounded.Palette, "Appearance", "Mini player, colours, animation and lyrics size"),
    SOUND("Playback", Icons.Rounded.GraphicEq, "Sound", "Quality and loudness"),
    MIXING("Playback", Icons.Rounded.Shuffle, "Between songs", "Auto Mix and crossfade"),
    PLAYER("Playback", Icons.Rounded.PlayCircle, "Player", "Broken songs, lyrics, and playing after you close Luna"),
    SUGGESTIONS("Content", Icons.Rounded.AutoAwesome, "Suggestions", "What Home and similar songs can show"),
    UPDATES("App", Icons.Rounded.SystemUpdate, "Updates", "Your version, and checking for a new one"),
    ABOUT("App", Icons.Rounded.Info, "About Luna", "Source code, licence and problem reports"),
}

@Composable
fun SettingsScreen() = SettingsPage("Settings") {
    val luna = LocalLuna.current
    SettingsCategory.entries.groupBy { it.group }.forEach { (group, categories) ->
        Text(group, Modifier.padding(start = Space.edge, top = Space.wide, bottom = Space.small), style = MaterialTheme.typography.labelLarge, color = Night.lilac)
        categories.forEach { category ->
            SettingRow(category.icon, category.title, category.about, { luna.open(Page.SettingsPart(category)) }) {
                Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = Night.quiet)
            }
        }
    }
}

@Composable
fun SettingsCategoryScreen(category: SettingsCategory) = SettingsPage(category.title) {
    val luna = LocalLuna.current
    val links = LocalUriHandler.current
    val now by Settings.now.collectAsStateWithLifecycle()
    when (category) {
        SettingsCategory.ACCOUNT -> {
            AccountSettings()
            val context = LocalContext.current
            SettingRow(Icons.Rounded.Link, "Open links in Luna", "Add YouTube links in Android's settings. Sharing a link to Luna always works", { Links.openSettings(context) })
        }
        SettingsCategory.APPEARANCE -> {
            Named("Mini player") { MiniStyles(luna.player, now.miniPlayer) { Settings.change(now.copy(miniPlayer = it)) } }
            Choice("Player colours", colours, now.coverColours) { Settings.change(now.copy(coverColours = it)) }
            SwitchRow(Icons.Rounded.Grain, "Mix animation", "The old cover drifts off in grains while two songs mix", now.mixAnimation) { Settings.change(now.copy(mixAnimation = it)) }
            Choice("Lyrics text size", mapOf(LyricsSize.NORMAL to "Normal", LyricsSize.LARGE to "Large"), now.lyricsSize) { Settings.change(now.copy(lyricsSize = it)) }
        }
        SettingsCategory.SOUND -> {
            Choice("Streaming", qualities, now.streaming) { Settings.change(now.copy(streaming = it)) }
            Choice("Downloads", qualities, now.downloading) { Settings.change(now.copy(downloading = it)) }
            SwitchRow(Icons.Rounded.VolumeDown, "Even loudness", "Turns loud songs down, so you don't have to between songs", now.evenLoudness) { Settings.change(now.copy(evenLoudness = it)) }
        }
        SettingsCategory.MIXING -> {
            Transitions(now)
            SettingRow(Icons.Rounded.Troubleshoot, "Audio check", "Shows what went wrong between two songs", { luna.open(Page.AudioCheck) }) {
                Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = Night.quiet)
            }
        }
        SettingsCategory.PLAYER -> {
            SwitchRow(Icons.Rounded.SkipNext, "Skip broken songs", "Move on when a song won't play", now.autoSkip) { Settings.change(now.copy(autoSkip = it)) }
            SwitchRow(Icons.Rounded.PlayCircle, "Keep running when closed", "Music and downloads carry on after you swipe Luna away", now.runWhenClosed) { Settings.change(now.copy(runWhenClosed = it)) }
            SwitchRow(Icons.Rounded.Lyrics, "More lyrics from LRCLIB", "Used when YouTube Music has none. LRCLIB sees the title and artist of songs whose lyrics you open", now.lrclib) { Settings.change(now.copy(lrclib = it)) }
        }
        SettingsCategory.SUGGESTIONS -> {
            SwitchRow(Icons.Rounded.Search, "Search suggestions", "Sends what you type to YouTube before you press search", now.suggestSearches) { Settings.change(now.copy(suggestSearches = it)) }
            SwitchRow(Icons.Rounded.FilterAlt, "Leave out AI songs", "Keeps known AI artists out of Home and similar songs", now.hideAi) { Settings.change(now.copy(hideAi = it)) }
            SettingRow(Icons.AutoMirrored.Rounded.ListAlt, "AI artist list", "From Ammit, with data from Soul Over AI and loved.music (CC BY 4.0) and others", { links.openUri("https://github.com/AnasuryaNalinkanth/Luna-Revamp/blob/main/app/src/main/res/raw/ai_artists.txt") })
        }
        SettingsCategory.UPDATES -> UpdateSettings()
        SettingsCategory.ABOUT -> {
            LastCrash()
            SettingRow(Icons.Rounded.BugReport, "Share a report", "What Luna did lately. You see all of it first", { luna.open(Page.Report) }) {
                Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = Night.quiet)
            }
            SettingRow(Icons.Rounded.Code, "Source code", "Luna is free software under the GPL-3.0", { links.openUri("https://github.com/AnasuryaNalinkanth/Luna-Revamp") })
        }
    }
}

/** Only there after a crash. Nothing is sent unless the listener shares it. */
@Composable
private fun LastCrash() {
    val context = LocalContext.current
    val luna = LocalLuna.current
    var there by remember { mutableStateOf(Crashes.last(context) != null) }
    if (!there) return
    SettingRow(Icons.Rounded.ReportProblem, "Luna ran into a problem", "Tap to see the report. Sharing it helps to fix it", { luna.open(Page.Report) }) {
        IconAction(Icons.Rounded.Close, "Delete the report", { Crashes.forget(context); there = false })
    }
}

@Composable
private fun UpdateSettings() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var checked by remember { mutableStateOf("Luna ${Updates.version(context)}") }
    SettingRow(Icons.Rounded.SystemUpdate, "Check for updates", checked, {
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
}

@Composable
private fun SettingsPage(title: String, content: @Composable ColumnScope.() -> Unit) = Column(Modifier.fillMaxSize()) {
    BackBar()
    Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = Space.wide)) {
        Text(title, Modifier.padding(start = Space.edge, end = Space.edge, bottom = Space.large), style = MaterialTheme.typography.headlineLarge)
        content()
    }
}

private val qualities = mapOf(AudioQuality.LOW to "Save data", AudioQuality.AUTO to "Auto", AudioQuality.HIGH to "Best")
private val colours = mapOf(true to "Cover", false to "Luna purple")
private val transitions = mapOf(Transition.OFF to "Off", Transition.CROSSFADE to "Crossfade", Transition.MIX to "Auto Mix")

@Composable
private fun AccountSettings() {
    val luna = LocalLuna.current
    val account by Account.state.collectAsStateWithLifecycle()
    val profile by Account.profile.collectAsStateWithLifecycle()
    var leaving by remember { mutableStateOf(false) }
    Row(Modifier.padding(start = Space.edge, end = Space.edge, bottom = Space.small), Arrangement.spacedBy(Space.large), Alignment.CenterVertically) {
        Avatar(64.dp)
        Column(verticalArrangement = Arrangement.spacedBy(Space.tiny)) {
            Text(if (account == Account.State.SignedOut) "Not signed in" else profile?.name ?: "Signed in", style = MaterialTheme.typography.titleLarge)
            Text("YouTube Music", style = MaterialTheme.typography.bodySmall, color = Night.quiet)
        }
    }
    when (val now = account) {
        Account.State.SignedOut -> SettingRow(Icons.AutoMirrored.Rounded.Login, "Sign in", "Copy your likes, albums and playlists into Luna", { luna.open(Page.SignIn) })
        is Account.State.Importing -> SettingRow(Icons.Rounded.Sync, "Bringing in your music", now.step, {}) { CircularProgressIndicator(Modifier.size(24.dp)) }
        is Account.State.SignedIn -> SettingRow(Icons.Rounded.Sync, "Refresh your music", now.about, Account::import)
    }
    if (account != Account.State.SignedOut) SettingRow(Icons.AutoMirrored.Rounded.Logout, "Sign out", "Forgets the sign-in", { leaving = true })
    if (leaving) AlertDialog(
        onDismissRequest = { leaving = false },
        confirmButton = { DialogButton("Keep") { leaving = false; Account.signOut() } },
        dismissButton = { DialogButton("Remove") { leaving = false; Account.signOut(removeMusic = true) } },
        title = { Text("Keep your copied music?") },
        text = { Text("Luna can keep the likes, albums, artists and playlists it copied, or remove them. Songs you added to a copied playlist go with it. Downloads stay, and nothing changes in YouTube Music.") },
    )
}

@Composable
private fun Transitions(now: Settings.Values) {
    Choice("When a song ends", transitions, now.transition) { Settings.change(now.copy(transition = it)) }
    if (now.transition == Transition.MIX) Text(
        "Mixes like a DJ: matches the tempo, lines up the bars and swaps the bass, or echoes out when two tempos are too far apart. When it isn't sure two songs fit, it does less: a shorter mix, a crossfade, or nothing for songs that end or start softly. Albums play as they are. Uses some extra data to listen ahead.",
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

/** A setting too wide for a row, under its name. */
@Composable
private fun Named(title: String, setting: @Composable () -> Unit) = Column(Modifier.padding(horizontal = Space.edge, vertical = Space.medium)) {
    Text(title, Modifier.padding(bottom = Space.medium), style = MaterialTheme.typography.bodyLarge)
    setting()
}

@Composable
private fun <T> Choice(title: String, names: Map<T, String>, chosen: T, onChoose: (T) -> Unit) = Named(title) {
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
        names.entries.forEachIndexed { index, (value, name) ->
            SegmentedButton(value == chosen, { onChoose(value) }, SegmentedButtonDefaults.itemShape(index, names.size)) { Text(name, maxLines = 1) }
        }
    }
}

@Composable
private fun SwitchRow(icon: ImageVector, title: String, text: String, on: Boolean, onChange: (Boolean) -> Unit) =
    SettingRow(icon, title, text, {}, Modifier.toggleable(on, role = Role.Switch, onValueChange = onChange)) { Switch(on, null) }

@Composable
private fun SettingRow(icon: ImageVector, title: String, text: String, onClick: () -> Unit, tap: Modifier = Modifier.clickable(onClick = onClick), end: @Composable () -> Unit = {}) =
    Row(Modifier.fillMaxWidth().then(tap).padding(horizontal = Space.edge, vertical = Space.medium), Arrangement.spacedBy(Space.large), Alignment.CenterVertically) {
        Icon(icon, null, tint = Night.lilac)
        Column(Modifier.weight(1f), Arrangement.spacedBy(Space.tiny)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(text, style = MaterialTheme.typography.bodySmall, color = Night.quiet)
        }
        end()
    }
