/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme

/**
 * The Manual's active indivisible targets, each by its stable role with its whole measured bounds' height (baseline
 * 180C1, r1): the search band, Clear, each caption, the no-results text, each result or topic row's whole clickable
 * bounds with its padding and action-height minimum, Back, an article's title, and the Settings pane switch. A height
 * is retired when its target leaves or changes role. The article body and the reading page's topics never report:
 * they are read line by line.
 */
internal class ManualFloorUnits {
    private val heights = mutableStateMapOf<Any, Int>()

    fun report(role: Any, tall: Int) {
        if (heights[role] != tall) heights[role] = tall
    }

    fun retire(role: Any) {
        heights.remove(role)
    }

    /** The tallest active target's height in pixels; 0 when none is shown. Reading it observes the heights. */
    val tallest: Int get() = heights.values.maxOrNull() ?: 0
}

internal val LocalManualFloor = compositionLocalOf<ManualFloorUnits?> { null }

/** One target's height reporter under [role], for exactly as long as it is shown with that role. */
@Composable
internal fun rememberManualFloorUnit(role: Any): (Int) -> Unit {
    val units = LocalManualFloor.current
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
 * The size listener of one target under [role] (baseline 180C2): its identity is stable for the target's whole life,
 * reading the latest reporter, so a role change never re-creates the listener. A re-created size listener is called
 * again at once with the same size, which would hide a role change that failed to report (the 179 L14 finding).
 */
@Composable
internal fun rememberManualFloorListener(role: Any): (IntSize) -> Unit {
    val latest = rememberUpdatedState(rememberManualFloorUnit(role))
    return remember { { size: IntSize -> latest.value(size.height) } }
}

/**
 * The floor the Manual page reports to the shell (179C1 `LocalPageFloor`): the larger of the theme's action height and
 * the tallest active target, recomputed whenever a target is measured, retired or the theme changes, so an empty
 * page reports the theme's minimum and never the previous tallest. When the page leaves, it reports the theme's
 * minimum once more, so a stale tall floor is never kept for its next showing.
 */
@Composable
internal fun ManualPageFloor(theme: Theme, content: @Composable () -> Unit) =
    ManualPageFloor(theme, 0.dp, content)

/** The workspace reports its measured toolbar separately from its reader target. */
@Composable
internal fun ManualPageFloor(theme: Theme, chrome: Dp, content: @Composable () -> Unit) {
    val units = remember { ManualFloorUnits() }
    val report = LocalPageFloor.current
    val least = theme.metric(MetricRole.ACTION).dp
    val need: Dp = maxOf(least, with(LocalDensity.current) { units.tallest.toDp() }) + chrome
    SideEffect { report(need) }
    val leaving = rememberUpdatedState(least)
    DisposableEffect(report) { onDispose { report(leaving.value) } }
    CompositionLocalProvider(LocalManualFloor provides units, content = content)
}
