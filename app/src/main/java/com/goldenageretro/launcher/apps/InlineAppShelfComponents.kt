/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.apps

import android.view.KeyEvent
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.goldenageretro.launcher.CARD_LINE
import com.goldenageretro.launcher.CARD_TITLE
import com.goldenageretro.launcher.CardButton
import com.goldenageretro.launcher.Copy
import com.goldenageretro.launcher.LibraryDialogInput
import com.goldenageretro.launcher.LocalPrimary
import com.goldenageretro.launcher.ManualGlassBadge
import com.goldenageretro.launcher.Panel
import com.goldenageretro.launcher.R
import com.goldenageretro.launcher.RegisterLocalCompanionInput
import com.goldenageretro.launcher.ReleaseTitle
import com.goldenageretro.launcher.elementShape
import com.goldenageretro.launcher.glass
import com.goldenageretro.launcher.ink
import com.goldenageretro.launcher.rememberAnimatedColor
import com.goldenageretro.launcher.tight
import com.goldenageretro.launcher.update.EmulatorDownloadProgress
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.ElementProperty
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import com.goldenageretro.theme.ThemeElement
import com.goldenageretro.theme.ThemeLabel

/**
 * Shared Midnight-Glass dialog shell that wires controller focus ([LocalPrimary]), companion input
 * mirroring, and bounded responsive sizing so every modal works identically on touch, gamepad, and TV.
 */
@Composable
internal fun InlineDialogFrame(
    theme: Theme,
    onDismiss: () -> Unit,
    maxWidth: Dp = 860.dp,
    heightFraction: Float? = null,
    content: @Composable ColumnScope.(FocusRequester) -> Unit,
) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        LibraryDialogInput()
        RegisterLocalCompanionInput()
        val initialFocus = remember { FocusRequester() }
        val window = LocalWindowInfo.current
        LaunchedEffect(window.isWindowFocused) {
            if (window.isWindowFocused) runCatching { initialFocus.requestFocus() }
        }
        val boxModifier = Modifier
            .widthIn(max = maxWidth)
            .then(if (heightFraction != null) Modifier.fillMaxHeight(heightFraction) else Modifier)
            .padding(horizontal = 16.dp, vertical = 10.dp)
        CompositionLocalProvider(LocalPrimary provides initialFocus) {
            Box(boxModifier) {
                Panel(theme) {
                    content(initialFocus)
                }
            }
        }
    }
}

/** Shared verified APK download & signature-verification progress banner. */
@Composable
internal fun ApkDownloadProgressBanner(theme: Theme, progress: EmulatorDownloadProgress) {
    val shape = elementShape(theme, theme.element(ThemeElement.BUTTON).round)
    val trackShape = RoundedCornerShape(999.dp)
    val fraction = progress.fraction
    val verifying = progress.phase == "Verifying"
    Column(
        Modifier
            .fillMaxWidth()
            .background(theme.ink(ColorRole.INSET).copy(alpha = 0.90f), shape)
            .border(1.dp, theme.ink(ColorRole.FOCUS).copy(alpha = 0.55f), shape)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Copy(
                progress.summaryText(), theme, MetricRole.CAPTION, ColorRole.FOCUS,
                weight = 700, scale = 0.86f, maxLines = 1,
            )
            Spacer(Modifier.weight(1f))
            val badge = when {
                verifying -> "VERIFYING"
                fraction != null -> "${(fraction * 100f).toInt()}%"
                else -> "WORKING"
            }
            ManualGlassBadge(theme, badge, accent = true)
        }
        Box(
            Modifier
                .fillMaxWidth()
                .height(7.dp)
                .clip(trackShape)
                .background(theme.ink(ColorRole.MUTED).copy(alpha = 0.25f)),
        ) {
            val fillWidth = when {
                verifying -> 1f
                fraction != null -> fraction.coerceIn(0.05f, 1f)
                else -> 0.35f
            }
            Box(
                Modifier
                    .fillMaxWidth(fillWidth)
                    .fillMaxHeight()
                    .clip(trackShape)
                    .background(theme.ink(if (verifying) ColorRole.FOCUS else ColorRole.ACCENT)),
            )
        }
    }
}

/**
 * Shared full-size Midnight-Glass shelf card used by both Native Ports and PC & Steam inline panes
 * so they match [com.goldenageretro.launcher.ShelfCard] in focus treatment, semantics, and controller input.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun InlineAppShelfCard(
    theme: Theme,
    title: String,
    subtitle: String,
    badge: String,
    badgeAccent: Boolean,
    iconPackage: String?,
    ordinal: Long,
    onPlay: () -> Unit,
    onManage: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var focused by remember { mutableStateOf(false) }
    var selectHeld by remember { mutableStateOf(false) }
    val style = theme.element(ThemeElement.GAME_CARD)
    fun set(p: ElementProperty) = theme.elementValue(ThemeElement.GAME_CARD, p) != null
    val shape = if (set(ElementProperty.ROUND)) elementShape(theme, style.round)
        else RoundedCornerShape(theme.metric(MetricRole.CORNER).dp)
    val cardFill = if (set(ElementProperty.FILL)) {
        style.fill?.let { Color(theme.surfaceFill(it)) } ?: theme.glass()
    } else theme.glass()
    val restEdge = if (set(ElementProperty.BORDER)) {
        Color(style.border ?: theme.color(ColorRole.SURFACE))
    } else theme.ink(ColorRole.SURFACE).copy(alpha = 0.35f)
    val borderWidth = if (focused) (theme.metric(MetricRole.OUTLINE) + 1).dp else theme.metric(MetricRole.OUTLINE).dp
    val edgeState = rememberAnimatedColor(if (focused) theme.ink(ColorRole.FOCUS) else restEdge)
    val surfaceState = rememberAnimatedColor(
        if (focused) cardFill.copy(alpha = (cardFill.alpha + 0.08f).coerceAtMost(1f)) else cardFill,
    )
    val playLabel = theme.label(ThemeLabel.PLAY) ?: stringResource(R.string.action_play_label)
    val manageLabel = stringResource(R.string.action_manage_label)

    Column(
        modifier
            .fillMaxWidth()
            .semantics { contentDescription = "$title, $subtitle" }
            .drawWithCache {
                val outline = shape.createOutline(size, layoutDirection, this)
                val stroke = Stroke(width = borderWidth.toPx())
                onDrawWithContent {
                    drawOutline(outline, color = surfaceState.value)
                    drawContent()
                    drawOutline(outline, color = edgeState.value, style = stroke)
                }
            }
            .onFocusChanged {
                focused = it.isFocused
                if (!it.isFocused) selectHeld = false
            }
            .combinedClickable(role = Role.Button, onLongClick = onManage, onClick = onManage)
            .onPreviewKeyEvent { ev ->
                val native = ev.nativeKeyEvent
                if (native.keyCode != KeyEvent.KEYCODE_BUTTON_SELECT) return@onPreviewKeyEvent false
                if (ev.type == KeyEventType.KeyDown) {
                    if (native.repeatCount == 0) selectHeld = true
                    return@onPreviewKeyEvent true
                }
                if (ev.type == KeyEventType.KeyUp) {
                    val fire = selectHeld && !native.isCanceled
                    selectHeld = false
                    if (fire) onManage()
                    return@onPreviewKeyEvent true
                }
                false
            }
            .padding(theme.tight() / 1.5f),
        verticalArrangement = Arrangement.spacedBy(theme.tight() / 1.5f),
    ) {
        Box(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .background(theme.ink(ColorRole.BACKGROUND).copy(alpha = 0.35f), RoundedCornerShape(9.dp)),
            contentAlignment = Alignment.Center,
        ) {
            iconPackage?.let { NativePortIcon(it, sizeDp = 76) }
            Box(Modifier.align(Alignment.TopEnd).padding(6.dp)) {
                ManualGlassBadge(theme, badge, accent = badgeAccent)
            }
        }
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(theme.tight() / 1.5f),
            verticalAlignment = Alignment.Bottom,
        ) {
            Column(Modifier.weight(1f)) {
                ReleaseTitle(theme, title, ordinal, weight = 700, maxLines = 1, scale = CARD_TITLE)
                Copy(subtitle, theme, MetricRole.CAPTION, ColorRole.MUTED, maxLines = 1, scale = CARD_LINE)
            }
            CardButton(
                theme, "⋯", ThemeElement.FAVORITE_BUTTON, manageLabel, Modifier,
                description = "$manageLabel $title", onClick = onManage,
            )
            CardButton(
                theme, "▶", ThemeElement.PLAY_BUTTON, playLabel, Modifier,
                description = "$playLabel $title", onClick = onPlay,
            )
        }
    }
}
