/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** What a page tells the shell it needs below the header (baseline 179); a page outside the shell tells no one. */
internal val LocalPageFloor = compositionLocalOf<(Dp) -> Unit> { {} }

/**
 * The measured heights of the header's active indivisible items, by each item's stable role (a tab's page, the
 * wordmark), never by its label (baseline 179C1). An item's height is retired when the item leaves or its role
 * changes ([rememberHeaderUnit]), so the tallest is always of an item now shown. One shell owns one; it ends with it.
 */
internal class HeaderUnits {
    private val heights = mutableStateMapOf<Any, Int>()
    // Equal-height cards enter and leave the lazy grid without changing the viewport's required space.
    private val maximum = derivedStateOf(structuralEqualityPolicy()) { heights.values.maxOrNull() ?: 0 }

    fun report(role: Any, tall: Int) {
        if (heights[role] != tall) heights[role] = tall
    }

    fun retire(role: Any) {
        heights.remove(role)
    }

    /** Observers see the tallest active item's height in pixels, or zero when no items remain. */
    val tallest: Int get() = maximum.value
}

/** The header's units of the shell this item is drawn in; an item outside a shell reports to no one. */
internal val LocalHeaderUnits = compositionLocalOf<HeaderUnits?> { null }

/**
 * The reporter of one active header item's measured height under [role] (baseline 179C1). The height lives exactly as
 * long as the item holds that role: it is retired when the item leaves the composition or its role changes, and the
 * item's last height is reported again under a new role at once, so a role change at an unchanged size is never lost.
 */
@Composable
internal fun rememberHeaderUnit(role: Any): (Int) -> Unit {
    val units = LocalHeaderUnits.current
    val last = remember { mutableIntStateOf(UNMEASURED) }
    DisposableEffect(units, role) {
        if (last.intValue != UNMEASURED) units?.report(role, last.intValue)
        onDispose { units?.retire(role) }
    }
    return remember(units, role) {
        fun(tall: Int) {
            last.intValue = tall
            units?.report(role, tall)
        }
    }
}

private const val UNMEASURED = -1

/**
 * The shell's header above its page (baseline 179; DESIGN-READY r1): the header keeps its natural height while it
 * fits above the page's floor (what the page shown under [key] reports through [LocalPageFloor]; [least] until it
 * does), as before. On a shorter window it becomes its own clipped, scrolling viewport, never shorter than the tallest
 * active indivisible header item as measured ([HeaderUnits]), so any one of them can be revealed whole; the page takes
 * the rest, [gap] below. With [wholePageWhenTight], Settings may instead reveal its full tile viewport in a scrolling
 * stack when the floor and header unit cannot coexist; both slots stay bounded. Other callers retain the rule below.
 * When even that leaves the page short of its floor, the header keeps that unit and the page
 * gets all that is left. Each slot is composed once, whatever its height; only heights change.
 */
@Composable
internal fun ShellViewports(modifier: Modifier, gap: Dp, least: Dp, key: Any, header: @Composable () -> Unit,
    wholePageWhenTight: Boolean = false,
    page: @Composable () -> Unit) {
    ShellViewports(modifier, gap, least, key, header, wholePageWhenTight,
        topPadding = 0.dp, bottomPadding = 0.dp, page = page)
}

/** Manual margins stay present but scroll away with a tight stack; zero margins preserve the original layout. */
@Composable
internal fun ShellViewports(modifier: Modifier, gap: Dp, least: Dp, key: Any, header: @Composable () -> Unit,
    wholePageWhenTight: Boolean = false, topPadding: Dp, bottomPadding: Dp,
    page: @Composable () -> Unit) {
    val headerScroll = rememberScrollState()
    val stackScroll = rememberScrollState()
    val floors = remember { mutableStateMapOf<Any, Dp>() }
    val units = remember { HeaderUnits() }
    // A stable reporter that writes only a changed value, so a report never recomposes its own reporter.
    val needs = remember(key) { { need: Dp -> if (floors[key] != need) floors[key] = need } }
    val floor = floors[key] ?: least
    val unit = units.tallest
    @Composable fun Slots(slotModifier: Modifier, wholeViewport: Int? = null) {
        Layout(contents = listOf<@Composable () -> Unit>(
            { CompositionLocalProvider(LocalHeaderUnits provides units) {
                Column(Modifier.verticalScroll(headerScroll)) { header() }
            } },
            { CompositionLocalProvider(LocalPageFloor provides needs, content = page) }), slotModifier) {
            (headers, pages), constraints ->
            val width = constraints.maxWidth
            val space = gap.roundToPx()
            if (wholeViewport != null) {
                // Each slot is still measured once. Both retain finite viewports; the outer stack scrolls to reveal the
                // focused tile without making the header smaller than an indivisible item (INV-520).
                val top = headers.single().measure(Constraints(minWidth = width, maxWidth = width, maxHeight = wholeViewport))
                val below = pages.single().measure(Constraints.fixed(width, floor.roundToPx().coerceIn(0, wholeViewport)))
                return@Layout layout(width, top.height + space + below.height) {
                    top.placeRelative(0, 0)
                    below.placeRelative(0, top.height + space)
                }
            }
            val budget = (constraints.maxHeight - space).coerceAtLeast(0)
            // One pass: the header's scroller, measured under this cap, is its natural height or the cap, if less.
            val cap = shellHeaderCap(budget, floor.roundToPx(), unit)
            val top = headers.single().measure(Constraints(minWidth = width, maxWidth = width, maxHeight = cap))
            val rest = (budget - top.height).coerceAtLeast(0)
            val below = pages.single().measure(Constraints.fixed(width, rest))
            layout(width, top.height + space + below.height) {
                top.placeRelative(0, 0)
                below.placeRelative(0, top.height + space)
            }
        }
    }
    val padded = topPadding != 0.dp || bottomPadding != 0.dp
    if (wholePageWhenTight) BoxWithConstraints(modifier) {
        val density = LocalDensity.current
        val viewport = with(density) { this@BoxWithConstraints.maxHeight.roundToPx() }
        val contentViewport = (viewport - with(density) {
            topPadding.roundToPx() + bottomPadding.roundToPx()
        }).coerceAtLeast(0)
        val tight = with(density) { floor.roundToPx() + gap.roundToPx() } + unit > contentViewport
        val slots = if (tight) Modifier.verticalScroll(stackScroll) else Modifier.fillMaxSize()
        Slots(if (padded) slots.padding(top = topPadding, bottom = bottomPadding) else slots,
            viewport.takeIf { tight })
    }
    else Slots(if (padded) modifier.padding(top = topPadding, bottom = bottomPadding) else modifier)
}

/**
 * The most the header may take (baseline 179): what the [budget] leaves above the page's [floor], but never less than
 * the [unit] (its tallest indivisible item) nor more than the budget. A header no taller than this keeps its natural
 * height, exactly as before; a taller one scrolls inside it. (The rule "natural while it leaves the floor, else the
 * larger of what is left and the unit" is the same as the smaller of the natural height and this cap.)
 */
internal fun shellHeaderCap(budget: Int, floor: Int, unit: Int): Int = maxOf(budget - floor, unit).coerceIn(0, budget)
