package app.luna.player

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.horizontalScroll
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
    val start = remember(songs) { songs?.let { (old, new) -> saved.custom ?: CustomMix.first(old, new) } }
    when {
        heard is Loaded.Failed -> Column { BackBar(); LoadFailed(heard) }
        heard is Loaded.Loading -> Column {
            BackBar()
            Message(Icons.Rounded.GraphicEq, "Listening to both songs", "Luna is finding the beats and bars. This happens once for each song.")
            LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 40.dp), Night.lilac, Night.deepPurple)
        }
        songs == null -> Column { BackBar(); Message(Icons.Rounded.GraphicEq, "Too long to mix here", "Songs over 12 minutes can't be mixed by hand yet.") }
        start == null -> Column { BackBar(); Message(Icons.Rounded.GraphicEq, "Too short to mix here", "One of these songs is too short for even two bars.") }
        else -> Editor(page, songs.first, songs.second, start, saved.style == Handover.Style.CUSTOM) { mix ->
            val seconds = (mix.lengthMs / 1000).roundToInt().coerceIn(1, 12)
            Library.setMix(playlist.id, playlist.mix.with(page.old, page.new, Handover(Handover.Style.CUSTOM, seconds, mix)))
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
    fun change(to: CustomMix) { draft = lunaJson.encodeToString(to) }
    val changed = mix != start
    var leaving by remember { mutableStateOf(false) }
    var making by remember { mutableStateOf(true) }
    var problem by remember { mutableStateOf<String?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    var playing by remember { mutableStateOf(false) }
    var ready by remember { mutableStateOf<CustomMix?>(null) } // what the preview is playing

    // Its own player, so trying things out leaves the queue alone. Android pauses the queue while this one plays.
    val preview = remember {
        ExoPlayer.Builder(context).build().apply {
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
    Column {
        Row(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconAction(Icons.Rounded.Close, "Close", { if (changed) leaving = true else luna.back() }, tint = Night.moon)
            Text("Custom mix", Modifier.weight(1f).padding(start = 8.dp), style = MaterialTheme.typography.titleLarge)
            DialogButton("Save", changed || !inUse) { onSave(mix) }
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
            val playhead = rememberPlayhead(preview, playing)
            Lane(page.old, old, mix, mix.outMs, mix.speed, 1f, mix.volume.old, mix.eq.oldBass, mix.eq.oldTreble, playhead) { change(mix.copy(outMs = it).fitted(old, new)) }
            Lane(page.new, new, mix, mix.inMs, 1f, 0f, mix.volume.new, mix.eq.newBass, mix.eq.newTreble, playhead) { change(mix.copy(inMs = it).fitted(old, new)) }
            mix.warning(old, new)?.let { Text(it, Modifier.padding(horizontal = 20.dp, vertical = 6.dp), Night.quiet, style = MaterialTheme.typography.bodySmall) }
            Row(Modifier.padding(horizontal = 20.dp, vertical = 10.dp), Arrangement.spacedBy(16.dp), Alignment.CenterVertically) {
                FilledIconButton({ if (playing) preview.pause() else preview.play() }, Modifier.size(56.dp), ready != null) {
                    Icon(if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, if (playing) "Pause preview" else "Hear this mix", Modifier.size(32.dp))
                }
                val failure = problem
                if (making) CircularProgressIndicator(Modifier.size(20.dp), Night.lilac, 2.dp)
                Text(
                    if (making) "Mixing" else failure ?: "Drag a song to move it by bars. The arrows move it by one beat.",
                    Modifier.weight(1f), Night.quiet, style = MaterialTheme.typography.bodySmall,
                )
                if (failure != null) DialogButton("Try again") { attempt++ }
            }
            Choices("Length", CustomMix.LENGTHS.filter { mix.copy(bars = it).fits(old, new) }, mix.bars, { "$it bars" }) { change(mix.copy(bars = it).fitted(old, new)) }
            Choices("Preset", CustomMix.Preset.entries, mix.preset, { it.title }) { change(mix.with(it)) }
            Choices("Volume", CustomMix.Volume.entries, mix.volume, { it.title }) { change(mix.copy(volume = it)) }
            Choices("EQ", CustomMix.Eq.entries, mix.eq, { it.title }) { change(mix.copy(eq = it)) }
            Choices("Filter", CustomMix.Filter.entries, mix.filter, { it.title }) { change(mix.copy(filter = it)) }
        }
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
private fun rememberPlayhead(preview: Player, playing: Boolean): State<Double> {
    val at = remember { mutableDoubleStateOf(-AROUND_MS) }
    LaunchedEffect(preview, playing) {
        do {
            withFrameNanos { at.doubleValue = preview.currentPosition - AROUND_MS }
        } while (playing)
    }
    return at
}

/** One song along the time of the mix. [at] is where in the song the mix starts, and dragging changes it. [before] is how loud it is until then. */
@Composable
private fun Lane(
    song: Song, wave: Wave, mix: CustomMix, at: Double, speed: Float, before: Float, volume: (Float) -> Float, noBass: (Float) -> Float, noTreble: (Float) -> Float,
    playhead: State<Double>, onMove: (Double) -> Unit,
) {
    val touch = LocalHapticFeedback.current
    val beats = wave.beatsAt(at)
    var width by remember { mutableIntStateOf(1) }
    var pulled by remember { mutableFloatStateOf(0f) }
    val view = mix.lengthMs * 1.5
    val move by rememberUpdatedState(onMove)
    val place by rememberUpdatedState(at)
    val bar by rememberUpdatedState(beats.periodMs * 4)
    val msPerPixel by rememberUpdatedState(view * speed / width)
    Row(Modifier.padding(start = 20.dp, end = 8.dp, top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(song.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelLarge)
            Text("${beats.bpm.roundToInt()} BPM, from ${clock(at)}", style = MaterialTheme.typography.bodySmall, color = Night.quiet)
        }
        IconAction(Icons.Rounded.ChevronLeft, "Start ${song.title} a beat earlier", { onMove(at - beats.periodMs) })
        IconAction(Icons.Rounded.ChevronRight, "Start ${song.title} a beat later", { onMove(at + beats.periodMs) })
    }
    val drag = rememberDraggableState { pulled += it }
    Canvas(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp).height(104.dp).clip(RoundedCornerShape(12.dp)).background(Night.card)
            .semantics { contentDescription = "${song.title}, mixing from ${clock(at)}" }
            .draggable(drag, Orientation.Horizontal, onDragStopped = {
                // By whole bars, so songs lined up with the arrows stay that way even where the bar lines are a wrong guess.
                move(place - (pulled * msPerPixel / bar).roundToInt() * bar)
                pulled = 0f
                touch.performHapticFeedback(HapticFeedbackType.LongPress)
            }),
    ) {
        width = size.width.toInt().coerceAtLeast(1)
        val left = -mix.lengthMs * 0.25
        val from = at - pulled * view * speed / size.width
        fun x(ms: Double) = ((ms - left) / view * size.width).toFloat()
        drawRect(Night.raised, Offset(x(0.0), 0f), Size(x(mix.lengthMs) - x(0.0), size.height))
        bars(wave, mix, from, speed, left, view, before, volume, noBass, noTreble)
        // Bar lines, with fainter ones for the beats between them.
        var beat = ceil((from + left * speed - beats.firstMs) / beats.periodMs).toInt()
        while (true) {
            val place = x((beats.firstMs + beat * beats.periodMs - from) / speed)
            if (place > size.width) break
            val first = beat.mod(4) == 0
            if (first || mix.bars <= 8) drawLine(Night.moon.copy(alpha = if (first) 0.4f else 0.12f), Offset(place, 0f), Offset(place, size.height), 1.dp.toPx())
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

@Composable
private fun <T> Choices(title: String, all: List<T>, chosen: T?, name: (T) -> String, onChoose: (T) -> Unit) {
    Text(title, Modifier.padding(start = 20.dp, top = 10.dp), style = MaterialTheme.typography.labelLarge, color = Night.quiet)
    Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 20.dp), Arrangement.spacedBy(8.dp)) {
        all.forEach { one ->
            FilterChip(
                one == chosen, { onChoose(one) }, { Text(name(one)) },
                colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Night.purple, selectedLabelColor = Night.moon),
            )
        }
    }
}

private fun clock(ms: Double) = (ms / 1000).toInt().let { "%d:%02d".format(it / 60, it % 60) }
