package app.luna.player

import android.content.Intent
import android.text.format.DateUtils
import android.util.Log
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

@Composable
private fun rememberChanges(): List<Change>? {
    val count by AudioCheck.changes.collectAsStateWithLifecycle()
    return produceState<List<Change>?>(null, count) { value = AudioCheck.all() }.value
}

/** The latest changes of songs, for finding out what a strange sound between two of them was. */
@Composable
fun AudioCheckScreen() = Column(Modifier.fillMaxSize()) {
    val luna = LocalLuna.current
    val now by Settings.now.collectAsStateWithLifecycle()
    val changes = rememberChanges()
    fun switch() = Settings.change(now.copy(checkAudio = !now.checkAudio))
    BackBar()
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = LocalDock.current)) {
        item {
            Text("Audio check", Modifier.padding(horizontal = Space.edge), style = MaterialTheme.typography.headlineLarge)
            Row(Modifier.fillMaxWidth().clickable(role = Role.Switch, onClick = ::switch).padding(horizontal = Space.edge, vertical = Space.large), Arrangement.spacedBy(Space.large), Alignment.CenterVertically) {
                Column(Modifier.weight(1f), Arrangement.spacedBy(Space.tiny)) {
                    Text("Watch the next songs", style = MaterialTheme.typography.bodyLarge)
                    Text("Notes what Luna does each time one song follows another. Uses a little more battery while it's on.", style = MaterialTheme.typography.bodySmall, color = Night.quiet)
                }
                Switch(now.checkAudio, null)
            }
        }
        if (changes?.isEmpty() == true) item {
            Message(
                Icons.Rounded.GraphicEq, "Nothing to look at yet",
                if (now.checkAudio) "Let one song run into the next. It shows up here a few seconds later." else "Switch this on, then let one song run into the next.",
            )
        }
        if (!changes.isNullOrEmpty()) item { SectionTitle("Latest changes of songs") }
        items(changes.orEmpty(), { it.at }) { change ->
            Column(Modifier.fillMaxWidth().clickable { luna.open(Page.ChangeOfSongs(change.at)) }.padding(horizontal = Space.edge, vertical = Space.medium), Arrangement.spacedBy(Space.tiny)) {
                Text("${change.old.title} to ${change.new.title}", maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge)
                Text("${change.kind()}, ${DateUtils.getRelativeTimeSpanString(change.at)}", style = MaterialTheme.typography.bodySmall, color = Night.quiet)
            }
        }
    }
}

private fun Change.kind() = if (mix != null) "Mix" else if (blended) "Crossfade" else "No blend"

/** The sound of one change of songs, with what looks wrong in it marked. */
@Composable
fun ChangeScreen(at: Long) = Column(Modifier.fillMaxSize()) {
    val context = LocalContext.current
    val change = rememberChanges()?.let { all -> all.find { it.at == at } }
    var attempt by remember { mutableIntStateOf(0) }
    var checked by remember { mutableStateOf<Checked?>(null) }
    var failure by remember { mutableStateOf<Exception?>(null) }
    // Not kept with the other pages, because the sound takes much memory.
    LaunchedEffect(change?.at, attempt) {
        if (change == null || checked != null) return@LaunchedEffect
        failure = null
        try {
            checked = AudioCheck.check(change)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("LunaMix", "Could not check a change of songs: ${e.message}")
            failure = e
        }
    }
    val done = checked
    val error = failure
    BackBar {
        if (done != null) IconAction(Icons.Rounded.Share, "Share report", {
            val report = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, done.report("Luna ${Updates.version(context)}"))
            context.startActivity(Intent.createChooser(report, null))
        }, tint = Night.moon)
    }
    when {
        error != null -> LoadFailed(Loaded.Failed(isConnectionFailure(error)) { attempt++ })
        done == null -> {
            Message(Icons.Rounded.GraphicEq, "Checking the sound", "Luna is reading both songs again to see what was played.")
            LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = Space.edge), Night.lilac, Night.deepPurple)
        }
        else -> Result(done)
    }
}

@Composable
private fun Result(checked: Checked) {
    var centre by remember { mutableDoubleStateOf(checked.findings.firstOrNull()?.run { ms + minOf(lengthMs, CLOSE_MS) / 2 } ?: (checked.lengthMs / 2)) }
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    LazyColumn(Modifier.fillMaxSize(), list, contentPadding = PaddingValues(bottom = LocalDock.current)) {
        item {
            Column(Modifier.padding(horizontal = Space.edge), Arrangement.spacedBy(Space.tiny)) {
                Text(if (checked.findings.isEmpty()) "Nothing looks wrong" else if (checked.findings.size == 1) "1 thing to look at" else "${checked.findings.size} things to look at", style = MaterialTheme.typography.headlineSmall)
                Text("${checked.change.kind()} from ${checked.change.old.title} to ${checked.change.new.title}", color = Night.quiet, style = MaterialTheme.typography.bodySmall)
            }
            Caption("All of it, ${(checked.lengthMs / 1000).roundToInt()} seconds. Tap or drag to look closer.")
            Whole(checked, centre) { centre = it.coerceIn(0.0, checked.lengthMs) }
            Caption("One second around ${seconds(centre)}")
            Close(checked, centre)
            FlowRow(Modifier.padding(horizontal = Space.edge).padding(top = Space.medium), Arrangement.spacedBy(Space.large), Arrangement.spacedBy(Space.small)) {
                Piece.Source.entries.filter { source -> checked.pieces.any { it.loud && it.source == source } }.forEach { Legend(it.colour, it.title) }
                if (checked.findings.isNotEmpty()) Legend(Night.warning, "To look at")
            }
        }
        if (checked.findings.isNotEmpty()) item { SectionTitle("What stands out") }
        items(checked.findings) { found ->
            Column(
                Modifier.fillMaxWidth().clickable(onClickLabel = "Look closer") {
                    centre = found.ms + minOf(found.lengthMs, CLOSE_MS) / 2
                    scope.launch { list.animateScrollToItem(0) }
                }.padding(horizontal = Space.edge, vertical = Space.medium),
                Arrangement.spacedBy(Space.tiny),
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(Space.small)) {
                    Text(if (found.sure) found.kind.title else "Maybe: ${found.kind.title.lowercase()}", Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                    Text(seconds(found.ms), style = MaterialTheme.typography.bodySmall, color = Night.quiet)
                }
                Text(found.about, style = MaterialTheme.typography.bodySmall, color = Night.quiet)
            }
        }
        item {
            SectionTitle("What this can't show")
            Text(
                "This is what Luna told the phone to play, not a recording. It can't show stutters from Bluetooth or a busy phone, clicks when a player starts or stops, or voices and keys that clash. Distortion that is already in a song isn't marked.",
                Modifier.padding(horizontal = Space.edge), style = MaterialTheme.typography.bodySmall, color = Night.quiet,
            )
        }
    }
}

private const val CLOSE_MS = 1000.0

private val Piece.Source.title get() = when (this) { Piece.Source.OLD -> "First song"; Piece.Source.MIX -> "Mix"; Piece.Source.NEW -> "Next song" }
private val Piece.Source?.colour get() = when (this) { Piece.Source.OLD -> Night.moon; Piece.Source.MIX -> Night.purple; Piece.Source.NEW -> Night.lilac; null -> Night.quiet }

@Composable
private fun Caption(text: String) = Text(text, Modifier.padding(horizontal = Space.edge).padding(top = Space.large, bottom = Space.small), Night.quiet, style = MaterialTheme.typography.bodySmall)

@Composable
private fun Legend(colour: Color, text: String) = Row(horizontalArrangement = Arrangement.spacedBy(Space.small), verticalAlignment = Alignment.CenterVertically) {
    Box(Modifier.size(12.dp).background(colour, CircleShape))
    Text(text, style = MaterialTheme.typography.bodySmall, color = Night.quiet)
}

private fun Modifier.wave() = fillMaxWidth().padding(horizontal = Space.edge).height(96.dp).clip(RoundedCornerShape(Corner.large)).background(Night.card)

@Composable
private fun Whole(checked: Checked, centre: Double, onMove: (Double) -> Unit) = Canvas(
    Modifier.wave().semantics { contentDescription = "The whole change of songs, with ${checked.findings.size} places marked" }
        .pointerInput(checked) { detectTapGestures { onMove(it.x / size.width * checked.lengthMs) } }
        .pointerInput(checked) { detectHorizontalDragGestures { change, _ -> onMove(change.position.x / size.width * checked.lengthMs) } },
) {
    fun x(ms: Double) = (ms / checked.lengthMs * size.width).toFloat()
    drawRect(Night.raised, Offset(x(centre - CLOSE_MS / 2), 0f), Size(x(CLOSE_MS), size.height))
    checked.findings.forEach { drawRect(Night.warning, Offset(x(it.ms), 0f), Size(x(it.lengthMs).coerceAtLeast(2.dp.toPx()), size.height), alpha = if (it.sure) 0.5f else 0.25f) }
    val step = 3.dp.toPx()
    val columns = (size.width / step).toInt()
    for (column in 0 until columns) {
        val from = column * checked.peaks.size / columns
        val loud = (from until ((column + 1) * checked.peaks.size / columns).coerceAtLeast(from + 1)).maxOf { checked.peaks[it] }
        val height = (loud.coerceAtMost(1f) * size.height * 0.94f).coerceAtLeast(1f)
        drawRect(checked.source(from * 10.0 + 5).colour, Offset(column * step, (size.height - height) / 2), Size(step * 0.7f, height))
    }
}

@Composable
private fun Close(checked: Checked, centre: Double) = Canvas(Modifier.wave().semantics { contentDescription = "One second of sound around ${seconds(centre)}" }) {
    val left = centre - CLOSE_MS / 2
    fun x(ms: Double) = ((ms - left) / CLOSE_MS * size.width).toFloat()
    checked.findings.filter { it.ms + it.lengthMs > left && it.ms < left + CLOSE_MS }.forEach {
        val from = x(it.ms).coerceAtLeast(0f)
        drawRect(Night.warning, Offset(from, 0f), Size((x(it.ms + it.lengthMs).coerceAtMost(size.width) - from).coerceAtLeast(2.dp.toPx()), size.height), alpha = if (it.sure) 0.5f else 0.25f)
    }
    val frames = checked.sound.size / 2
    for (column in 0 until size.width.toInt()) {
        val from = ((left + column / size.width * CLOSE_MS) * checked.rate / 1000).toInt()
        val to = ((left + (column + 1) / size.width * CLOSE_MS) * checked.rate / 1000).toInt()
        if (from < 0 || to >= frames) continue
        var low = 1f
        var high = -1f
        for (frame in from..to) for (side in 0..1) checked.sound[frame * 2 + side].let { low = minOf(low, it); high = maxOf(high, it) }
        fun y(level: Float) = size.height / 2 - level.coerceIn(-1f, 1f) * size.height * 0.47f
        drawLine(checked.source(from * 1000.0 / checked.rate).colour, Offset(column.toFloat(), y(high)), Offset(column.toFloat(), y(low) + 1), 1f)
    }
}
