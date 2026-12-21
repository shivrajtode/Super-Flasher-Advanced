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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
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

/**
 * Fresh scroll state that always starts at the TOP (vc46).
 *
 * rememberScrollState()/rememberLazyListState() are saveable: inside
 * key(screenKey) tab switching their old offset is saved and restored
 * when the tab/screen is re-entered, so every tab (Storage, APK
 * install, Sideload picker, ...) reopened in the MIDDLE where the
 * user last left it. A plain remember{} state is disposed with the
 * screen and recreated at 0 on fresh entry.
 */
@Composable
fun rememberTopScrollState(): ScrollState = remember { ScrollState(0) }

/** Wrap a LazyColumn: [content] receives the state to pass to it. */
@Composable
fun FastScrollLazy(
    modifier: Modifier = Modifier,
    resetKey: Any? = null,
    content: @Composable (LazyListState) -> Unit,
) {
    val scope = rememberCoroutineScope()
    // Non-saveable on purpose (vc46): fresh entry = top, never the
    // middle position restored from a previous visit.
    val state = remember { LazyListState() }
    // Folder change / new search / new listing = new content = top.
    LaunchedEffect(resetKey) {
        if (resetKey != null) {
            try { state.scrollToItem(0) } catch (_: Throwable) { /* empty list */ }
        }
    }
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
                        try {
                            state.scrollToItem(FastScrollMath.indexForFraction(f, itemCount))
                        } catch (_: Throwable) { /* list changed mid-drag */ }
                    }
                },
            )
        }
    }
}

/**
 * In-memory UI memory (vc44): back navigation must not restart a tab.
 * Scroll positions and open arrow-sections survive leaving/returning
 * within the same app session.
 */
object UiMemory {
    val scroll = mutableMapOf<String, Int>()
    var toolsOpenSection: String? = null
    var wirelessOpenSection: String? = "search"
    var wirelessPanelSection: String? = null
}

/**
 * Scrollable Column with the same draggable thumb.
 * Fresh entry starts at the top (non-saveable state, vc46); only a
 * [stateKey] screen (Tools) restores its position, and only for
 * back-navigation — a fresh tab tap clears it in App.selectTab.
 */
@Composable
fun FastScrollColumn(
    modifier: Modifier = Modifier,
    stateKey: String? = null,
    resetKey: Any? = null,
    state: ScrollState? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val state = state ?: remember(stateKey) {
        ScrollState(stateKey?.let { UiMemory.scroll[it] } ?: 0)
    }
    LaunchedEffect(resetKey) {
        if (resetKey != null) {
            try { state.scrollTo(0) } catch (_: Throwable) { /* not laid out yet */ }
            if (stateKey != null) UiMemory.scroll[stateKey] = 0
        }
    }
    if (stateKey != null) {
        LaunchedEffect(state, stateKey) {
            snapshotFlow { state.value }.collect { UiMemory.scroll[stateKey] = it }
        }
    }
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
                    scope.launch {
                        try { state.scrollTo((f * max).roundToInt()) }
                        catch (_: Throwable) { /* list changed mid-drag */ }
                    }
                },
            )
        }
    }
}
