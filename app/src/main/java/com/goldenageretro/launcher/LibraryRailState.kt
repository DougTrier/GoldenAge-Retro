/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme

internal val COLLAPSED_RAIL_WIDTH = 38.dp
internal const val COMPACT_POCKET_WATCH_DP = 34f
internal const val COMPACT_CARD_GAP_DP = 4f
internal const val COMPACT_CARD_SPRITE_WIDTH_DP = 58f
internal const val COMPACT_CLASSIC_BTN_WIDTH_DP = 56f

/**
 * Persists whether the wide-screen Library left platform rail is collapsed so the card viewport can
 * expand to 3 full cards across, extra Grid columns, and full-width Carousel browsing (INV-55 durable commit).
 */
internal object LibraryRailPrefs {
    private const val PREFS = "library-rail"
    private const val KEY_COLLAPSED = "collapsed"

    var collapsed by mutableStateOf<Boolean?>(null)
        private set

    fun isCollapsed(context: Context): Boolean = collapsed ?: prefs(context).getBoolean(KEY_COLLAPSED, false)

    fun setCollapsed(context: Context, value: Boolean): Boolean {
        val saved = prefs(context).edit().putBoolean(KEY_COLLAPSED, value).commit()
        if (saved) collapsed = value
        return saved
    }

    internal fun resetForTest() {
        collapsed = null
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}

/**
 * Pure deterministic column calculation for Library List/Full-Cards view:
 * - Portrait / narrow displays: 1 card across
 * - Wide displays with collapsed platform rail (`>= 560 dp` viewport width, e.g. 16:9 handhelds): 3 full cards across
 * - Extra-wide displays with expanded rail (`>= 680 dp` viewport width, e.g. tablets): 3 full cards across
 * - Standard wide displays with expanded rail (or compact 4:3 screens): 2 cards across
 */
internal fun libraryListCardColumns(
    narrow: Boolean,
    availableWidthDp: Float,
    railCollapsed: Boolean,
): Int = when {
    narrow -> 1
    railCollapsed && availableWidthDp >= 560f -> 3
    !railCollapsed && availableWidthDp >= 680f -> 3
    else -> 2
}

/** Minimum horizontal dp required for Pocket Watch + Favorite + Play to share one compact single row. */
internal fun compactCardFooterRequiredWidthDp(useSprites: Boolean): Float {
    val btnW = if (useSprites) COMPACT_CARD_SPRITE_WIDTH_DP else COMPACT_CLASSIC_BTN_WIDTH_DP
    return COMPACT_POCKET_WATCH_DP + COMPACT_CARD_GAP_DP + btnW + COMPACT_CARD_GAP_DP + btnW
}

/**
 * Compact focusable collapse button placed inside the expanded Library platform sidebar footer.
 * Note: omits redundant `.focusable()` before `.clickable()` so Gamepad A / DPAD_CENTER activates cleanly (RAIL-01).
 */
@Composable
internal fun LibraryRailCollapseButton(
    theme: Theme,
    onCollapse: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var focused by remember { mutableStateOf(false) }
    val view = LocalView.current
    val context = LocalContext.current
    val desc = stringResource(R.string.rail_hide_desc)
    val shape = RoundedCornerShape(6.dp)
    val border = if (focused) theme.ink(ColorRole.FOCUS) else theme.ink(ColorRole.ACCENT).copy(alpha = 0.55f)
    val fill = if (focused) {
        theme.ink(ColorRole.FOCUS).copy(alpha = 0.22f)
    } else {
        theme.ink(ColorRole.SURFACE).copy(alpha = 0.55f)
    }
    Box(
        modifier
            .defaultMinSize(minWidth = 42.dp, minHeight = 40.dp)
            .clip(shape)
            .background(fill, shape)
            .border(width = if (focused) 2.dp else 1.dp, color = border, shape = shape)
            .onFocusChanged { focused = it.isFocused }
            .semantics { contentDescription = desc }
            .clickable(role = Role.Button) {
                HapticFeedbackEngine.emit(view, context, HapticCue.BUTTON_CLICK)
                onCollapse()
            }
            .padding(horizontal = 8.dp, vertical = 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.clearAndSetSemantics {}) {
            Copy(
                text = "◀",
                theme = theme,
                size = MetricRole.CAPTION,
                color = if (focused) ColorRole.FOCUS else ColorRole.ACCENT,
                weight = 700,
                maxLines = 1,
            )
        }
    }
}

/**
 * Slim left-edge vertical expand dock shown when the wide-screen Library platform rail is collapsed.
 * Supports both touch and D-pad Left + Gamepad A activation without stranding focus (RAIL-01, RAIL-02).
 */
@Composable
internal fun CollapsedLibraryRailHandle(
    theme: Theme,
    activeLabel: String,
    focusRequester: FocusRequester,
    onFocusStateChanged: (Boolean) -> Unit,
    onExpand: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var focused by remember { mutableStateOf(false) }
    val view = LocalView.current
    val context = LocalContext.current
    val desc = stringResource(R.string.rail_show_desc, activeLabel)
    val shape = RoundedCornerShape(theme.metric(MetricRole.CORNER).dp)
    val borderColor = if (focused) theme.ink(ColorRole.FOCUS) else theme.ink(ColorRole.ACCENT).copy(alpha = 0.45f)
    val fillColor = if (focused) {
        theme.glass().copy(alpha = (theme.glass().alpha + 0.14f).coerceAtMost(1f))
    } else {
        theme.glass()
    }
    val badgeLetter = activeLabel.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "A"

    Column(
        modifier
            .width(COLLAPSED_RAIL_WIDTH)
            .fillMaxHeight()
            .clip(shape)
            .background(fillColor, shape)
            .border(width = if (focused) 2.dp else 1.dp, color = borderColor, shape = shape)
            .focusRequester(focusRequester)
            .onFocusChanged {
                focused = it.isFocused
                onFocusStateChanged(it.isFocused)
            }
            .semantics { contentDescription = desc }
            .clickable(role = Role.Button) {
                HapticFeedbackEngine.emit(view, context, HapticCue.BUTTON_CLICK)
                onExpand()
            }
            .padding(vertical = 10.dp, horizontal = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        Box(Modifier.clearAndSetSemantics {}) {
            Copy(
                text = "▸",
                theme = theme,
                size = MetricRole.BODY,
                color = if (focused) ColorRole.FOCUS else ColorRole.ACCENT,
                weight = 700,
                maxLines = 1,
            )
        }
        Column(
            Modifier.clearAndSetSemantics {},
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Copy(
                text = badgeLetter,
                theme = theme,
                size = MetricRole.CAPTION,
                color = ColorRole.TEXT,
                weight = 700,
                maxLines = 1,
            )
            Copy(
                text = "⋮",
                theme = theme,
                size = MetricRole.CAPTION,
                color = ColorRole.MUTED,
                weight = 700,
                maxLines = 1,
            )
        }
        Box(Modifier.clearAndSetSemantics {}) {
            Copy(
                text = "▸",
                theme = theme,
                size = MetricRole.CAPTION,
                color = if (focused) ColorRole.FOCUS else ColorRole.MUTED,
                weight = 700,
                maxLines = 1,
            )
        }
    }
}
