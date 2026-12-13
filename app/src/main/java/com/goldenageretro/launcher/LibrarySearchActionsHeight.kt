/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import com.goldenageretro.theme.ThemeElement
import com.goldenageretro.theme.TypeRole

internal val SEARCH_TALK_INSET = 4.dp

/** Reuse the shell's hot-plug observer. Both measurement and drawing use the very same label. */
@Composable
internal fun searchTalkLabel(): String {
    val hasPad = (LocalActivity.current as? MainActivity)?.hasGamepadButtons == true
    return stringResource(if (hasPad) R.string.browser_hold_y else R.string.voice_hold)
}

/** Keeps the compact band unless actual secondary text and its padding need more height. */
@Composable
internal fun searchActionTextNeedsHeight(
    theme: Theme, minimumBand: Dp, measurer: TextMeasurer, talkLabel: String,
): Boolean {
    val type = theme.typography(TypeRole.BODY)
    val caption = theme.metric(MetricRole.CAPTION)
    val style = TextStyle(fontSize = caption.sp, fontFamily = fontFamily(type), fontWeight = FontWeight(type.weight))
    val buttonType = if (theme.element(ThemeElement.BUTTON).fill == null) type else type.copy(weight = 600)
    val letters = measurer.measure(stringResource(R.string.browser_letters), style.copy(
        fontSize = (caption * COMPACT_TEXT).sp, fontFamily = fontFamily(buttonType),
        fontWeight = FontWeight(buttonType.weight)))
    val talk = measurer.measure(talkLabel, style)
    return with(LocalDensity.current) {
        maxOf(letters.size.height, talk.size.height + SEARCH_TALK_INSET.roundToPx() * 2) > minimumBand.roundToPx()
    }
}
