package com.mai.wol.ui.common

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListItemInfo
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Long-press drag for a lazy list. Positions come from the list's own layout, so items may have any
 * size and the dragged one stays under the finger.
 */
class ReorderState internal constructor(
    private val listState: LazyListState,
    private val scope: CoroutineScope
) {
    internal var keys: List<Any> = emptyList()
    internal var onMove: (from: Any, to: Any) -> Unit = { _, _ -> }
    internal var onDrop: () -> Unit = {}

    internal var draggedKey by mutableStateOf<Any?>(null)
        private set
    private var draggedStart by mutableFloatStateOf(0f)

    private var settlingKey by mutableStateOf<Any?>(null)
    private var settlingOffset by mutableFloatStateOf(0f)

    private fun item(key: Any?): LazyListItemInfo? =
        listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == key }

    internal fun start(key: Any) {
        val item = item(key) ?: return
        settlingKey = null
        draggedStart = item.offset.toFloat()
        draggedKey = key
    }

    internal fun drag(amount: Float) {
        if (draggedKey != null) draggedStart += amount
    }

    internal fun end() {
        val key = draggedKey ?: return
        settlingOffset = offsetOf(key)
        settlingKey = key
        draggedKey = null
        scope.launch {
            animate(settlingOffset, 0f) { value, _ -> if (settlingKey == key) settlingOffset = value }
            if (settlingKey == key) settlingKey = null
        }
        onDrop()
    }

    /** How far the item is drawn from the place the list gave it. */
    internal fun offsetOf(key: Any): Float = when (key) {
        draggedKey -> item(key)?.let { draggedStart - it.offset } ?: 0f
        settlingKey -> settlingOffset
        else -> 0f
    }

    internal fun isLifted(key: Any): Boolean = key == draggedKey || key == settlingKey

    /** Runs once per frame while dragging, so a fast drag passes several items and the list can scroll. */
    internal suspend fun followFinger() {
        while (draggedKey != null) {
            withFrameNanos { swapIfNeeded() }
            val item = item(draggedKey) ?: continue
            val layout = listState.layoutInfo
            val before = draggedStart - layout.viewportStartOffset
            val after = draggedStart + item.size - layout.viewportEndOffset
            val overshoot = if (before < 0f) before else after.coerceAtLeast(0f)
            if (overshoot != 0f) {
                val limit = item.size * MAX_SCROLL_PER_FRAME
                listState.scrollBy((overshoot * SCROLL_SPEED).coerceIn(-limit, limit))
            }
        }
    }

    private fun swapIfNeeded() {
        val key = draggedKey ?: return
        val index = keys.indexOf(key)
        val item = item(key) ?: return
        val previous = keys.getOrNull(index - 1)?.let(::item)
        val next = keys.getOrNull(index + 1)?.let(::item)
        // The list was reordered but not laid out yet. Positions are old, so wait for the next frame.
        if (previous != null && previous.offset > item.offset) return
        if (next != null && next.offset < item.offset) return

        val target = when (
            reorderStep(
                draggedStart, item.size,
                previous?.offset, previous?.size ?: 0,
                next?.offset, next?.size ?: 0
            )
        ) {
            -1 -> previous
            1 -> next
            else -> null
        } ?: return

        // The list drops items outside the screen, and the drag with them. Scroll on until the place shows.
        val layout = listState.layoutInfo
        val newStart = if (target === next) target.offset + target.size - item.size else target.offset
        if (newStart >= layout.viewportEndOffset || newStart + item.size <= layout.viewportStartOffset) return

        // Without this the list follows its first item and jumps when that one moves.
        val first = listState.firstVisibleItemIndex
        if (item.index == first || target.index == first) {
            listState.requestScrollToItem(first, listState.firstVisibleItemScrollOffset)
        }
        onMove(key, target.key)
    }

    private companion object {
        const val SCROLL_SPEED = 0.15f
        const val MAX_SCROLL_PER_FRAME = 0.12f
    }
}

/** -1 or 1 when the dragged item has passed the middle of its neighbour, otherwise 0. */
internal fun reorderStep(
    start: Float,
    size: Int,
    previousOffset: Int?,
    previousSize: Int,
    nextOffset: Int?,
    nextSize: Int
): Int = when {
    nextOffset != null && start + size > nextOffset + nextSize / 2f -> 1
    previousOffset != null && start < previousOffset + previousSize / 2f -> -1
    else -> 0
}

/** Moves [from] to the place of [to]. Items between them that are not shown keep their order. */
internal fun <T> List<T>.moved(from: T, to: T): List<T> {
    val fromIndex = indexOf(from)
    val toIndex = indexOf(to)
    if (fromIndex < 0 || toIndex < 0) return this
    return toMutableList().apply { add(toIndex, removeAt(fromIndex)) }
}

@Composable
fun rememberReorderState(
    listState: LazyListState,
    keys: List<Any>,
    onMove: (from: Any, to: Any) -> Unit,
    onDrop: () -> Unit
): ReorderState {
    val scope = rememberCoroutineScope()
    val state = remember(listState) { ReorderState(listState, scope) }
    SideEffect {
        state.keys = keys
        state.onMove = onMove
        state.onDrop = onDrop
    }
    LaunchedEffect(state, state.draggedKey) { state.followFinger() }
    return state
}

@Composable
fun LazyItemScope.ReorderableItem(
    state: ReorderState,
    key: Any,
    shape: Shape,
    orientation: Orientation = Orientation.Vertical,
    liftedScale: Float = 1.03f,
    liftedElevation: Dp = 8.dp,
    enabled: Boolean = true,
    content: @Composable () -> Unit
) {
    val isDragged = state.draggedKey == key
    val isLifted = state.isLifted(key)
    val elevation by animateDpAsState(if (isDragged) liftedElevation else 0.dp, label = "elevation")
    val scale by animateFloatAsState(if (isDragged) liftedScale else 1f, label = "scale")

    Box(
        modifier = Modifier
            .zIndex(if (isLifted) 1f else 0f)
            // The lifted item follows the finger. The others slide to their new place.
            .then(if (isLifted) Modifier else Modifier.animateItem(fadeInSpec = null, fadeOutSpec = null))
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
                val offset = state.offsetOf(key)
                if (orientation == Orientation.Vertical) translationY = offset else translationX = offset
            }
            .shadow(elevation, shape)
            .then(
                if (enabled) {
                    Modifier.pointerInput(state, key) {
                        detectDragGesturesAfterLongPress(
                            onDragStart = { state.start(key) },
                            onDrag = { change, amount ->
                                change.consume()
                                state.drag(if (orientation == Orientation.Vertical) amount.y else amount.x)
                            },
                            onDragEnd = state::end,
                            onDragCancel = state::end
                        )
                    }
                } else {
                    Modifier
                }
            )
    ) {
        content()
    }
}
