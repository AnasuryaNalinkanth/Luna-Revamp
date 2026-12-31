package app.luna.player

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import kotlinx.serialization.Serializable
import kotlin.math.roundToInt

/**
 * The transitions of one playlist. Kept by pair of songs, so moving songs around never puts one between the wrong two.
 * A fixed song counts as another one, because a mix made for one recording starts in the wrong place in another.
 */
@Serializable
data class PlaylistMix(val on: Boolean = false, val pairs: Map<String, Handover> = emptyMap()) {
    fun between(old: Song, new: Song) = pairs[versions(old, new)]
        ?: pairs["${old.id}>${new.id}"]?.let { it.copy(style = if (it.style == Handover.Style.CUSTOM) Handover.Style.AUTO else it.style, custom = null) }
        ?: Handover()

    fun with(old: Song, new: Song, handover: Handover) = copy(pairs = pairs + (versions(old, new) to handover))

    /** Whether the mix from [a] into [b] is over in time for the one from [b] into [c]. Without that, the second is never played. */
    fun leavesRoom(a: Song, b: Song, c: Song): Boolean {
        fun made(old: Song, new: Song) = between(old, new).takeIf { it.style == Handover.Style.CUSTOM }?.custom
        return (made(a, b) ?: return true).leavesRoomFor(made(b, c) ?: return true)
    }

    /** The same mixes, with those kept by song only moved to the versions that play now. */
    fun byVersion() = copy(pairs = pairs.mapKeys { (songs, _) -> songs.split('>').joinToString(">") { Waves.key(it) } })

    private fun versions(old: Song, new: Song) = "${Waves.key(old.id)}>${Waves.key(new.id)}"

    /** Moves a mix made before [Handover.aligned] was kept onto the beat, once. */
    fun aligned(old: Song, new: Song, heard: Pair<Wave, Wave>): PlaylistMix {
        val handover = between(old, new)
        if (!handover.misheard) return this
        return with(old, new, handover.copy(custom = handover.custom?.aligned(heard.first, heard.second), aligned = true))
    }
}

/** How one song gives way to the next. [custom] stays when another style is chosen, so going back to it loses nothing. */
@Serializable
data class Handover(val style: Style = Style.AUTO, val seconds: Int = 6, val custom: CustomMix? = null, val aligned: Boolean = false) {
    /** True for a mix saved while songs were heard too early. [aligned] is only ever saved as true, so older mixes lack it. */
    val misheard get() = custom != null && !aligned

    enum class Style(val title: String, val about: String, val timed: Boolean = true) {
        AUTO("Auto", "Luna mixes them like a DJ, or fades when there's no clear beat", timed = false),
        CUSTOM("Custom", "Line up the two songs yourself", timed = false),
        FADE("Fade", "One fades out while the other fades in"),
        OVERLAP("Overlap", "Both play at full volume together"),
        CUT_IN("Cut in", "The next song starts at full volume over the fading one"),
        FADE_IN("Fade in", "The next song fades in, then the first one stops"),
        NONE("No mix", "The first song plays to its end", timed = false),
    }

    /** How loud the old and the new song are, [progress] of the way through. */
    fun volumes(progress: Float): Pair<Float, Float> = when (style) {
        Style.OVERLAP -> 1f to 1f
        Style.CUT_IN -> fadeOut(progress) to 1f
        Style.FADE_IN -> 1f to fadeIn(progress)
        else -> fadeOut(progress) to fadeIn(progress)
    }
}

/** Sits between two songs of a playlist that has its mix on. */
@Composable
fun HandoverRow(handover: Handover, tooSoon: Boolean = false, modifier: Modifier = Modifier, onClick: () -> Unit) =
    Row(
        modifier.fillMaxWidth().clickable(onClickLabel = "Change transition", role = Role.Button, onClick = onClick).padding(horizontal = Space.edge, vertical = Space.medium),
        Arrangement.spacedBy(Space.medium), Alignment.CenterVertically,
    ) {
        Icon(Icons.Rounded.Tune, null, Modifier.width(ROW_COVER), Night.lilac) // under the covers, so the text starts where the titles do
        Text(
            handover.style.title + (if (handover.style.timed) ", ${handover.seconds} seconds" else if (handover.style == Handover.Style.CUSTOM) ", ${handover.custom?.bars} bars" else "") + if (tooSoon) ". Starts too soon after the last mix" else "",
            style = MaterialTheme.typography.bodySmall, color = if (tooSoon) Night.warning else Night.lilac,
        )
    }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HandoverSheet(old: Song, new: Song, handover: Handover, onChange: (Handover) -> Unit, onListen: () -> Unit, onEdit: () -> Unit, onClose: () -> Unit) =
    ModalBottomSheet(onClose, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = Night.card) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = Space.wide)) {
            Text("${old.title} into ${new.title}", Modifier.padding(horizontal = Space.edge, vertical = Space.small), style = MaterialTheme.typography.titleMedium, maxLines = 2)
            val rare = listOf(Handover.Style.OVERLAP, Handover.Style.CUT_IN, Handover.Style.FADE_IN)
            var all by remember { mutableStateOf(handover.style in rare) }
            Handover.Style.entries.filter { all || it !in rare }.forEach { style ->
                val chosen = style == handover.style
                val unmade = style == Handover.Style.CUSTOM && handover.custom == null
                Row(
                    Modifier.fillMaxWidth().selectable(chosen, role = Role.RadioButton) { if (unmade) onEdit() else onChange(handover.copy(style = style)) }.padding(start = Space.edge, end = if (style == Handover.Style.CUSTOM && !chosen) Space.small else Space.edge).padding(vertical = Space.small),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(style.title, style = MaterialTheme.typography.bodyLarge, color = if (chosen) Night.lilac else Night.moon)
                        Text(style.about, style = MaterialTheme.typography.bodySmall, color = Night.quiet)
                    }
                    if (style == Handover.Style.CUSTOM) DialogButton(if (unmade) "Create" else "Edit", onClick = onEdit)
                    if (chosen) Icon(Icons.Rounded.Check, null, tint = Night.lilac)
                }
            }
            if (!all) ActionRow(Icons.Rounded.ExpandMore, "More kinds of fade") { all = true }
            if (handover.style.timed) Column(Modifier.padding(horizontal = Space.edge, vertical = Space.small)) {
                Text("${handover.seconds} seconds", style = MaterialTheme.typography.bodySmall, color = Night.quiet)
                Slider(
                    handover.seconds.toFloat(), { onChange(handover.copy(seconds = it.roundToInt())) },
                    Modifier.semantics { contentDescription = "Transition seconds" }, valueRange = 1f..12f, steps = 10,
                )
            }
            if (handover.style != Handover.Style.NONE && handover.style != Handover.Style.CUSTOM) ActionRow(Icons.Rounded.PlayArrow, "Hear it", onListen)
        }
    }
