package com.tanisman.tracker.ui.common

import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.lazy.LazyListItemInfo
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import kotlin.math.abs

/**
 * Long-press to pick a row up, drag to move it, release to drop it.
 *
 * Written by hand rather than pulled in as a dependency: this is about eighty
 * lines, and the two things that make a reorderable list feel wrong — the row
 * jumping under your finger, and the list re-sorting itself mid-drag from
 * underneath you — are both decisions this has to make explicitly anyway.
 *
 * The row being dragged is drawn at an offset from where the list thinks it is.
 * The list order is swapped as soon as the dragged row's centre passes the
 * centre of a neighbour, and the offset is corrected by exactly the distance
 * the swap moved it — so the row stays glued to the finger rather than
 * lurching by one row height each time it crosses a boundary.
 */
class ReorderState(
    val listState: LazyListState,
    /**
     * Whether a row may be swapped with. The list also holds buttons and a
     * footer link; dropping a block onto the "Günü kapat" row would reorder
     * nothing and lose the drag.
     */
    private val canDrop: (Any?) -> Boolean,
    private val onMove: (from: Int, to: Int) -> Unit,
) {
    /** The key of the row currently held, or null. */
    var draggedKey by mutableStateOf<Any?>(null)
        private set

    /** How far it has been dragged from where the list draws it. */
    var offsetY by mutableFloatStateOf(0f)
        private set

    private var draggedIndex: Int? = null

    private val current: LazyListItemInfo?
        get() = draggedIndex?.let { index ->
            listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == index }
        }

    fun onStart(key: Any) {
        val info = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == key } ?: return
        draggedKey = key
        draggedIndex = info.index
        offsetY = 0f
    }

    fun onDrag(delta: Float) {
        if (draggedKey == null) return
        offsetY += delta
        val dragged = current ?: return
        val draggedCentre = dragged.offset + dragged.size / 2f + offsetY

        // The neighbour whose centre the dragged row has passed. Only one swap
        // per gesture step, so a fast flick walks the list one row at a time
        // rather than teleporting past several.
        val target = listState.layoutInfo.visibleItemsInfo
            .filter { it.index != dragged.index && canDrop(it.key) }
            .filter { candidate ->
                val centre = candidate.offset + candidate.size / 2f
                if (offsetY > 0) centre in (dragged.offset + dragged.size / 2f)..draggedCentre
                else centre in draggedCentre..(dragged.offset + dragged.size / 2f)
            }
            .minByOrNull { abs(draggedCentre - (it.offset + it.size / 2f)) }
            ?: return

        onMove(dragged.index, target.index)
        draggedIndex = target.index
        // The list has just moved the row by the height of what it swapped
        // with; take that out of the visual offset or the row jumps.
        offsetY -= (target.offset - dragged.offset)
    }

    fun onEnd() {
        draggedKey = null
        draggedIndex = null
        offsetY = 0f
    }
}

@Composable
fun rememberReorderState(
    listState: LazyListState,
    canDrop: (Any?) -> Boolean,
    onMove: (from: Int, to: Int) -> Unit,
): ReorderState = remember(listState) { ReorderState(listState, canDrop, onMove) }

/**
 * Makes one row draggable.
 *
 * @param key must be the same key the row was given in `items(..., key = ...)`,
 *   because that is how the drag finds the row in the layout.
 * @param enabled kept for rows that genuinely cannot be picked up. Prefer
 *   letting a row lift and explaining on drop: a long-press that does nothing
 *   at all is indistinguishable from a broken gesture.
 * @param onDropped called on release with this row's key, so the caller can say
 *   what happened to *this* row — including why nothing did
 */
fun Modifier.reorderable(
    state: ReorderState,
    key: Any,
    enabled: Boolean = true,
    onDropped: (key: Any) -> Unit,
): Modifier = if (!enabled) this else this.pointerInput(key, enabled) {
    detectDragGesturesAfterLongPress(
        onDragStart = { state.onStart(key) },
        onDrag = { change, amount ->
            change.consume()
            state.onDrag(amount.y)
        },
        onDragEnd = {
            state.onEnd()
            onDropped(key)
        },
        onDragCancel = {
            state.onEnd()
            onDropped(key)
        },
    )
}
