package com.shivrajtode.superflasher.ui

import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitHorizontalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.GenericShape
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.shivrajtode.superflasher.core.AppSettings
import com.shivrajtode.superflasher.core.UiStyle
import kotlin.math.roundToInt

data class TabItem(val label: String, @DrawableRes val iconRes: Int)

@Composable
fun FloatingTabBar(
    tabs: List<TabItem>,
    selected: Int,
    badges: Map<Int, Int>,
    settings: AppSettings,
    backdrop: BackdropState,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (tabs.isEmpty()) return
    val surface = MaterialTheme.colorScheme.surfaceContainerHigh
    Box(
        modifier.fillMaxWidth().padding(horizontal = 14.dp).padding(bottom = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        FloatingTabs(
            tabs, selected, badges, settings, backdrop, onSelect,
            Modifier.widthIn(max = 560.dp).fillMaxWidth().height(64.dp)
                .shadow(12.dp, CircleShape)
                .background(surface.copy(alpha = if (settings.blurBars) 0.92f else 1f), CircleShape)
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.8f), CircleShape),
        )
    }
}

@Composable
@Suppress("UNUSED_PARAMETER") // Keep the same call signature as FloatingTabBar.
fun ClassicTabBar(
    tabs: List<TabItem>,
    selected: Int,
    badges: Map<Int, Int>,
    settings: AppSettings,
    backdrop: BackdropState,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (tabs.isEmpty()) return
    val target = selected.coerceIn(tabs.indices)
    NavigationBar(modifier = modifier.fillMaxWidth(),
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        tonalElevation = 6.dp) {
        tabs.forEachIndexed { index, tab ->
            val badge = if (settings.navBadges) badges[index] ?: 0 else 0
            val label: @Composable (() -> Unit)? = if (settings.navLabels) {
                { Text(tab.label, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            } else null
            NavigationBarItem(
                selected = index == target,
                onClick = { onSelect(index) },
                icon = { TabIcon(tab, badge, LocalContentColor.current, settings.navLabels) },
                label = label,
            )
        }
    }
}

private val Squircle = GenericShape { size, _ ->
    val w = size.width
    val h = size.height
    val x = w * 0.1f
    val y = h * 0.1f
    moveTo(w / 2, 0f)
    cubicTo(w - x, 0f, w, y, w, h / 2)
    cubicTo(w, h - y, w - x, h, w / 2, h)
    cubicTo(x, h, 0f, h - y, 0f, h / 2)
    cubicTo(0f, y, x, 0f, w / 2, 0f)
    close()
}

// Share the extra width between outgoing and incoming tabs. A jump across several
// tabs slides the pill directly to its destination without expanding intermediate tabs.
private class TabBounds(width: Int, selection: List<State<Float>>, expand: Boolean) {
    private val edges = IntArray(selection.size + 1)
    val pillStart: Int
    val pillWidth: Int

    init {
        val extra = if (expand) 1.2f else 0f
        val unit = width / (selection.size + extra)
        val total = selection.fold(0f) { sum, state -> sum + state.value }
        var cumulative = 0f
        var position = 0f
        selection.forEachIndexed { i, state ->
            val weight = when {
                total > 0f -> state.value / total
                i == 0 -> 1f
                else -> 0f
            }
            position += i * weight
            cumulative += weight
            edges[i + 1] = (unit * (i + 1 + extra * cumulative)).roundToInt()
        }
        // Round the width independently so moving the lens never resizes its texture.
        pillWidth = (unit * (1f + extra)).roundToInt()
        pillStart = (unit * position).roundToInt().coerceIn(0, width - pillWidth)
    }

    fun start(index: Int) = edges[index]
    fun width(index: Int) = edges[index + 1] - edges[index]
    fun indexAt(x: Float) = edges.indexOfLast { it <= x }.coerceIn(0, edges.size - 2)
}

@Composable
private fun FloatingTabs(
    tabs: List<TabItem>,
    selected: Int,
    badges: Map<Int, Int>,
    settings: AppSettings,
    backdrop: BackdropState,
    onSelect: (Int) -> Unit,
    modifier: Modifier,
) {
    val target = selected.coerceIn(tabs.indices)
    val stacked = settings.uiStyle == UiStyle.MIUIX
    val expand = !stacked && settings.navLabels
    val shape = if (stacked) Squircle else CircleShape
    val selection = tabs.indices.map { i ->
        animateFloatAsState(
            targetValue = if (i == target) 1f else 0f,
            animationSpec = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 500f),
            label = "tabSelection$i",
        )
    }
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val haptics = LocalHapticFeedback.current
    val currentSelection by rememberUpdatedState(target)
    val select by rememberUpdatedState(onSelect)
    val count = tabs.size
    Layout(
        modifier = modifier.padding(6.dp).selectableGroup()
            .pointerInput(count, expand, rtl) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val drag = awaitHorizontalTouchSlopOrCancellation(down.id) { change, _ ->
                        change.consume()
                    } ?: return@awaitEachGesture
                    var last = currentSelection
                    fun selectAt(x: Float) {
                        val bounds = TabBounds(size.width, selection, expand)
                        val index = bounds.indexAt(if (rtl) size.width - x else x)
                        if (index != last) {
                            last = index
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            select(index)
                        }
                    }
                    selectAt(drag.position.x)
                    horizontalDrag(drag.id) { change ->
                        change.consume()
                        selectAt(change.position.x)
                    }
                }
            },
        content = {
            Box(Modifier.selectionPill(backdrop, shape, settings))
            tabs.forEachIndexed { index, tab ->
                val active = index == target
                val showLabel = settings.navLabels && (stacked || active)
                val fg = if (active) MaterialTheme.colorScheme.onPrimaryContainer
                else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.72f)
                val badge = if (settings.navBadges) badges[index] ?: 0 else 0
                // A default ripple would paint the rectangular hit target over the lens.
                val tabModifier = Modifier.selectable(
                    selected = active,
                    interactionSource = null,
                    indication = null,
                    role = Role.Tab,
                    onClick = { onSelect(index) },
                )
                if (stacked) {
                    Column(
                        tabModifier,
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        TabIcon(tab, badge, fg, showLabel)
                        if (showLabel) TabLabel(tab.label, active, fg, stacked = true)
                    }
                } else {
                    Row(
                        tabModifier,
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        TabIcon(tab, badge, fg, showLabel)
                        AnimatedVisibility(
                            visible = showLabel,
                            enter = expandHorizontally(expandFrom = Alignment.Start) + fadeIn(),
                            exit = shrinkHorizontally(shrinkTowards = Alignment.Start) + fadeOut(),
                        ) {
                            Box(Modifier.padding(start = 6.dp)) {
                                TabLabel(tab.label, active, fg, stacked = false)
                            }
                        }
                    }
                }
            }
        },
    ) { measurables, constraints ->
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        val bounds = TabBounds(width, selection, expand)
        val pill = measurables.first().measure(Constraints.fixed(bounds.pillWidth, height))
        val items = List(count) { i ->
            measurables[i + 1].measure(Constraints.fixed(bounds.width(i), height))
        }
        layout(width, height) {
            pill.placeRelative(bounds.pillStart, 0)
            items.forEachIndexed { i, item -> item.placeRelative(bounds.start(i), 0) }
        }
    }
}

@Composable
private fun TabLabel(label: String, active: Boolean, fg: Color, stacked: Boolean) {
    Text(
        label,
        color = fg,
        fontSize = if (stacked) 12.sp else 13.sp,
        lineHeight = 16.sp,
        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
        maxLines = 1,
        softWrap = false,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
private fun TabIcon(tab: TabItem, badge: Int, fg: Color, showLabel: Boolean) {
    BadgedBox(badge = {
        if (badge > 0) Badge { Text(if (badge > 99) "99+" else badge.toString()) }
    }) {
        Icon(
            painterResource(tab.iconRes),
            contentDescription = if (showLabel) null else tab.label,
            tint = fg,
            modifier = Modifier.size(24.dp),
        )
    }
}
