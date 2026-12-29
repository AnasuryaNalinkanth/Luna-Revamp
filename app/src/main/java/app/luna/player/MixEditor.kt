package app.luna.player

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlin.math.ceil
import kotlin.math.roundToInt

/** Both songs as heard by [Waves]. Null when they are too long to listen to. */
private class Heard(val songs: Pair<Wave, Wave>?)

/** What Auto Mix would do, or a plain start for songs it would only fade. */
private fun suggested(old: Wave, new: Wave) = autoMix(old, new) ?: CustomMix.first(old, new)

/** Where a transition is made by hand. Everything here is a draft: the playlist only changes with Save. */
@Composable
fun MixEditorScreen(page: Page.MixEditor) {
    val luna = LocalLuna.current
    val playlists by Library.playlists.collectAsState()
    val playlist = playlists.find { it.id == page.playlist } ?: return
    val heard = rememberLoaded(Triple("waves", Waves.key(page.old.id), Waves.key(page.new.id))) {
        try {
            Heard(Waves.of(page.old.id) to Waves.of(page.new.id))
        } catch (e: Waves.TooLong) {
            Heard(null)
        }
    }
    val songs = (heard as? Loaded.Done)?.value?.songs
    val saved = playlist.mix.between(page.old, page.new)
    val start = remember(songs) { songs?.let { (old, new) -> (if (saved.misheard) saved.custom?.aligned(old, new) else saved.custom) ?: suggested(old, new) } }
    LaunchedEffect(songs) { if (songs != null && saved.misheard) Library.alignMix(playlist.id, page.old, page.new, songs) }
    when {
        heard is Loaded.Failed -> Column { BackBar(); LoadFailed(heard) }
        heard is Loaded.Loading -> Column {
            BackBar()
            Message(Icons.Rounded.GraphicEq, "Listening to both songs", "Luna is finding the beats and bars. This happens once for each song.")
            LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = Space.edge), Night.lilac, Night.deepPurple)
        }
        songs == null -> Column { BackBar(); Message(Icons.Rounded.GraphicEq, "Too long to mix here", "Songs over 12 minutes can't be mixed by hand yet.") }
        start == null -> Column { BackBar(); Message(Icons.Rounded.GraphicEq, "Too short to mix here", "One of these songs is too short for even two bars.") }
        else -> Editor(page, songs.first, songs.second, start, saved.style == Handover.Style.CUSTOM) { mix ->
            val seconds = (mix.lengthMs / 1000).roundToInt().coerceIn(1, 12)
            Library.setMix(playlist.id, playlist.mix.with(page.old, page.new, Handover(Handover.Style.CUSTOM, seconds, mix, aligned = true)))
            luna.back()
        }
    }
}

@OptIn(UnstableApi::class)
@Composable
private fun Editor(page: Page.MixEditor, old: Wave, new: Wave, start: CustomMix, inUse: Boolean, onSave: (CustomMix) -> Unit) {
    val luna = LocalLuna.current
    val context = LocalContext.current
    var draft by rememberSaveable { mutableStateOf(lunaJson.encodeToString(start)) }
    val mix = remember(draft) { lunaJson.decodeFromString<CustomMix>(draft) }
    /** Every change keeps both songs on the same beat of their bars, except for moving one by beats. */
    fun change(to: CustomMix, beats: Pair<Int, Int> = mix.beats(old, new)) { draft = lunaJson.encodeToString(to.fitted(old, new, beats)) }
    val auto = remember(old, new) { suggested(old, new) }
    val changed = mix != start
    var leaving by remember { mutableStateOf(false) }
    var making by remember { mutableStateOf(true) }
    var problem by remember { mutableStateOf<String?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    var playing by remember { mutableStateOf(false) }
    var ready by remember { mutableStateOf<CustomMix?>(null) } // what the preview is playing

    // Its own player, so trying things out leaves the queue alone. Android pauses the queue while this one plays.
    val preview = remember {
        ExoPlayer.Builder(context).experimentalSetDynamicSchedulingEnabled(false).build().apply {
            setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), true)
            setHandleAudioBecomingNoisy(true)
            repeatMode = Player.REPEAT_MODE_ONE
            addListener(object : Player.Listener {
                override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) { playing = playWhenReady }
            })
        }
    }
    DisposableEffect(preview) { onDispose { preview.release() } }
    LifecycleStartEffect(preview) { onStopOrDispose { preview.pause() } }

    LaunchedEffect(attempt) {
        val bench = MixBench(page.old.id, page.new.id)
        try {
            snapshotFlow { draft }.collectLatest { json ->
                making = true
                problem = null
                delay(250) // more changes often follow right away
                val wanted = lunaJson.decodeFromString<CustomMix>(json)
                try {
                    val file = runInterruptible(Dispatchers.IO) { bench.clip(wanted) }
                    val at = if (ready?.lengthMs == wanted.lengthMs) preview.currentPosition else 0
                    preview.setMediaItem(MediaItem.fromUri(Uri.fromFile(file)), at)
                    preview.prepare()
                    ready = wanted
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    problem = if (isConnectionFailure(e)) "You're offline, so this mix can't be played yet." else "Luna couldn't make this mix."
                }
                making = false
            }
        } finally {
            withContext(NonCancellable + Dispatchers.IO) { bench.close() }
        }
    }

    BackHandler(changed) { leaving = true }
    var tuning by rememberSaveable { mutableStateOf(start.preset == null) }
    Column {
        Row(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = Space.small, vertical = Space.tiny), verticalAlignment = Alignment.CenterVertically) {
            IconAction(Icons.Rounded.Close, "Close", { if (changed) leaving = true else luna.back() }, tint = Night.moon)
            Text("Custom mix", Modifier.weight(1f).padding(start = Space.tiny), style = MaterialTheme.typography.titleLarge)
            if (auto != null) DialogButton("Reset", auto != mix) { draft = lunaJson.encodeToString(auto) }
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(bottom = Space.wide)) {
            val playhead = rememberPlayhead(preview, playing, ready?.leadMs ?: AROUND_MS)
            Lane("Ends with", page.old, old, mix, mix.outMs, mix.speed, 1f, mix.volume.old, mix.eq.oldBass, mix.eq.oldTreble, playhead, 0.0, { mix.copy(outMs = it).fitted(old, new, mix.beats(old, new)).outMs }) { change(mix.copy(outMs = it)) }
            Lane("Starts with", page.new, new, mix, mix.inMs, 1f, 0f, mix.volume.new, mix.eq.newBass, mix.eq.newTreble, playhead, mix.entryMs, { mix.copy(inMs = it).fitted(old, new, mix.beats(old, new)).inMs }) { change(mix.copy(inMs = it)) }
            Text(mix.warning(old, new) ?: "Drag either song. It locks onto the bars.", Modifier.padding(horizontal = Space.edge).padding(top = Space.small), Night.quiet, style = MaterialTheme.typography.bodySmall)
            Choices("Style", CustomMix.Preset.entries, mix.preset, { it.title }) { change(mix.with(it)) }
            Text(mix.preset?.about ?: "Your own settings.", Modifier.padding(horizontal = Space.edge).padding(top = Space.small), Night.quiet, style = MaterialTheme.typography.bodySmall)
            Choices("Length: ${(mix.lengthMs / 1000).roundToInt()} seconds", CustomMix.LENGTHS.filter { mix.copy(bars = it).fits(old, new) }, mix.bars, { "$it bars" }) { change(mix.copy(bars = it)) }
            Row(
                Modifier.fillMaxWidth().padding(top = Space.small).clickable(onClickLabel = if (tuning) "Hide" else "Show", role = Role.Button) { tuning = !tuning }.padding(horizontal = Space.edge, vertical = Space.large),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Fine-tune", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                Icon(if (tuning) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, null, tint = Night.lilac)
            }
            if (tuning) {
                Nudge(page.old, mix.outBeats(old)) { mix.copy(outMs = mix.outMs + it).run { change(this, beats(old, new)) } }
                Nudge(page.new, mix.inBeats(new)) { mix.copy(inMs = mix.inMs + it).run { change(this, beats(old, new)) } }
                Choices("Volume", CustomMix.Volume.entries, mix.volume, { it.title }) { change(mix.copy(volume = it)) }
                Choices("EQ", CustomMix.Eq.entries, mix.eq, { it.title }) { change(mix.copy(eq = it)) }
                Choices("Effect", CustomMix.Filter.entries, mix.filter, { it.title }) { change(mix.copy(filter = it)) }
            }
        }
        // Outside the scrolling part, so a change can be heard and kept from anywhere.
        Row(Modifier.align(Alignment.CenterHorizontally).widthIn(max = 560.dp).fillMaxWidth().padding(horizontal = Space.edge, vertical = Space.small), Arrangement.spacedBy(Space.small), Alignment.CenterVertically) {
            val failure = problem
            FilledTonalButton({ if (failure != null) attempt++ else if (playing) preview.pause() else preview.play() }, Modifier.weight(1f).height(52.dp), failure != null || ready != null) {
                if (making) CircularProgressIndicator(Modifier.size(20.dp), Night.lilac, 2.dp)
                else Icon(if (failure != null) Icons.Rounded.Refresh else if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, null)
                Text(if (making) "Mixing" else if (failure != null) "Retry" else if (playing) "Pause" else "Hear it", Modifier.padding(start = Space.small), maxLines = 1)
            }
            Button({ onSave(mix) }, Modifier.weight(1f).height(52.dp), changed || !inUse) { Text(if (changed || !inUse) "Save" else "Saved") }
        }
        problem?.let { Text(it, Modifier.padding(horizontal = Space.edge).padding(bottom = Space.small), Night.warning, style = MaterialTheme.typography.bodySmall) }
    }
    if (leaving) AlertDialog(
        onDismissRequest = { leaving = false },
        confirmButton = { DialogButton("Discard") { leaving = false; luna.back() } },
        dismissButton = { DialogButton("Keep editing") { leaving = false } },
        title = { Text("Discard your changes?") }, text = { Text("This mix hasn't been saved.") },
    )
}

/** Milliseconds since the mix began, negative before it. Read it only while drawing, so nothing else is redone for it. */
@Composable
private fun rememberPlayhead(preview: Player, playing: Boolean, leadMs: Double): State<Double> {
    val at = remember { mutableDoubleStateOf(-leadMs) }
    LaunchedEffect(preview, playing, leadMs) {
        do {
            withFrameNanos { at.doubleValue = preview.currentPosition - leadMs }
        } while (playing)
    }
    return at
}

/** One song along the time of the mix. [at] is where in the song the mix starts, and dragging changes it, a bar at a time. [entryMs] is where the bars line up. [before] is how loud it is until then. */
@Composable
private fun Lane(
    part: String, song: Song, wave: Wave, mix: CustomMix, at: Double, speed: Float, before: Float, volume: (Float) -> Float, noBass: (Float) -> Float, noTreble: (Float) -> Float,
    playhead: State<Double>, entryMs: Double, snap: (Double) -> Double, onMove: (Double) -> Unit,
) {
    val touch = LocalHapticFeedback.current
    var width by remember { mutableIntStateOf(1) }
    var pulled by remember { mutableFloatStateOf(0f) }
    val view = mix.lengthMs * 1.5
    /** The bar nearest to where the finger has pulled the song. */
    fun snapped() = if (pulled == 0f) at else snap(at - pulled * view * speed / width)
    val move by rememberUpdatedState(onMove)
    val place by rememberUpdatedState(::snapped)
    // Slides from bar to bar instead of jumping.
    val shown by animateFloatAsState(snapped().toFloat(), spring(stiffness = Spring.StiffnessMedium), label = "place")
    Row(Modifier.padding(horizontal = Space.edge).padding(top = Space.large, bottom = Space.small), Arrangement.spacedBy(Space.small), Alignment.CenterVertically) {
        Text(part, style = MaterialTheme.typography.bodySmall, color = Night.quiet)
        Text(song.title, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelLarge)
        Text(clock(snapped()), style = MaterialTheme.typography.bodySmall, color = Night.quiet)
    }
    val drag = rememberDraggableState {
        val was = place()
        pulled += it
        if (place() != was) touch.performHapticFeedback(HapticFeedbackType.SegmentTick)
    }
    Canvas(
        Modifier.fillMaxWidth().padding(horizontal = Space.edge).height(88.dp).clip(RoundedCornerShape(Corner.large)).background(Night.card)
            .semantics { contentDescription = "${song.title}, mixing from ${clock(at)}" }
            .draggable(drag, Orientation.Horizontal, onDragStopped = {
                val to = place()
                pulled = 0f
                move(to)
            }),
    ) {
        width = size.width.toInt().coerceAtLeast(1)
        val left = -mix.lengthMs * 0.25
        val from = shown.toDouble()
        val beats = wave.beatsAt(snapped() + (entryMs + mix.lengthMs) / 2 * speed)
        val first = beats.beatOf(snapped() + entryMs) // the bar lines follow a song that was moved by beats, so dragging always locks onto a line
        fun x(ms: Double) = ((ms - left) / view * size.width).toFloat()
        drawRect(Night.raised, Offset(x(0.0), 0f), Size(x(mix.lengthMs) - x(0.0), size.height))
        bars(wave, mix, from, speed, left, view, before, volume, noBass, noTreble)
        // Bar lines, with fainter ones for the beats between them.
        var beat = ceil((from + left * speed - beats.firstMs) / beats.periodMs).toInt()
        while (true) {
            val place = x((beats.firstMs + beat * beats.periodMs - from) / speed)
            if (place > size.width) break
            val bar = beat.mod(4) == first
            if (bar || mix.bars <= 8) drawLine(Night.moon.copy(alpha = if (bar) 0.4f else 0.12f), Offset(place, 0f), Offset(place, size.height), 1.dp.toPx())
            beat++
        }
        val line = Path()
        for (i in 0..60) {
            val progress = i / 60f
            val y = size.height - 4.dp.toPx() - volume(progress) * (size.height - 8.dp.toPx())
            if (i == 0) line.moveTo(x(0.0), y) else line.lineTo(x(mix.lengthMs * progress), y)
        }
        drawPath(line, Night.moon, style = Stroke(2.dp.toPx()))
        x(playhead.value).let { if (it in 0f..size.width) drawLine(Night.warning, Offset(it, 0f), Offset(it, size.height), 2.dp.toPx()) }
    }
}

/** Bass, middle and treble over each other, from dark to light. What the mix takes away is drawn smaller or fainter. */
private fun DrawScope.bars(
    wave: Wave, mix: CustomMix, from: Double, speed: Float, left: Double, view: Double,
    before: Float, volume: (Float) -> Float, noBass: (Float) -> Float, noTreble: (Float) -> Float,
) {
    val step = 3.dp.toPx()
    var x = 0f
    while (x < size.width) {
        val ms = left + x / size.width * view
        val first = ((from + ms * speed) / Wave.COLUMN_MS).toInt()
        val last = ((from + (ms + step / size.width * view) * speed) / Wave.COLUMN_MS).toInt().coerceAtLeast(first + 1)
        val progress = (ms / mix.lengthMs).toFloat()
        val inside = progress.coerceIn(0f, 1f)
        fun loudest(level: ByteArray) = (first until last).maxOf { level.getOrElse(it) { 0 }.toInt() } / 100f
        val heard = if (progress < 0) before else if (progress > 1) 1 - before else volume(inside)
        fun draw(level: ByteArray, left: Float, color: androidx.compose.ui.graphics.Color) {
            val height = loudest(level) * left * size.height * 0.94f
            if (height > 0) drawRect(color, Offset(x, (size.height - height) / 2), Size(step * 0.7f, height), alpha = 0.25f + 0.75f * heard)
        }
        draw(wave.bass, 1 - noBass(inside), Night.purple)
        draw(wave.middle, 0.7f, Night.lilac)
        draw(wave.treble, 0.4f * (1 - noTreble(inside)), Night.moon)
        x += step
    }
}

/** Moves a song by single beats, for when Luna guessed the bars wrong. */
@Composable
private fun Nudge(song: Song, beats: Beats, onMove: (Double) -> Unit) =
    Row(Modifier.padding(start = Space.edge, end = Space.small), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(song.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelLarge)
            Text("${beats.bpm.roundToInt()} BPM, move by one beat", style = MaterialTheme.typography.bodySmall, color = Night.quiet)
        }
        IconAction(Icons.Rounded.ChevronLeft, "Start ${song.title} a beat earlier", { onMove(-beats.periodMs) }, tint = Night.moon)
        IconAction(Icons.Rounded.ChevronRight, "Start ${song.title} a beat later", { onMove(beats.periodMs) }, tint = Night.moon)
    }

@Composable
private fun <T> Choices(title: String, all: List<T>, chosen: T?, name: (T) -> String, onChoose: (T) -> Unit) {
    Text(title, Modifier.padding(horizontal = Space.edge).padding(top = Space.wide, bottom = Space.small), style = MaterialTheme.typography.labelLarge, color = Night.quiet)
    FlowRow(Modifier.padding(horizontal = Space.edge), Arrangement.spacedBy(Space.small), Arrangement.spacedBy(Space.small)) {
        all.forEach { one ->
            Choice(name(one), one == chosen) { onChoose(one) }
        }
    }
}

private fun clock(ms: Double) = (ms / 1000).toInt().coerceAtLeast(0).let { "%d:%02d".format(it / 60, it % 60) }
