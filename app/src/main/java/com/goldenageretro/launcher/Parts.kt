/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.foundation.border
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.semantics.Role
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme

/**
 * Spacing inside panels, rows and menus of concept R001 (IMPLEMENTATION-BASELINE-50): three quarters of the theme gap,
 * so a theme that changes its gap changes these with it.
 */
internal fun Theme.tight() = (metric(MetricRole.GAP) * 0.75f).dp

/** A panel's glass over the theme's backdrop (baseline 55, the approved C27 look): the surface colour at the theme's opacity. */
/**
 * Below this width a screen uses its narrow layout: a phone held upright, the narrow side of a foldable (Android's compact
 * width class). Handhelds, tablets and phones turned sideways keep the approved wide layouts (Doug, 2026-09-27).
 */
internal val NARROW = 600.dp

internal fun Theme.glass() = ink(ColorRole.SURFACE).copy(alpha = metric(MetricRole.GLASS))

/**
 * Items spaced by [space], with the last pushed to the bottom when there is room: a panel's actions sit at its foot, as
 * in the approved concept, and follow the content when large text needs the panel to scroll.
 */
internal class LastAtBottom(private val space: androidx.compose.ui.unit.Dp) : Arrangement.Vertical {
    override val spacing = space
    override fun Density.arrange(totalSize: Int, sizes: IntArray, outPositions: IntArray) {
        val gap = space.roundToPx()
        var y = 0
        sizes.forEachIndexed { index, size -> outPositions[index] = y; y += size + gap }
        val last = sizes.lastIndex
        if (last >= 1) outPositions[last] = maxOf(outPositions[last], totalSize - sizes[last])
    }
}

/** Whether a scrolling area has more below what it shows (INV-817), for tests and accessibility services. */
internal val MoreBelow = SemanticsPropertyKey<Boolean>("MoreBelow")
internal var SemanticsPropertyReceiver.moreBelow by MoreBelow

/**
 * Fades the foot of a scrolling area to transparent while more of it is below (INV-817, baseline 1136; Doug, November
 * 4: "Especially if there is no indication that it is a scrollable element"). Place it before `verticalScroll`, so it
 * sees the area as shown. It draws only: the content fades to show whatever is behind it, in any theme, and the
 * layout is unchanged. The same state says [MoreBelow].
 */
internal fun Modifier.fadeWhenMoreBelow(state: ScrollState, fade: Dp = MORE_BELOW_FADE_HEIGHT): Modifier =
    fadeWhenMoreBelow(state as androidx.compose.foundation.gestures.ScrollableState, fade)

/** The same fade for any scrolling area, a lazy list's included (baseline 1139: the network share folder lists). */
internal fun Modifier.fadeWhenMoreBelow(state: androidx.compose.foundation.gestures.ScrollableState,
    fade: Dp = MORE_BELOW_FADE_HEIGHT): Modifier = this
    .semantics { moreBelow = state.canScrollForward }
    .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
    .drawWithContent {
        drawContent()
        if (state.canScrollForward) {
            val band = fade.toPx().coerceAtMost(size.height)
            drawRect(Brush.verticalGradient(listOf(Color.Black, Color.Transparent), startY = size.height - band, endY = size.height),
                topLeft = Offset(0f, size.height - band), size = Size(size.width, band), blendMode = BlendMode.DstIn)
        }
    }

private val MORE_BELOW_FADE_HEIGHT = 28.dp

/**
 * One panel of the two-panel layout: a surface card with an accent title row, optional title actions, and content that
 * scrolls inside the panel only when it cannot fit (INV-44), with [actions] at its foot. [fill] false keeps a scrolling
 * panel to its content's height instead of the space it is given. [scrollTitle] gives the heading and naturally
 * flowing content one bounded viewport; [titleRole] selects an existing theme role, defaulting to ordinary body type.
 */
@Composable
internal fun Pane(theme: Theme, title: String, modifier: Modifier = Modifier, trailing: @Composable RowScope.() -> Unit = {},
    actions: (@Composable RowScope.() -> Unit)? = null, scroll: Boolean = true, fill: Boolean = true,
    scrollTitle: Boolean = false,
    titleRole: MetricRole = MetricRole.BODY,
    titleModifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit) {
    val titleScroll = rememberScrollState()
    val contentScroll = rememberScrollState()
    Column(
        modifier.background(theme.glass(), RoundedCornerShape(theme.metric(MetricRole.CORNER).dp))
            .padding(theme.metric(MetricRole.GAP).dp)
            .then(if (scrollTitle) Modifier.fadeWhenMoreBelow(titleScroll).verticalScroll(titleScroll) else Modifier),
        verticalArrangement = Arrangement.spacedBy(theme.tight()),
    ) {
        Row(Modifier.fillMaxWidth().defaultMinSize(minHeight = theme.metric(MetricRole.COMPACT).dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(theme.tight())) {
            Box(titleModifier.semantics { heading() }) { Copy(title, theme, size = titleRole, color = ColorRole.ACCENT, weight = 600) }
            Spacer(Modifier.weight(1f))
            trailing()
        }
        // A panel whose content scrolls itself (a games list) fills the space instead.
        if (scrollTitle) Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(theme.tight())) {
            content()
            if (actions != null) Row(horizontalArrangement = Arrangement.spacedBy(theme.tight()),
                verticalAlignment = Alignment.CenterVertically, content = actions)
        }
        else if (!scroll) Column(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(theme.tight()), content = content)
        // A panel stacked above another (Voice search when narrow, INV-495) is only as tall as its content, scrolling past
        // the height its [modifier] allows; a weight there would take the whole height and leave the panel below none.
        else if (!fill) Column(Modifier.fillMaxWidth().fadeWhenMoreBelow(contentScroll).verticalScroll(contentScroll),
            verticalArrangement = Arrangement.spacedBy(theme.tight())) {
            content()
            if (actions != null) Row(horizontalArrangement = Arrangement.spacedBy(theme.tight()),
                verticalAlignment = Alignment.CenterVertically, content = actions)
        }
        else BoxWithConstraints(Modifier.weight(1f)) {
            // Only a panel's actions sit at its foot; content alone simply flows from the top.
            Column(Modifier.fillMaxWidth().heightIn(min = maxHeight).fadeWhenMoreBelow(contentScroll).verticalScroll(contentScroll),
                verticalArrangement = if (actions != null) LastAtBottom(theme.tight()) else Arrangement.spacedBy(theme.tight())) {
                content()
                if (actions != null) Row(horizontalArrangement = Arrangement.spacedBy(theme.tight()),
                    verticalAlignment = Alignment.CenterVertically, content = actions)
            }
        }
    }
}

/**
 * The shown page's primary action (concept R001): where focus lands when a controller user first presses the D-pad, so
 * they start on Scan games, Add folder, Hold to talk or the first Settings tile rather than on the header. The shell
 * provides it; a page attaches it to its one primary control with [primaryFocus].
 */
internal val LocalPrimary = compositionLocalOf<FocusRequester?> { null }

/** Attaches the page's [LocalPrimary] requester; put it before the control's focus target in the modifier chain. */
internal fun Modifier.primaryFocus(requester: FocusRequester?): Modifier = if (requester != null) focusRequester(requester) else this

/**
 * Runs [release] at once each time Goldenage withholds a release from the screens (MainActivity; INV-321), so a hold
 * (Clear games database, hold to talk) always ends with its key even though the release itself never reaches the screen.
 */
@Composable
internal fun EndsOnWithheldRelease(release: () -> Unit) {
    val activity = androidx.activity.compose.LocalActivity.current as? MainActivity ?: return
    val latest = androidx.compose.runtime.rememberUpdatedState(release)
    androidx.compose.runtime.DisposableEffect(activity) {
        val hold: () -> Unit = { latest.value() }
        activity.holds += hold
        onDispose { activity.holds -= hold }
    }
}

/**
 * A row inside a panel: the inset colour, the concept's corner, and at least an action's height. With [onClick] it can be
 * chosen by touch, A or Enter, and shows the focus ring when focused (INV-19, INV-51).
 */
@Composable
internal fun InsetRow(theme: Theme, onClick: (() -> Unit)? = null, onMore: (() -> Unit)? = null, onFocused: (() -> Unit)? = null,
    primary: Boolean = false, selected: Boolean = false, content: @Composable RowScope.() -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(theme.tight())
    val edge by rememberAnimatedColor(
        theme.ink(if (focused) ColorRole.FOCUS else if (selected) ColorRole.ACCENT else ColorRole.INSET),
    )
    Row(
        Modifier.fillMaxWidth().defaultMinSize(minHeight = theme.metric(MetricRole.ACTION).dp)
            .background(theme.ink(ColorRole.INSET), shape)
            .then(if (onClick == null) Modifier else Modifier
                // Focus shows the focus ring; a touch-selected row (its card on the left) shows the accent edge.
                .border(theme.metric(MetricRole.OUTLINE).dp, edge, shape)
                .then(if (primary) Modifier.primaryFocus(LocalPrimary.current) else Modifier)
                .onFocusChanged { focused = it.isFocused; if (it.isFocused) onFocused?.invoke() }
                .onKeyEvent { event ->
                    // X on a controller opens "Play with…" for this row; everything else passes on.
                    if (onMore == null || event.key != Key.ButtonX) return@onKeyEvent false
                    if (event.type == KeyEventType.KeyUp) onMore()
                    true
                }
                .combinedClickable(interactionSource = null, indication = null, role = Role.Button, onLongClick = onMore, onClick = onClick))
            .padding(start = (theme.metric(MetricRole.GAP) * 0.875f).dp, end = (theme.metric(MetricRole.GAP) * 0.5f).dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(theme.tight()), content = content,
    )
}
