/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.goldenageretro.launcher.appearance

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.goldenageretro.launcher.Copy
import com.goldenageretro.launcher.R
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme

@Composable
internal fun ImageNestedView1027(theme: Theme, status: ImageStatus1013,
    entry: ImageArchiveEntry1016, control: ImageControl1014) {
    val history = entry.nestedHistory1027
    AppearanceButtons872(theme) {
        for ((operation, label) in imageNestedActions1027(history != null)) {
            if (ImageNestedOps1027.admits(status.snapshot, entry, operation)) ImageAction1014(theme, status, label) {
                control.operate(status, operation, entry)
            }
        }
    }
    if (history == null) return
    Copy(stringResource(R.string.image1027_scope), theme, MetricRole.CAPTION, ColorRole.MUTED)
    Copy(stringResource(R.string.image1027_page, history.page + 1, history.pages), theme, MetricRole.CAPTION)
    if (history.failed) Copy(stringResource(R.string.image1027_failed), theme, MetricRole.CAPTION)
    if (history.entries.isEmpty()) Copy(stringResource(R.string.image1027_empty), theme, MetricRole.CAPTION)
    for (group in history.entries) ImageNestedGroup1027(theme, status, entry, group, control)
}

@Composable
private fun ImageNestedGroup1027(theme: Theme, status: ImageStatus1013, entry: ImageArchiveEntry1016,
    group: ImageNestedEntry1027, control: ImageControl1014) {
    Copy(group.name, theme, MetricRole.CAPTION, ColorRole.ACCENT)
    Copy(stringResource(if (group.kind == ImageArchiveKind1016.Discarded) R.string.image1016_discarded
        else R.string.image1016_receipt), theme, MetricRole.CAPTION)
    if (group.unreadable) Copy(stringResource(R.string.image1027_unreadable), theme, MetricRole.CAPTION)
    for (slot in group.slots) ImageNestedSlotView1027(theme, status, entry, slot, control)
    ImageNamespaceCleanupAction1028(theme, status, entry, group, control)
    ImageKeptStart1029(theme, status, entry, group.kept1029, control)
}

@Composable
private fun ImageNestedSlotView1027(theme: Theme, status: ImageStatus1013, entry: ImageArchiveEntry1016,
    slot: ImageNamespaceSlot1025, control: ImageControl1014) {
    val label = when (slot.slot.substringAfterLast('/')) {
        "active.json" -> R.string.image1025_current
        "active.json.new" -> R.string.image1025_interrupted
        "active.json.bak" -> R.string.image1025_backup
        "record" -> R.string.image1027_discarded_status
        else -> R.string.image1025_selected
    }
    Copy(stringResource(label), theme, MetricRole.CAPTION, ColorRole.ACCENT)
    when (slot.state) {
        ImageNamespaceState1025.Loaded -> ImageArchiveRecord1016(theme, slot.record)
        ImageNamespaceState1025.Missing -> Copy(stringResource(R.string.image1025_missing), theme, MetricRole.CAPTION)
        ImageNamespaceState1025.Unreadable1025 ->
            Copy(stringResource(R.string.image1025_unreadable), theme, MetricRole.CAPTION)
    }
    ImageNamespaceAction1026(theme, status, entry, slot, control)
}

private fun imageNestedActions1027(started: Boolean) = listOf(
    ImageOperation1013.BrowseNestedHistory to if (started) R.string.image1027_start else R.string.image1027_browse,
    ImageOperation1013.RefreshNestedHistory to R.string.image1027_refresh,
    ImageOperation1013.EarlierNestedPage to R.string.image1027_previous,
    ImageOperation1013.LaterNestedPage to R.string.image1027_next,
    ImageOperation1013.EarlierNestedBatch to R.string.image1027_earlier,
    ImageOperation1013.LaterNestedBatch to R.string.image1027_later)
