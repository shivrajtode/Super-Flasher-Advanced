package com.shivrajtode.superflasher.ui

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** Pure thumb math (unit-tested): fraction 0..1 of the way through a list. */
object FastScrollMath {
    fun thumbFraction(firstVisible: Int, total: Int): Float =
        if (total <= 1) 0f else (firstVisible.toFloat() / (total - 1)).coerceIn(0f, 1f)

    fun indexForFraction(fraction: Float, total: Int): Int =
        if (total <= 0) 0 else (fraction.coerceIn(0f, 1f) * (total - 1)).roundToInt()
            .coerceIn(0, total - 1)

    fun thumbHeightFraction(visible: Int, total: Int): Float =
        if (total <= 0) 1f else (visible.toFloat() / total).coerceIn(0.08f, 1f)
}

/**
 * Draggable fast-scroll thumb on the right edge (Field report: scroll bar everywhere). Only the narrow thumb strip captures touches, so row taps and
 * the 3-dot menus underneath keep working everywhere else.
 */
@Composable
private fun ScrollThumb(
    fraction: Float,
    heightFraction: Float,
    visible: Boolean,
    onDragFraction: (Float) -> Unit,
) {
    if (!visible) return
    var trackHeightPx by remember { mutableIntStateOf(0) }
    var dragging by remember { mutableStateOf(false) }
    val density = LocalDensity.current
    Box(
        Modifier.fillMaxHeight().width(22.dp)
            .onSizeChanged { trackHeightPx = it.height }
            .pointerInput(trackHeightPx) {
                if (trackHeightPx <= 0) return@pointerInput
                detectVerticalDragGestures(
                    onDragStart = { offset ->
                        dragging = true
                        onDragFraction((offset.y / trackHeightPx).coerceIn(0f, 1f))
                    },
                    onDragEnd = { dragging = false },
                    onDragCancel = { dragging = false },
                ) { change, _ ->
                    change.consume()
                    onDragFraction((change.position.y / trackHeightPx).coerceIn(0f, 1f))
                }
            },
        contentAlignment = Alignment.TopEnd,
    ) {
        val thumbHeight = with(density) {
            (trackHeightPx * heightFraction).coerceAtLeast(48.dp.toPx())
        }
        val maxOffset = (trackHeightPx - thumbHeight).coerceAtLeast(0f)
        Box(
            Modifier
                .offset { IntOffset(0, (fraction * maxOffset).roundToInt()) }
                .width(if (dragging) 10.dp else 6.dp)
                .fillMaxHeight(heightFraction.coerceAtLeast(0.08f))
                .clip(RoundedCornerShape(50))
                .background(
                    MaterialTheme.colorScheme.primary.copy(alpha = if (dragging) 0.95f else 0.55f),
                ),
        )
    }
}

/** Wrap a LazyColumn: [content] receives the state to pass to it. */
@Composable
fun FastScrollLazy(
    modifier: Modifier = Modifier,
    content: @Composable (LazyListState) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val state = androidx.compose.foundation.lazy.rememberLazyListState()
    Box(modifier) {
        content(state)
        val info = state.layoutInfo
        val itemCount = info.totalItemsCount
        val visibleCount = info.visibleItemsInfo.size
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.CenterEnd) {
            ScrollThumb(
                fraction = FastScrollMath.thumbFraction(state.firstVisibleItemIndex, itemCount),
                heightFraction = FastScrollMath.thumbHeightFraction(visibleCount, itemCount),
                visible = itemCount > visibleCount && visibleCount > 0,
                onDragFraction = { f ->
                    scope.launch {
                        state.scrollToItem(FastScrollMath.indexForFraction(f, itemCount))
                    }
                },
            )
        }
    }
}

/** Scrollable Column with the same draggable thumb. */
@Composable
fun FastScrollColumn(
    modifier: Modifier = Modifier,
    state: ScrollState = androidx.compose.foundation.rememberScrollState(),
    content: @Composable ColumnScope.() -> Unit,
) {
    val scope = rememberCoroutineScope()
    var viewportPx by remember { mutableFloatStateOf(0f) }
    Box(modifier.onSizeChanged { viewportPx = it.height.toFloat() }) {
        Column(Modifier.fillMaxSize().verticalScroll(state), content = content)
        val max = state.maxValue
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.CenterEnd) {
            ScrollThumb(
                fraction = if (max <= 0) 0f else state.value.toFloat() / max,
                heightFraction = if (max <= 0 || viewportPx <= 0f) 1f
                    else (viewportPx / (viewportPx + max)).coerceIn(0.08f, 1f),
                visible = max > 0,
                onDragFraction = { f ->
                    scope.launch { state.scrollTo((f * max).roundToInt()) }
                },
            )
        }
    }
}
