package com.shivrajtode.superflasher.ui

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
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

/**
 * Pure thumb math (unit-tested).
 *
 * vc53 root cause of "scrolled to the end, thumb still in the middle":
 * the old fraction was firstVisibleIndex/(total-1). At the very bottom
 * firstVisible is only total-visibleCount (e.g. 12 of 19 = 0.63), so the
 * thumb could never reach the bottom. The fraction must be measured
 * against the scrollable distance (content - viewport), in pixels,
 * and snapped to exactly 0/1 at the ends.
 */
object FastScrollMath {
    /** Fraction of the scrollable distance travelled: 0 top, 1 bottom. */
    fun fractionFromPixels(scrollPx: Float, maxScrollPx: Float): Float =
        if (maxScrollPx <= 0f) 0f else (scrollPx / maxScrollPx).coerceIn(0f, 1f)

    /**
     * Lazy list fraction from layout info. Item heights vary, so the
     * content height is estimated from the average visible item; the
     * ends are snapped via canScroll so top/bottom are always exact.
     */
    fun lazyFraction(
        firstVisibleIndex: Int,
        firstVisibleOffsetPx: Int,
        avgItemPx: Float,
        total: Int,
        viewportPx: Int,
        canScrollBackward: Boolean,
        canScrollForward: Boolean,
    ): Float {
        if (!canScrollBackward) return 0f
        if (!canScrollForward) return 1f
        if (total <= 0 || avgItemPx <= 0f || viewportPx <= 0) return 0f
        val maxScroll = avgItemPx * total - viewportPx
        val scroll = firstVisibleIndex * avgItemPx - firstVisibleOffsetPx
        return fractionFromPixels(scroll, maxScroll)
    }

    /** Thumb height = viewport share of the whole content. */
    fun thumbHeightFraction(viewportPx: Float, contentPx: Float): Float =
        if (contentPx <= 0f || viewportPx <= 0f) 1f
        else (viewportPx / contentPx).coerceIn(0.08f, 1f)

    /** Dragging to fraction f lands on the first item of that page. */
    fun indexForFraction(fraction: Float, total: Int, visible: Int): Int {
        if (total <= 0) return 0
        val lastFirst = (total - visible.coerceAtLeast(1)).coerceAtLeast(0)
        return (fraction.coerceIn(0f, 1f) * lastFirst).roundToInt().coerceIn(0, lastFirst)
    }

    /** One thumb height (px) used for BOTH drawing and offset math. */
    fun thumbHeightPx(trackPx: Int, heightFraction: Float, minPx: Float): Float =
        if (trackPx <= 0) 0f
        else (trackPx * heightFraction.coerceIn(0.08f, 1f))
            .coerceAtLeast(minPx).coerceAtMost(trackPx.toFloat())

    /** Thumb top offset: fraction 1 puts the thumb flush with the bottom. */
    fun thumbOffsetPx(fraction: Float, trackPx: Int, thumbHeightPx: Float): Float =
        fraction.coerceIn(0f, 1f) * (trackPx - thumbHeightPx).coerceAtLeast(0f)

    /**
     * Pointer Y -> scroll fraction. The pointer grabs the thumb centre,
     * so the travel range is track minus thumb height, not the whole
     * track (old code mapped y/track, so drags never matched the thumb).
     */
    fun dragFraction(pointerYPx: Float, trackPx: Int, thumbHeightPx: Float): Float {
        val travel = (trackPx - thumbHeightPx).coerceAtLeast(1f)
        return ((pointerYPx - thumbHeightPx / 2f) / travel).coerceIn(0f, 1f)
    }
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
    // vc53: ONE thumb height for drawing, offset and drag mapping.
    // Before, offset used max(48dp, track*fraction) while the drawn
    // thumb used track*fraction, so it never sat flush at the bottom.
    val thumbHeightPx = FastScrollMath.thumbHeightPx(
        trackHeightPx, heightFraction, with(density) { 48.dp.toPx() },
    )
    Box(
        Modifier.fillMaxHeight().width(22.dp)
            .onSizeChanged { trackHeightPx = it.height }
            .pointerInput(trackHeightPx, thumbHeightPx) {
                if (trackHeightPx <= 0) return@pointerInput
                detectVerticalDragGestures(
                    onDragStart = { offset ->
                        dragging = true
                        onDragFraction(
                            FastScrollMath.dragFraction(offset.y, trackHeightPx, thumbHeightPx),
                        )
                    },
                    onDragEnd = { dragging = false },
                    onDragCancel = { dragging = false },
                ) { change, _ ->
                    change.consume()
                    onDragFraction(
                        FastScrollMath.dragFraction(
                            change.position.y, trackHeightPx, thumbHeightPx,
                        ),
                    )
                }
            },
        contentAlignment = Alignment.TopEnd,
    ) {
        Box(
            Modifier
                .offset {
                    IntOffset(
                        0,
                        FastScrollMath.thumbOffsetPx(fraction, trackHeightPx, thumbHeightPx)
                            .roundToInt(),
                    )
                }
                .width(if (dragging) 10.dp else 6.dp)
                .height(with(density) { thumbHeightPx.toDp() })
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
        // vc57: thumb reads scroll state in its OWN composable, so
        // scrolling recomposes only the thumb — not the list content.
        LazyScrollThumb(state)
    }
}

@Composable
private fun LazyScrollThumb(state: LazyListState) {
    val scope = rememberCoroutineScope()
    val info = state.layoutInfo
    val itemCount = info.totalItemsCount
    val visibleItems = info.visibleItemsInfo
    val visibleCount = visibleItems.size
    val viewportPx = info.viewportSize.height
    val avgItemPx = if (visibleCount > 0)
        visibleItems.sumOf { it.size }.toFloat() / visibleCount else 0f
    val contentPx = avgItemPx * itemCount +
        info.beforeContentPadding + info.afterContentPadding
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.CenterEnd) {
        ScrollThumb(
            fraction = FastScrollMath.lazyFraction(
                firstVisibleIndex = state.firstVisibleItemIndex,
                firstVisibleOffsetPx = visibleItems.firstOrNull()?.offset ?: 0,
                avgItemPx = avgItemPx,
                total = itemCount,
                viewportPx = viewportPx,
                canScrollBackward = state.canScrollBackward,
                canScrollForward = state.canScrollForward,
            ),
            heightFraction = FastScrollMath.thumbHeightFraction(
                viewportPx.toFloat(), contentPx,
            ),
            visible = (state.canScrollBackward || state.canScrollForward) &&
                visibleCount > 0,
            onDragFraction = { f ->
                scope.launch {
                    try {
                        state.scrollToItem(
                            FastScrollMath.indexForFraction(f, itemCount, visibleCount),
                        )
                    } catch (_: Throwable) { /* list changed mid-drag */ }
                }
            },
        )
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
    var wirelessOpenSection: String? = null // vc52: never auto-open Search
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
    Box(modifier) {
        Column(Modifier.fillMaxSize().verticalScroll(state), content = content)
        // vc57: isolated thumb (see LazyScrollThumb).
        ColumnScrollThumb(state)
    }
}

@Composable
private fun ColumnScrollThumb(state: ScrollState) {
    val scope = rememberCoroutineScope()
    var viewportPx by remember { mutableFloatStateOf(0f) }
    val max = state.maxValue
    Box(
        Modifier.fillMaxSize().onSizeChanged { viewportPx = it.height.toFloat() },
        contentAlignment = Alignment.CenterEnd,
    ) {
        ScrollThumb(
            fraction = FastScrollMath.fractionFromPixels(state.value.toFloat(), max.toFloat()),
            heightFraction = FastScrollMath.thumbHeightFraction(
                viewportPx, viewportPx + max,
            ),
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
