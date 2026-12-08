/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.recovery

import android.view.KeyEvent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/*
 * The minimal screen's colours and sizes are the default theme's values written here on purpose: this screen must draw
 * when the theme system, the database and every saved setting are broken (IMPLEMENTATION-BASELINE-54 decision 5).
 */
internal object RecoveryPalette {
    val Background = Color(0xFF071327)
    val Surface = Color(0xFF10233D)
    val Text = Color(0xFFEEF4FF)
    val Muted = Color(0xFFBCCFE3)
    val Accent = Color(0xFFF1CF8D)
    val Focus = Color(0xFF6AF5EB)
}

@Composable
internal fun Line(text: String, size: Int, color: Color, bold: Boolean = false) {
    BasicText(
        text = text,
        modifier = Modifier.fillMaxWidth(),
        style = TextStyle(
            color = color,
            fontSize = size.sp,
            fontWeight = if (bold) FontWeight.SemiBold else FontWeight.Normal,
        ),
    )
}

@Composable
internal fun Choice(
    label: String,
    modifier: Modifier = Modifier,
    primary: Boolean = false,
    enabled: Boolean = true,
    actionToken: Long,
    viewToken: Long,
    mode: RecoveryMode,
    admitAction: (Long, Long, RecoveryMode) -> Boolean,
    action: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    var keyPress by remember { mutableStateOf<ChoicePress?>(null) }
    val edge = if (!enabled) RecoveryPalette.Muted.copy(alpha = 0.4f)
        else if (focused) RecoveryPalette.Focus else RecoveryPalette.Accent
    fun activate() {
        if (enabled && admitAction(actionToken, viewToken, mode)) action()
    }

    Box(
        modifier = modifier
            .onFocusChanged {
                focused = it.isFocused
                if (!focused) keyPress = null
            }
            .then(
                if (primary) Modifier.background(edge, RoundedCornerShape(16.dp))
                else Modifier.border(2.dp, edge, RoundedCornerShape(16.dp)),
            )
            .semantics {
                role = Role.Button
                if (!enabled) disabled()
                onClick {
                    if (enabled) activate()
                    enabled
                }
            }
            .onPreviewKeyEvent { event ->
                val native = event.nativeKeyEvent
                val activation = native.keyCode in setOf(
                    KeyEvent.KEYCODE_DPAD_CENTER,
                    KeyEvent.KEYCODE_ENTER,
                    KeyEvent.KEYCODE_NUMPAD_ENTER,
                    KeyEvent.KEYCODE_SPACE,
                    KeyEvent.KEYCODE_BUTTON_A,
                )
                if (!activation) return@onPreviewKeyEvent false
                when (event.type) {
                    KeyEventType.KeyDown -> {
                        keyPress = if (enabled && native.repeatCount == 0 &&
                            native.flags and KeyEvent.FLAG_CANCELED == 0
                        ) {
                            ChoicePress(native.keyCode, native.deviceId, native.source, native.downTime, ::activate)
                        } else null
                    }
                    KeyEventType.KeyUp -> {
                        val captured = keyPress
                        keyPress = null
                        if (enabled && captured != null && captured.code == native.keyCode &&
                            captured.deviceId == native.deviceId && captured.source == native.source &&
                            captured.downTime == native.downTime && native.flags and KeyEvent.FLAG_CANCELED == 0
                        ) captured.complete()
                    }
                }
                true
            }
            .focusable(enabled)
            .pointerInput(enabled, actionToken, viewToken, mode) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    if (enabled) {
                        down.consume()
                        val up = waitForUpOrCancellation()
                        if (up != null) {
                            up.consume()
                            activate()
                        }
                    }
                }
            }
            .defaultMinSize(minHeight = 48.dp)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        val textColor = if (!enabled) RecoveryPalette.Muted.copy(alpha = 0.6f)
            else if (primary) RecoveryPalette.Background
            else if (focused) RecoveryPalette.Focus
            else RecoveryPalette.Text
        Line(label, 15, textColor, bold = primary)
    }
}
