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
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.goldenageretro.launcher.capture.Capture
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import com.goldenageretro.theme.ThemeColor

/** Where a quick action goes; the shell carries it out. */
internal enum class QuickAction { RandomGame, TheHop, Library, VoiceSearch, Apps, Manual, Settings, Recording }

private data class QuickActionEntry(
    val action: QuickAction,
    val labelRes: Int,
    val glyph: String,
    val primary: Boolean = false,
)

/**
 * Controller quick actions (WF-10, approved C50-R016): the mapped Menu/Start control opens this adaptive
 * quick-jump deck from any page, so Random game, The Hop, Voice search, Capture, and main sections are one press
 * away without scrolling or overflow. Back closes only the menu; focus starts on Random game.
 */
@Composable
internal fun QuickActionsPanel(theme: Theme, onAction: (QuickAction) -> Unit, onClose: () -> Unit) {
    val first = remember { FocusRequester() }
    val recording = Capture.busy
    val rows = listOf(
        QuickActionEntry(QuickAction.RandomGame, R.string.reel_title, "\u2684", primary = true) to
            QuickActionEntry(QuickAction.TheHop, R.string.hop_title, "\u25CE"),
        QuickActionEntry(QuickAction.VoiceSearch, R.string.quick_voice, "\u25C9") to
            QuickActionEntry(QuickAction.Recording, if (recording) R.string.capture_stop else R.string.capture_record, if (recording) "\u25A0" else "\u25CF"),
        QuickActionEntry(QuickAction.Library, R.string.library, "\u25A6") to
            QuickActionEntry(QuickAction.Apps, R.string.apps, "\u25A3"),
        QuickActionEntry(QuickAction.Manual, R.string.manual, "\u25EB") to
            QuickActionEntry(QuickAction.Settings, R.string.settings, "\u2699"),
    )

    Dialog(
        onDismissRequest = onClose,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        LibraryDialogInput()
        RegisterLocalCompanionInput()
        val input = LocalInputModeManager.current
        val window = LocalWindowInfo.current
        // Opened by a controller: after a touch (touch mode) the first action could not take focus, so the first A did
        // nothing (baseline 1101, the emulator capture run). The controller's mode first, then focus once the rows exist.
        LaunchedEffect(window.isWindowFocused) {
            if (window.isWindowFocused) {
                input.requestInputMode(InputMode.Keyboard)
                repeat(10) {
                    withFrameNanos { }
                    if (runCatching { first.requestFocus() }.getOrDefault(false)) return@LaunchedEffect
                }
            }
        }
        val stacked = with(LocalDensity.current) { window.containerSize.width.toDp() < 520.dp * fontScale }
        val corner = theme.metric(MetricRole.CORNER).dp
        val outline = theme.metric(MetricRole.OUTLINE).dp
        Column(
            Modifier
                .padding(horizontal = if (stacked) 12.dp else 24.dp, vertical = 16.dp)
                .widthIn(min = 320.dp, max = 640.dp)
                .fillMaxWidth()
                .themedSurface(theme)
                .border(outline, theme.ink(ColorRole.ACCENT).copy(alpha = 0.85f), RoundedCornerShape(corner))
                .padding(horizontal = if (stacked) 14.dp else 22.dp, vertical = 18.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Copy(stringResource(R.string.quick_title), theme, MetricRole.TITLE, ColorRole.ACCENT)
                    Copy("Jump anywhere \u00B7 B to close", theme, MetricRole.CAPTION, ColorRole.MUTED)
                }
                Action(stringResource(R.string.reel_close), theme, compact = true, action = onClose)
            }
            val music = com.goldenageretro.launcher.hop.LocalHopPlayer.current
            if (music != null && music.kept) {
                Action(stringResource(R.string.hop_player_controls), theme, compact = true, action = {
                    onClose()
                    music.expanded = true
                })
            }
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(theme.ink(ColorRole.ACCENT).copy(alpha = 0.25f)),
            )
            for ((left, right) in rows) {
                if (stacked) {
                    for (entry in listOf(left, right)) {
                        QuickActionTile(
                            entry = entry,
                            theme = theme,
                            modifier = Modifier.fillMaxWidth()
                                .then(if (entry.primary) Modifier.focusRequester(first) else Modifier),
                            onClick = { onAction(entry.action) },
                        )
                    }
                } else Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    QuickActionTile(
                        entry = left,
                        theme = theme,
                        modifier = Modifier.weight(1f).then(if (left.primary) Modifier.focusRequester(first) else Modifier),
                        onClick = { onAction(left.action) },
                    )
                    QuickActionTile(
                        entry = right,
                        theme = theme,
                        modifier = Modifier.weight(1f),
                        onClick = { onAction(right.action) },
                    )
                }
            }
        }
    }
}

@Composable
private fun QuickActionTile(
    entry: QuickActionEntry,
    theme: Theme,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val polished = rememberPolishedButtons()
    val view = LocalView.current
    val context = LocalContext.current

    val shape = RoundedCornerShape((theme.metric(MetricRole.CORNER) * 0.72f).dp)
    val accent = theme.ink(ColorRole.ACCENT)
    val focus = theme.ink(ColorRole.FOCUS)
    val bgColor = when {
        focused -> focus
        entry.primary -> accent.copy(alpha = 0.16f)
        else -> Color.White.copy(alpha = 0.06f)
    }
    val borderColor = when {
        focused -> focus
        entry.primary -> accent.copy(alpha = 0.85f)
        else -> accent.copy(alpha = 0.34f)
    }
    val labelInk = if (focused) {
        ThemeColor.readable(theme.color(ColorRole.BACKGROUND), theme.color(ColorRole.FOCUS), 4.5)
    } else {
        theme.color(ColorRole.TEXT)
    }
    val badgeBg = if (focused) {
        Color(labelInk).copy(alpha = 0.14f)
    } else {
        accent.copy(alpha = if (entry.primary) 0.24f else 0.14f)
    }
    val badgeInk = if (focused) labelInk else theme.color(ColorRole.ACCENT)

    Row(
        modifier
            .height(58.dp)
            .tactileButtonMotion(pressed = pressed, focused = focused, polished = polished)
            .clip(shape)
            .background(bgColor)
            .border(if (focused) 2.dp else 1.25.dp, borderColor, shape)
            .onFocusChanged { focused = it.isFocused }
            .clickable(interactionSource = interaction, indication = null, role = Role.Button) {
                HapticFeedbackEngine.emit(view, context, HapticCue.BUTTON_CLICK)
                onClick()
            }
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(32.dp)
                .clip(CircleShape)
                .background(badgeBg)
                .border(1.dp, Color(badgeInk).copy(alpha = 0.35f), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Copy(entry.glyph, theme, MetricRole.CAPTION, ink = badgeInk, weight = 700)
        }
        Spacer(Modifier.width(12.dp))
        Copy(
            text = stringResource(entry.labelRes),
            theme = theme,
            size = MetricRole.BODY,
            ink = labelInk,
            weight = if (focused || entry.primary) 600 else 500,
            maxLines = 1,
        )
    }
}
