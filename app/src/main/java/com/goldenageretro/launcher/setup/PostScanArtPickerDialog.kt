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
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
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
 * Lets the user choose exact platforms and an optional storage cap before downloading any artwork,
 * protecting large libraries (e.g., 7,500 games) from unexpected storage usage.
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
        val shape = RoundedCornerShape(16.dp)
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
            Modifier.fillMaxWidth(0.90f).then(frame).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Copy(
                stringResource(R.string.quick_scan_art_title),
                theme,
                color = ColorRole.ACCENT,
                weight = 700,
                maxLines = 1,
            )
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
            Copy(subtitle, theme, MetricRole.CAPTION, ColorRole.TEXT, maxLines = 3)
            if (offer.isLargeLibrary) {
                Copy(
                    stringResource(R.string.quick_scan_art_large_library_note),
                    theme,
                    MetricRole.CAPTION,
                    ColorRole.MUTED,
                    maxLines = 2,
                )
            }
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Action(
                    stringResource(R.string.quick_scan_art_select_all),
                    theme,
                    modifier = Modifier.focusRequester(selectAllFocus),
                    compact = true,
                ) {
                    selected = offer.platforms.mapTo(LinkedHashSet()) { it.platformId }
                }
                Action(stringResource(R.string.quick_scan_art_clear_all), theme, compact = true) {
                    selected = emptySet()
                }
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
                    maxLines = 1,
                )
            }
            FlowRow(
                Modifier.fillMaxWidth().heightIn(max = 200.dp).verticalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                for (platform in offer.platforms) {
                    val isChecked = platform.platformId in selected
                    val chipText = stringResource(
                        if (isChecked) R.string.quick_scan_art_platform_checked
                        else R.string.quick_scan_art_platform_unchecked,
                        platform.displayName,
                        numbers.format(platform.gameCount),
                    )
                    Action(chipText, theme, primary = isChecked, compact = true) {
                        selected = if (isChecked) selected - platform.platformId else selected + platform.platformId
                    }
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Copy(
                    stringResource(R.string.quick_scan_art_cap_label),
                    theme,
                    MetricRole.CAPTION,
                    ColorRole.MUTED,
                    maxLines = 1,
                )
                FlowRow(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    for (cap in FirstRunAutoSetup.ART_CAP_CHOICES) {
                        val capLabel = cap?.let { Formatter.formatFileSize(context, it) }
                            ?: stringResource(R.string.art_limit_none)
                        Action(capLabel, theme, primary = chosenCap == cap, compact = true) {
                            chosenCap = cap
                        }
                    }
                }
            }
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (selected.isNotEmpty()) {
                    Action(
                        stringResource(
                            R.string.quick_scan_art_download_selected,
                            numbers.format(selectedGameCount),
                        ),
                        theme,
                        modifier = Modifier.focusRequester(primaryFocus),
                        primary = true,
                    ) {
                        onDownload(selected, chosenCap)
                    }
                } else {
                    Copy(
                        stringResource(R.string.quick_scan_art_pick_one),
                        theme,
                        MetricRole.CAPTION,
                        ColorRole.MUTED,
                        maxLines = 2,
                    )
                }
                Action(stringResource(R.string.quick_scan_art_skip), theme, action = onSkip)
            }
        }
    }
}
