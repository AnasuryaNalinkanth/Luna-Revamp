package app.luna.player

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DragHandle
import androidx.compose.material3.Icon
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex

/** A list of songs as it looks while one is being dragged. Whoever owns the real order is only told once the song is dropped. */
class Reorder(private val list: LazyListState) {
    /** A song with its place in the real order. The [key] follows it around, as a queue can hold the same song twice. */
    data class Entry(val key: Int, val index: Int, val song: Song)

    val order = mutableStateListOf<Entry>()
    private var keys = 0

    /** The key of the song being dragged. */
    var dragged by mutableStateOf<Int?>(null)
    var offset by mutableFloatStateOf(0f)
        private set

    /** Takes over the real order. Songs already here keep their keys, so only what really moved is seen moving. */
    fun show(songs: List<Song>) {
        if (order.map { it.song } == songs) return
        dragged = null
        offset = 0f
        val known = order.groupByTo(mutableMapOf()) { it.song.id }
        val new = songs.mapIndexed { index, song -> Entry(known[song.id]?.removeFirstOrNull()?.key ?: keys++, index, song) }
        order.clear()
        order.addAll(new)
    }

    private fun own() = list.layoutInfo.visibleItemsInfo.find { it.key == dragged }

    fun drag(by: Float) {
        offset += by
        val own = own() ?: return
        val middle = (own.offset + offset + own.size / 2).toInt()
        val over = list.layoutInfo.visibleItemsInfo.find { it.key is Int && it.key != own.key && middle in it.offset..it.offset + it.size } ?: return
        // The list holds on to its first song, and would jump along with it.
        if (minOf(own.index, over.index) <= list.firstVisibleItemIndex) list.requestScrollToItem(list.firstVisibleItemIndex, list.firstVisibleItemScrollOffset)
        val to = order.indexOfFirst { it.key == over.key }
        order.add(to, order.removeAt(order.indexOfFirst { it.key == dragged }))
        offset += own.offset - over.offset
    }

    /** Scrolls while the song is held near the top or bottom, faster the further it goes. */
    suspend fun scrollAtEdge(edge: Float) {
        val own = own() ?: return
        val top = own.offset + offset - list.layoutInfo.viewportStartOffset - edge
        val bottom = own.offset + offset + own.size - list.layoutInfo.viewportEndOffset + edge
        val past = if (top < 0) top else if (bottom > 0) bottom else return
        // The song stays under the finger while the others move past it.
        drag(list.scrollBy((past / 6).coerceIn(-24f, 24f)))
    }

    fun drop(onMove: (from: Int, to: Int) -> Unit) {
        val to = order.indexOfFirst { it.key == dragged }
        dragged = null
        offset = 0f
        val from = order.getOrNull(to)?.index ?: return
        if (to == from) return
        order.indices.forEach { order[it] = order[it].copy(index = it) }
        onMove(from, to)
    }
}

@Composable
fun rememberReorder(songs: List<Song>, list: LazyListState): Reorder {
    val reorder = remember(list) { Reorder(list) }
    remember(reorder, songs) { reorder.show(songs) }
    val edge = with(LocalDensity.current) { 40.dp.toPx() }
    LaunchedEffect(reorder, reorder.dragged) {
        while (reorder.dragged != null) {
            withFrameNanos { }
            reorder.scrollAtEdge(edge)
        }
    }
    return reorder
}

/** Songs with a handle to drag them by. */
fun LazyListScope.reorderable(reorder: Reorder, onMove: (from: Int, to: Int) -> Unit, row: @Composable RowScope.(Int, Song) -> Unit) =
    items(reorder.order, key = { it.key }) { (key, index, song) ->
        val move by rememberUpdatedState(onMove)
        val last = reorder.order.lastIndex
        Row(
            if (reorder.dragged == key) Modifier.zIndex(1f).graphicsLayer { translationY = reorder.offset }.background(Night.raised) else Modifier.animateItem(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            row(index, song)
            Icon(
                Icons.Rounded.DragHandle, "Move ${song.title}",
                Modifier.semantics {
                    customActions = listOfNotNull(
                        if (index > 0) CustomAccessibilityAction("Move up") { move(index, index - 1); true } else null,
                        if (index < last) CustomAccessibilityAction("Move down") { move(index, index + 1); true } else null,
                    )
                }.pointerInput(reorder, key) {
                    detectVerticalDragGestures({ reorder.dragged = key }, { reorder.drop(move) }, { reorder.drop(move) }) { _, by -> reorder.drag(by) }
                }.padding(Space.medium),
                Night.quiet,
            )
        }
    }
