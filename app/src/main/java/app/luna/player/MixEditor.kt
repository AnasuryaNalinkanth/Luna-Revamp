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
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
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
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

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
        else -> Editor(page, songs.first, songs.second, start, saved.style == Handover.Style.CUSTOM, { playlist.clash(page, it) }) { mix ->
            val seconds = (mix.lengthMs / 1000).roundToInt().coerceIn(1, 12)
            Library.changeMix(playlist.id) { it.with(page.old, page.new, Handover(Handover.Style.CUSTOM, seconds, mix, aligned = true)) }
            luna.back()
        }
    }
}

/** What to know when a mix the listener made for the song before or after leaves too little room for this one. That one is never moved for it. */
private fun Playlist.clash(page: Page.MixEditor, draft: CustomMix): String? {
    val at = songs.indices.find { songs[it].id == page.old.id && songs.getOrNull(it + 1)?.id == page.new.id } ?: return null
    val now = mix.with(page.old, page.new, Handover(Handover.Style.CUSTOM, custom = draft))
    val (before, after) = songs.getOrNull(at - 1) to songs.getOrNull(at + 2)
    return when {
        before != null && !now.leavesRoom(before, page.old, page.new) -> "This starts too soon after the mix into ${page.old.title}, so it would be left out. Start it later in ${page.old.title}."
        after != null && !now.leavesRoom(page.old, page.new, after) -> "This ends too close to the next mix, out of ${page.new.title}, so that one would be left out. Make this one shorter, or start ${page.new.title} earlier."
        else -> null
    }
}

@OptIn(UnstableApi::class)
@Composable
private fun Editor(page: Page.MixEditor, old: Wave, new: Wave, start: CustomMix, inUse: Boolean, clash: (CustomMix) -> String?, onSave: (CustomMix) -> Unit) {
    val luna = LocalLuna.current
    val context = LocalContext.current
    var draft by rememberSaveable { mutableStateOf(lunaJson.encodeToString(start)) }
    val mix = remember(draft) { lunaJson.decodeFromString<CustomMix>(draft) }
    /** Every change keeps both songs on the same beat of their bars, except for moving one by beats. */
    fun change(to: CustomMix) { draft = lunaJson.encodeToString(to.fitted(old, new, mix.beats(old, new))) }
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
                    val at = if (ready?.lengthMs == wanted.lengthMs) preview.currentPosition else (wanted.leadMs - AROUND_MS).toLong() // not all of the old song alone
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
    var picked by rememberSaveable { mutableStateOf<Part?>(null) }
    BackHandler(picked != null) { picked = null }
    val songs: @Composable ColumnScope.() -> Unit = {
        val playhead = rememberPlayhead(preview, playing, ready?.leadMs ?: AROUND_MS)
        MixedSong(page.old, mix.outMs, { mix.movedByBeats(old, new, true, it) }) { draft = lunaJson.encodeToString(it) }
        Box {
            Column(Modifier.drawBehind { mixArea(mix) }) {
                Lane(page.old, old, mix, mix.outMs, mix.speed, true, picked, { mix.copy(outMs = it).fitted(old, new, mix.beats(old, new)).outMs }) { change(mix.copy(outMs = it)) }
                Lane(page.new, new, mix, mix.inMs, 1f, false, picked, { mix.copy(inMs = it).fitted(old, new, mix.beats(old, new)).inMs }) { change(mix.copy(inMs = it)) }
            }
            // By itself, so that the songs aren't drawn again for every frame it moves.
            Canvas(Modifier.matchParentSize()) {
                x(playhead.value, mix).let { if (it in 0f..size.width) drawLine(Night.moon, Offset(it, 0f), Offset(it, size.height), 2.dp.toPx(), StrokeCap.Round) }
            }
        }
        // off grid: half of the length button's height, so it sits on the edge of the mix
        Lengths(mix, CustomMix.LENGTHS.filter { mix.copy(bars = it).fits(old, new) }, Modifier.align(Alignment.CenterHorizontally).offset(y = (-24).dp)) { change(mix.copy(bars = it)) }
        MixedSong(page.new, mix.inMs, { mix.movedByBeats(old, new, false, it) }, Modifier.offset(y = (-24).dp)) { draft = lunaJson.encodeToString(it) } // off grid: closes the gap the button left
    }
    val choices: @Composable () -> Unit = {
        when (picked) {
            Part.VOLUME -> Options(Part.VOLUME, CustomMix.Volume.entries, mix.volume, { it.title }, { picked = null }) { change(mix.copy(volume = it)) }
            Part.BASS -> Options(Part.BASS, CustomMix.Swap.entries, mix.bass, { it.title }, { picked = null }) { change(mix.copy(bass = it)) }
            Part.TREBLE -> Options(Part.TREBLE, CustomMix.Swap.entries, mix.treble, { it.title }, { picked = null }) { change(mix.copy(treble = it)) }
            Part.EFFECT -> Options(Part.EFFECT, CustomMix.Filter.entries, mix.filter, { it.title }, { picked = null }) { change(mix.copy(filter = it)) }
            null -> {
                Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = Space.edge), Arrangement.spacedBy(Space.small)) {
                    CustomMix.Preset.entries.forEach { Choice(it.title, it == mix.preset) { change(mix.with(it)) } }
                }
                val about = mix.preset?.about ?: "Your own settings."
                val clash = clash(mix)
                Text(clash ?: mix.warning(old, new) ?: if (changed) about else "$about Drag either song to move it by bars.", Modifier.padding(horizontal = Space.edge, vertical = Space.small), if (clash != null) Night.warning else Night.quiet, style = MaterialTheme.typography.bodySmall)
                Part.entries.forEach { PartRow(it, it.chosen(mix)) { picked = it } }
            }
        }
    }
    Column {
        Row(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = Space.small, vertical = Space.tiny), verticalAlignment = Alignment.CenterVertically) {
            IconAction(Icons.Rounded.Close, "Close", { if (changed) leaving = true else luna.back() }, tint = Night.moon)
            Text("Custom mix", Modifier.weight(1f).padding(start = Space.tiny), style = MaterialTheme.typography.titleLarge)
            if (auto != null) DialogButton("Reset", auto != mix) { draft = lunaJson.encodeToString(auto) }
        }
        BoxWithConstraints(Modifier.weight(1f)) {
            // The songs stay in sight while a choice changes them, unless that leaves too little room for the choices.
            if (maxHeight >= 560.dp) Column {
                songs()
                Column(Modifier.weight(1f).verticalScroll(key(picked) { rememberScrollState() })) { choices() }
            } else Column(Modifier.verticalScroll(rememberScrollState())) { songs(); choices() }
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

/** What a mix changes, each with its own line. Bass and treble have the same colours in the songs, so a line and what it changes belong together. */
private enum class Part(val title: String, val color: Color, val chosen: (CustomMix) -> String) {
    VOLUME("Volume", Color(0xFF8FD0FF), { it.volume.title }),
    BASS("Bass", Color(0xFFF0705C), { it.bass.title }),
    TREBLE("Treble", Color(0xFFFFE6C6), { it.treble.title }),
    EFFECT("Effect", Color(0xFFB9F08C), { it.filter.title }),
}

private val MIDDLE = Color(0xFF7E4590)

/** A quarter of the mix is also shown on each side of it. */
private const val SHOWN = 1.5
private val CustomMix.leftMs get() = -lengthMs * (SHOWN - 1) / 2
private fun DrawScope.x(ms: Double, mix: CustomMix) = ((ms - mix.leftMs) / (mix.lengthMs * SHOWN) * size.width).toFloat()

/** Behind both songs: where they mix, and its bars. Both songs are always locked onto these. */
private fun DrawScope.mixArea(mix: CustomMix) {
    val (from, to) = x(0.0, mix) to x(mix.lengthMs, mix)
    drawRoundRect(Night.card, Offset(from, 0f), Size(to - from, size.height), CornerRadius(Corner.large.toPx()))
    for (bar in 1 until mix.bars) {
        val at = from + (to - from) * bar / mix.bars
        drawLine(if (bar * 2 == mix.bars) Night.deepPurple else Night.raised, Offset(at, 0f), Offset(at, size.height), 1.dp.toPx())
    }
}

/** One song along the time of the mix. [at] is where in the song the mix starts, and dragging changes it, a bar at a time. */
@Composable
private fun Lane(song: Song, wave: Wave, mix: CustomMix, at: Double, speed: Float, old: Boolean, picked: Part?, snap: (Double) -> Double, onMove: (Double) -> Unit) {
    val touch = LocalHapticFeedback.current
    var width by remember { mutableIntStateOf(1) }
    var pulled by remember { mutableFloatStateOf(0f) }
    /** The bar nearest to where the finger has pulled the song. */
    fun snapped() = if (pulled == 0f) at else snap(at - pulled * mix.lengthMs * SHOWN * speed / width)
    val move by rememberUpdatedState(onMove)
    val place by rememberUpdatedState(::snapped)
    // Slides from bar to bar instead of jumping.
    val shown by animateFloatAsState(snapped().toFloat(), spring(stiffness = Spring.StiffnessMedium), label = "place")
    val drag = rememberDraggableState {
        val was = place()
        pulled += it
        if (place() != was) touch.performHapticFeedback(HapticFeedbackType.SegmentTick)
    }
    Canvas(
        Modifier.fillMaxWidth().height(112.dp).onSizeChanged { width = it.width.coerceAtLeast(1) }
            .semantics { contentDescription = "${song.title}, mixing from ${clock(snapped())}. Drag to move it by bars." }
            .draggable(drag, Orientation.Horizontal, onDragStopped = {
                val to = place()
                pulled = 0f
                move(to)
            }),
    ) {
        sound(wave, mix, shown.toDouble(), speed, old)
        // The one being changed is drawn last, over the others.
        for (part in Part.entries.reversed().sortedBy { it == picked }) line(part, mix, old)?.let { path ->
            val alpha = if (picked == null || part == picked) 1f else 0.2f
            if (alpha == 1f) drawPath(path, Night.sky, 0.6f, Stroke(5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)) // apart from the same colour in the song
            drawPath(path, part.color, alpha, Stroke((if (part == picked) 3 else 2).dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }
}

/** Bass, middle and treble as one smooth shape over each other. What the mix takes away is drawn smaller, and a song that can't be heard yet or any more is faint. */
private fun DrawScope.sound(wave: Wave, mix: CustomMix, from: Double, speed: Float, old: Boolean) {
    val step = 1.dp.toPx()
    val count = (size.width / step).toInt() + 2
    val columns = mix.lengthMs * SHOWN * speed / Wave.COLUMN_MS / count
    fun loudness(level: ByteArray) = FloatArray(count) { i ->
        val at = (from + mix.leftMs * speed) / Wave.COLUMN_MS + i * columns
        val most = (floor(at - columns).toInt()..ceil(at + columns).toInt()).maxOf { level.getOrElse(it) { 0 }.toInt() } / 100f
        most * sqrt(most) // quiet and loud further apart, or a loud song is one solid block
    }
    val progress = FloatArray(count) { ((it * step - x(0.0, mix)) / (x(mix.lengthMs, mix) - x(0.0, mix))) }
    val volume = if (old) mix.volume.old else mix.volume.new
    val bass = if (old) mix.bass.old else mix.bass.new
    val treble = if (old) mix.treble.old else mix.treble.new
    fun band(level: ByteArray, height: Float, taken: (Float) -> Float): Path {
        val loud = loudness(level)
        val heights = FloatArray(count) { i ->
            val smooth = (loud[maxOf(0, i - 1)] + 2 * loud[i] + loud[minOf(count - 1, i + 1)]) / 4
            val heard = if (progress[i] < 0) (if (old) 1f else 0.5f) else if (progress[i] > 1) (if (old) 0.5f else 1f) else volume(progress[i])
            maxOf(0.5.dp.toPx(), smooth * height * heard * (1 - 0.9f * taken(progress[i].coerceIn(0f, 1f))) * size.height * 0.44f)
        }
        return Path().apply {
            moveTo(0f, center.y - heights[0])
            for (i in 1 until count) lineTo(i * step, center.y - heights[i])
            for (i in count - 1 downTo 0) lineTo(i * step, center.y + heights[i])
            close()
        }
    }
    val bands = listOf(band(wave.bass, 1f, bass) to Part.BASS.color, band(wave.middle, 0.68f) { 0f } to MIDDLE, band(wave.treble, 0.36f, treble) to Part.TREBLE.color)
    val edge = x(if (old) mix.lengthMs else 0.0, mix)
    clipRect(if (old) 0f else edge, 0f, if (old) edge else size.width) { bands.forEach { (shape, color) -> drawPath(shape, color) } }
    clipRect(if (old) edge else 0f, 0f, if (old) size.width else edge) { bands.forEach { (shape, color) -> drawPath(shape, color, 0.22f) } }
}

/** How a [part] of one song goes through the mix, or null when the mix leaves it alone. Up is more of it, and an effect that does nothing is in the middle. */
private fun DrawScope.line(part: Part, mix: CustomMix, old: Boolean): Path? {
    val level: (Float) -> Float = when (part) {
        Part.VOLUME -> if (old) mix.volume.old else mix.volume.new
        Part.BASS -> if (mix.bass == CustomMix.Swap.NONE) return null else (if (old) mix.bass.old else mix.bass.new).let { taken -> { 1 - taken(it) } }
        Part.TREBLE -> if (mix.treble == CustomMix.Swap.NONE) return null else (if (old) mix.treble.old else mix.treble.new).let { taken -> { 1 - taken(it) } }
        Part.EFFECT -> {
            val knob = if (old) mix.filter.old else mix.filter.new
            // Each echo is quieter than the last, from halfway on.
            if (mix.filter == CustomMix.Filter.ECHO && old) { at -> if (at < 0.5f) 0f else 0.6f.pow(floor((at - 0.5f) * mix.bars * 4)) * (1 - at) * 2 }
            else if (knob(0f) == knob(1f)) return null
            else { at -> (1 + knob(at)) / 2 }
        }
    }
    // Lines at the same level lie side by side.
    val inset = Space.tiny.toPx() * (part.ordinal + 1)
    fun y(level: Float) = inset + (1 - level) * (size.height - 2 * inset)
    val (from, to) = x(0.0, mix) to x(mix.lengthMs, mix)
    return Path().apply {
        // The volume is what the songs join and leave with, so its jumps there show too.
        moveTo(from, y(if (part == Part.VOLUME) (if (old) 1f else 0f) else level(0f)))
        for (i in 0..200) lineTo(from + (to - from) * i / 200, y(level(i / 200f)))
        if (part == Part.VOLUME) lineTo(to, y(if (old) 0f else 1f))
    }
}

/** A song in the mix and where the mix starts in it. The arrows move it by single beats, for when Luna guessed the bars wrong. */
@Composable
private fun MixedSong(song: Song, at: Double, moved: (Int) -> CustomMix?, modifier: Modifier = Modifier, onMove: (CustomMix) -> Unit) =
    Row(modifier.padding(start = Space.edge, end = Space.small).padding(vertical = Space.small), verticalAlignment = Alignment.CenterVertically) {
        Cover(song.artwork, 48.dp)
        Column(Modifier.weight(1f).padding(horizontal = Space.medium)) {
            Text(song.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
            Text(song.artist, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, color = Night.quiet)
        }
        val (earlier, later) = moved(-1) to moved(1)
        IconAction(Icons.Rounded.ChevronLeft, "Start ${song.title} a beat earlier", { earlier?.let(onMove) }, enabled = earlier != null)
        Text(clock(at), Modifier.widthIn(min = 32.dp), Night.quiet, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodySmall)
        IconAction(Icons.Rounded.ChevronRight, "Start ${song.title} a beat later", { later?.let(onMove) }, enabled = later != null)
    }

/** How long the mix is, on the edge of it. */
@Composable
private fun Lengths(mix: CustomMix, all: List<Int>, modifier: Modifier, onChoose: (Int) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box(modifier) {
        FilledTonalButton({ open = true }, Modifier.height(48.dp), contentPadding = PaddingValues(start = Space.large, end = Space.medium)) {
            Text("${mix.bars} bars", style = MaterialTheme.typography.labelLarge)
            Icon(Icons.Rounded.ExpandMore, "Change the length", Modifier.padding(start = Space.tiny).size(20.dp))
        }
        DropdownMenu(open, { open = false }) {
            all.forEach { bars ->
                DropdownMenuItem({ Text("$bars bars, ${(mix.copy(bars = bars).lengthMs / 1000).roundToInt()} seconds") }, { open = false; onChoose(bars) }, trailingIcon = { if (bars == mix.bars) Icon(Icons.Rounded.Check, "Chosen") })
            }
        }
    }
}

@Composable
private fun Tick(part: Part) = Box(Modifier.padding(end = Space.medium).size(4.dp, 20.dp).background(part.color, CircleShape))

/** Tapping it shows what else [part] can do, and brings its line forward. */
@Composable
private fun PartRow(part: Part, chosen: String, onClick: () -> Unit) =
    Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick).heightIn(min = 48.dp).padding(horizontal = Space.edge), verticalAlignment = Alignment.CenterVertically) {
        Tick(part)
        Text(part.title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
        Text(chosen, color = Night.quiet, style = MaterialTheme.typography.bodyMedium)
        Icon(Icons.Rounded.ExpandMore, null, Modifier.padding(start = Space.small).size(20.dp), Night.quiet)
    }

@Composable
private fun <T> Options(part: Part, all: List<T>, chosen: T, name: (T) -> String, onClose: () -> Unit, onChoose: (T) -> Unit) =
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(Corner.large)).background(Night.card).padding(bottom = Space.small)) {
        Row(Modifier.padding(start = Space.edge, end = Space.small, top = Space.small), verticalAlignment = Alignment.CenterVertically) {
            Tick(part)
            Text(part.title, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
            IconAction(Icons.Rounded.Close, "Back to all settings", onClose)
        }
        all.forEach { one ->
            Row(Modifier.fillMaxWidth().selectable(one == chosen, role = Role.RadioButton) { onChoose(one) }.heightIn(min = 48.dp).padding(horizontal = Space.edge), verticalAlignment = Alignment.CenterVertically) {
                Text(name(one), Modifier.weight(1f), if (one == chosen) Night.moon else Night.quiet, style = MaterialTheme.typography.bodyLarge)
                if (one == chosen) Icon(Icons.Rounded.Check, null, tint = part.color)
            }
        }
    }

private fun clock(ms: Double) = (ms / 1000).toInt().coerceAtLeast(0).let { "%d:%02d".format(it / 60, it % 60) }
