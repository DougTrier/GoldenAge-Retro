/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.setup

import android.text.format.Formatter
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.goldenageretro.launcher.Action
import com.goldenageretro.launcher.Copy
import com.goldenageretro.launcher.LibraryDialogInput
import com.goldenageretro.launcher.R
import com.goldenageretro.launcher.RegisterLocalCompanionInput
import com.goldenageretro.launcher.apps.focusIfPossible
import com.goldenageretro.launcher.goldDialogFrame
import com.goldenageretro.launcher.ink
import com.goldenageretro.launcher.rememberPolishedButtons
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.ElementProperty
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import com.goldenageretro.theme.ThemeElement
import java.text.NumberFormat

/**
 * Explicit-consent post-scan platform picker for Free Box Art (INV-ONB-10 / INV-ONB-15).
 * Uses slim, controller-focusable toggle chips inside a bounded height layout so even 20+ platforms
 * and the bottom Download / Skip footer stay clearly visible on landscape handheld screens.
 */
@Composable
internal fun PostScanArtPickerDialog(
    theme: Theme,
    offer: PostScanArtOffer,
    onDownload: (selectedPlatformIds: Set<String>, chosenLimitBytes: Long?) -> Unit,
    onSkip: () -> Unit,
) {
    val context = LocalContext.current
    val numbers = remember { NumberFormat.getIntegerInstance() }
    var selected by remember(offer) { mutableStateOf(offer.initialSelectedPlatformIds) }
    var chosenCap by remember(offer) { mutableStateOf(offer.currentArtLimitBytes) }
    val primaryFocus = remember { FocusRequester() }
    val selectAllFocus = remember { FocusRequester() }

    val selectedGameCount = remember(offer, selected) {
        offer.platforms.filter { it.platformId in selected }.sumOf { it.gameCount }
    }
    val freeLabel = remember(context, offer.freeSpaceBytes) {
        offer.freeSpaceBytes?.let { Formatter.formatFileSize(context, it) }
    }

    LaunchedEffect(offer) {
        withFrameNanos { }
        withFrameNanos { }
        if (offer.initialSelectedPlatformIds.isNotEmpty()) {
            focusIfPossible(primaryFocus)
        } else {
            focusIfPossible(selectAllFocus)
        }
    }

    Dialog(onDismissRequest = onSkip, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        RegisterLocalCompanionInput()
        LibraryDialogInput()
        val shape = RoundedCornerShape(14.dp)
        val polished = rememberPolishedButtons() &&
            theme.elementValue(ThemeElement.DIALOG, ElementProperty.BORDER) == null
        val frame = if (polished) {
            Modifier.goldDialogFrame(shape, theme.ink(ColorRole.SURFACE))
        } else {
            val edge = theme.element(ThemeElement.DIALOG).border?.let { Color(it) }
                ?: theme.ink(ColorRole.MUTED).copy(alpha = 0.25f)
            Modifier.background(theme.ink(ColorRole.SURFACE), shape).border(1.dp, edge, shape)
        }
        Column(
            Modifier.fillMaxWidth(0.92f).fillMaxHeight(0.90f).then(frame)
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Copy(
                    stringResource(R.string.quick_scan_art_title),
                    theme,
                    color = ColorRole.ACCENT,
                    weight = 700,
                    maxLines = 1,
                )
                Copy(
                    stringResource(
                        R.string.quick_scan_art_selected_summary,
                        numbers.format(selected.size),
                        numbers.format(offer.platforms.size),
                        numbers.format(selectedGameCount),
                    ),
                    theme,
                    MetricRole.CAPTION,
                    ColorRole.MUTED,
                    scale = 0.85f,
                    maxLines = 1,
                )
            }
            val subtitle = if (freeLabel != null) {
                stringResource(
                    R.string.quick_scan_art_subtitle_space,
                    numbers.format(offer.totalEligibleGames),
                    numbers.format(offer.platforms.size),
                    freeLabel,
                )
            } else {
                stringResource(
                    R.string.quick_scan_art_subtitle,
                    numbers.format(offer.totalEligibleGames),
                    numbers.format(offer.platforms.size),
                )
            }
            Copy(subtitle, theme, MetricRole.CAPTION, ColorRole.TEXT, scale = 0.86f, maxLines = 2)
            if (offer.isLargeLibrary) {
                Copy(
                    stringResource(R.string.quick_scan_art_large_library_note),
                    theme,
                    MetricRole.CAPTION,
                    ColorRole.MUTED,
                    scale = 0.84f,
                    maxLines = 1,
                )
            }
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CompactChoiceChip(
                    label = stringResource(R.string.quick_scan_art_select_all),
                    theme = theme,
                    checked = false,
                    modifier = Modifier.focusRequester(selectAllFocus),
                    onClick = { selected = offer.platforms.mapTo(LinkedHashSet()) { it.platformId } },
                )
                CompactChoiceChip(
                    label = stringResource(R.string.quick_scan_art_clear_all),
                    theme = theme,
                    checked = false,
                    onClick = { selected = emptySet() },
                )
            }
            FlowRow(
                Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                for (platform in offer.platforms) {
                    val isChecked = platform.platformId in selected
                    val chipText = stringResource(
                        if (isChecked) R.string.quick_scan_art_platform_checked
                        else R.string.quick_scan_art_platform_unchecked,
                        platform.displayName,
                        numbers.format(platform.gameCount),
                    )
                    CompactChoiceChip(
                        label = chipText,
                        theme = theme,
                        checked = isChecked,
                        onClick = {
                            selected = if (isChecked) selected - platform.platformId else selected + platform.platformId
                        },
                    )
                }
            }
            FlowRow(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                Copy(
                    stringResource(R.string.quick_scan_art_cap_label),
                    theme,
                    MetricRole.CAPTION,
                    ColorRole.MUTED,
                    scale = 0.84f,
                    maxLines = 1,
                )
                for (cap in FirstRunAutoSetup.ART_CAP_CHOICES) {
                    val capLabel = cap?.let { Formatter.formatFileSize(context, it) }
                        ?: stringResource(R.string.art_limit_none)
                    CompactChoiceChip(
                        label = capLabel,
                        theme = theme,
                        checked = chosenCap == cap,
                        onClick = { chosenCap = cap },
                    )
                }
            }
            PostScanArtFooter(
                theme = theme,
                selectedCount = selected.size,
                selectedGameCount = selectedGameCount,
                numbers = numbers,
                primaryFocus = primaryFocus,
                onDownload = { onDownload(selected, chosenCap) },
                onSkip = onSkip,
            )
        }
    }
}

@Composable
private fun PostScanArtFooter(
    theme: Theme,
    selectedCount: Int,
    selectedGameCount: Int,
    numbers: NumberFormat,
    primaryFocus: FocusRequester,
    onDownload: () -> Unit,
    onSkip: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (selectedCount > 0) {
            Action(
                stringResource(R.string.quick_scan_art_download_selected, numbers.format(selectedGameCount)),
                theme,
                modifier = Modifier.focusRequester(primaryFocus),
                primary = true,
                compact = true,
                action = onDownload,
            )
        } else {
            Copy(
                stringResource(R.string.quick_scan_art_pick_one),
                theme,
                MetricRole.CAPTION,
                ColorRole.MUTED,
                scale = 0.86f,
                maxLines = 1,
            )
        }
        Action(stringResource(R.string.quick_scan_art_skip), theme, compact = true, action = onSkip)
    }
}

@Composable
private fun CompactChoiceChip(
    label: String,
    theme: Theme,
    checked: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(8.dp)
    val bg = if (checked) theme.ink(ColorRole.ACCENT) else theme.ink(ColorRole.INSET).copy(alpha = 0.88f)
    val borderColor = when {
        focused -> theme.ink(ColorRole.FOCUS)
        checked -> theme.ink(ColorRole.ACCENT)
        else -> theme.ink(ColorRole.ACCENT).copy(alpha = 0.45f)
    }
    val textColor = if (checked) ColorRole.SURFACE else ColorRole.TEXT
    Box(
        modifier
            .clip(shape)
            .onFocusChanged { focused = it.isFocused }
            .semantics { selected = checked }
            .clickable(role = Role.Checkbox, onClick = onClick)
            .background(bg, shape)
            .border(if (focused) 2.dp else 1.dp, borderColor, shape)
            .padding(horizontal = 9.dp, vertical = 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        Copy(
            label,
            theme,
            MetricRole.CAPTION,
            textColor,
            weight = if (checked) 700 else 500,
            scale = 0.84f,
            maxLines = 1,
        )
    }
}
