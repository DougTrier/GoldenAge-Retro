/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.goldenageretro.launcher.catalog.timemachine.TimeMachineAssetKeys
import com.goldenageretro.launcher.catalog.timemachine.rememberTimeMachineSprite
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme

internal const val GAME_TIME_MACHINE_BANNER = "view1133-time-machine"

/** Pure layout & year-formatting policy for Game Details Time Machine controls (100% deterministic). */
internal object GameDetailsTimeMachinePolicy {
    const val PAIR_MIN_WIDTH_DP = 200f
    const val WIDE_BANNER_MIN_WIDTH_DP = 290f

    /** Reserve space only for metadata the pane can actually display. LIVE-07. */
    fun metadataReserve(
        remaining: Int, hasDescription: Boolean, hasSummary: Boolean, full: Int, short: Int, controlSpace: Int,
    ): Int {
        val desired = when {
            hasDescription -> minOf(full, remaining / 3)
            hasSummary -> minOf(short, remaining / 5)
            else -> 0
        }
        // A short viewport still needs a readable scroll target for the description.
        return minOf(desired, maxOf(short, remaining - controlSpace))
    }

    /** Pair Settings and Play with... onto one horizontal row when both exist and the pane has comfortable room. */
    fun shouldPairPrimaryControls(maxWidthDp: Float, fontScale: Float, hasPlayWith: Boolean): Boolean {
        if (!hasPlayWith || !maxWidthDp.isFinite()) return false
        val scale = fontScale.coerceAtLeast(1f)
        return maxWidthDp >= PAIR_MIN_WIDTH_DP * scale
    }

    /** Use wide editorial banner copy when the column has enough room for full wording without ellipsis. */
    fun useWideBannerCopy(maxWidthDp: Float, fontScale: Float): Boolean {
        if (!maxWidthDp.isFinite()) return false
        val scale = fontScale.coerceAtLeast(1f)
        return maxWidthDp >= WIDE_BANNER_MIN_WIDTH_DP * scale
    }

    /** Extract a valid historical release year using the canonical Time Machine parser, or null if absent. */
    fun extractReleaseYear(yearRaw: String?): Int? =
        com.goldenageretro.launcher.catalog.timemachine.parseHistoricalYear(yearRaw)
}

/**
 * Paired [Settings | Play with...] control strip (auto-stacks cleanly under narrow widths or enlarged font scales)
 * while keeping [playWithFocus] and [onPlayWithPositioned] identical for gamepad X / return-focus handoff.
 */
@Composable
internal fun GameDetailsPrimaryControlsRow(
    theme: Theme,
    title: String,
    viewOccurrence: Any,
    playWithFocus: FocusRequester,
    hasPlayWith: Boolean,
    admitted: (Any) -> Boolean,
    onOpenSettings: () -> Unit,
    onPlayWithPositioned: (LayoutCoordinates) -> Unit,
    onInvokePlayWith: () -> Unit,
) {
    val fontScale = LocalDensity.current.fontScale
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val paired = GameDetailsTimeMachinePolicy.shouldPairPrimaryControls(
            maxWidthDp = maxWidth.value,
            fontScale = fontScale,
            hasPlayWith = hasPlayWith,
        )
        if (paired) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(ACTION_GRID_GAP),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OwnedAction(
                    stringResource(R.string.view1133_more), theme, viewOccurrence,
                    Modifier.weight(1f), compact = true, fill = true,
                ) { if (admitted(it)) onOpenSettings() }
                OwnedAction(
                    stringResource(R.string.card_play_with), theme, viewOccurrence,
                    Modifier.weight(1f).focusRequester(playWithFocus).onGloballyPositioned(onPlayWithPositioned),
                    compact = true,
                    description = stringResource(R.string.library260_play_with_name, title),
                    fill = true,
                ) { if (admitted(it)) onInvokePlayWith() }
            }
        } else {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                OwnedAction(
                    stringResource(R.string.view1133_more), theme, viewOccurrence,
                    Modifier.fillMaxWidth(), compact = true, fill = true,
                ) { if (admitted(it)) onOpenSettings() }
                if (hasPlayWith) {
                    OwnedAction(
                        stringResource(R.string.card_play_with), theme, viewOccurrence,
                        Modifier.fillMaxWidth().focusRequester(playWithFocus)
                            .onGloballyPositioned(onPlayWithPositioned),
                        compact = true,
                        description = stringResource(R.string.library260_play_with_name, title),
                        fill = true,
                    ) { if (admitted(it)) onInvokePlayWith() }
                }
            }
        }
    }
}

/**
 * Dedicated brass-trimmed Pocket Watch -> Time Machine Daily News banner for Game Details (Option A).
 * Works identically on single-screen handhelds and AYN Thor's bottom companion display (closes details & opens
 * Time Machine Discover on the primary screen).
 */
@Composable
internal fun GameDetailsTimeMachineBanner(
    theme: Theme,
    gameTitle: String,
    mediaYearRaw: String?,
    viewOccurrence: Any,
    admitted: (Any) -> Boolean,
    onOpenTimeMachine: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    var triggered by remember(viewOccurrence) { mutableStateOf(false) }
    val host = LocalView.current
    val watchSprite = rememberTimeMachineSprite(TimeMachineAssetKeys.POCKET_WATCH)
    val a11yDesc = stringResource(R.string.tm_a11y_details_time_machine, gameTitle)
    val releaseYear = remember(mediaYearRaw) { GameDetailsTimeMachinePolicy.extractReleaseYear(mediaYearRaw) }
    val fontScale = LocalDensity.current.fontScale
    val press = rememberOwnedPress(viewOccurrence) { token ->
        if (!triggered && admitted(token)) {
            triggered = true
            HapticFeedbackEngine.emit(host, host.context, HapticCue.TIME_DIAL_DETENT)
            onOpenTimeMachine()
        }
    }
    val shape = RoundedCornerShape(theme.metric(MetricRole.CORNER).dp)
    val touch = theme.metric(MetricRole.ACTION).dp
    val edge = theme.ink(if (focused) ColorRole.FOCUS else ColorRole.ACCENT)
    val brassTint = if (focused) Color(0x2ED4AF37) else Color(0x1BD4AF37)
    val fill = brassTint.compositeOver(theme.ink(ColorRole.SURFACE))

    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val wide = GameDetailsTimeMachinePolicy.useWideBannerCopy(maxWidth.value, fontScale)
        val headline = stringResource(if (wide) R.string.tm_details_title_wide else R.string.tm_details_title_compact)
        val subline = when {
            wide && releaseYear != null -> stringResource(R.string.tm_details_sub_wide_year, releaseYear.toString())
            wide -> stringResource(R.string.tm_details_sub_wide)
            releaseYear != null -> stringResource(R.string.tm_details_sub_compact_year, releaseYear.toString())
            else -> stringResource(R.string.tm_details_sub_compact)
        }
        Box(
            Modifier
                .fillMaxWidth()
                .defaultMinSize(minWidth = touch, minHeight = touch)
                .testTag(GAME_TIME_MACHINE_BANNER)
                .onFocusChanged { focused = it.isFocused }
                .ownedPress(press, Role.Button)
                .semantics { contentDescription = a11yDesc },
            contentAlignment = Alignment.Center,
        ) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .background(fill, shape)
                    .border(theme.metric(MetricRole.OUTLINE).dp, edge, shape)
                    .padding(horizontal = 12.dp, vertical = if (wide) 6.dp else 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(if (wide) 10.dp else 8.dp),
            ) {
                Box(
                    Modifier.size(if (wide) 32.dp else 28.dp).clearAndSetSemantics {},
                    contentAlignment = Alignment.Center,
                ) {
                    if (watchSprite != null) {
                        Image(
                            bitmap = watchSprite,
                            contentDescription = null,
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else {
                        Copy("⏱", theme, MetricRole.BODY, ColorRole.ACCENT, maxLines = 1)
                    }
                }
                Column(
                    Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Copy(
                        headline, theme, MetricRole.CAPTION,
                        if (focused) ColorRole.FOCUS else ColorRole.ACCENT,
                        weight = 700, maxLines = 1,
                    )
                    Copy(
                        subline, theme, MetricRole.CAPTION,
                        if (focused) ColorRole.TEXT else ColorRole.MUTED,
                        maxLines = 1, scale = 0.82f,
                    )
                }
                Box(Modifier.clearAndSetSemantics {}) {
                    Copy(
                        "›", theme, MetricRole.HEAD,
                        if (focused) ColorRole.FOCUS else ColorRole.ACCENT,
                        weight = 700, maxLines = 1, scale = 0.78f,
                    )
                }
            }
        }
    }
}
