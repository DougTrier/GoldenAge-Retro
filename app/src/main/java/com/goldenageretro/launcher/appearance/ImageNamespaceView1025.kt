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
internal fun ImageNamespaceView1025(theme: Theme, status: ImageStatus1013,
    entry: ImageArchiveEntry1016, control: ImageControl1014) {
    if (!ImageNamespaceChecks1025.admits(status.snapshot, entry)) return
    ImageAction1014(theme, status, R.string.image1025_review) {
        control.operate(status, ImageOperation1013.ReviewNamespace, entry)
    }
    ImageNestedView1027(theme, status, entry, control)
    val review = entry.namespaceReview1025 ?: return
    Copy(stringResource(R.string.image1025_scope), theme, MetricRole.CAPTION, ColorRole.MUTED)
    if (review.failed) Copy(stringResource(R.string.image1025_failed), theme, MetricRole.CAPTION)
    if (review.conflicting) Copy(stringResource(R.string.image1025_conflicting), theme, MetricRole.CAPTION)
    for (slot in review.slots) {
        val label = when (slot.slot) {
            "active.json" -> R.string.image1025_current
            "active.json.new" -> R.string.image1025_interrupted
            "active.json.bak" -> R.string.image1025_backup
            else -> R.string.image1025_selected
        }
        Copy(stringResource(label), theme, MetricRole.CAPTION, ColorRole.ACCENT)
        when (slot.state) {
            ImageNamespaceState1025.Missing ->
                Copy(stringResource(R.string.image1025_missing), theme, MetricRole.CAPTION)
            ImageNamespaceState1025.Unreadable1025 ->
                Copy(stringResource(R.string.image1025_unreadable), theme, MetricRole.CAPTION)
            ImageNamespaceState1025.Loaded -> ImageArchiveRecord1016(theme, slot.record)
        }
        ImageNamespaceAction1026(theme, status, entry, slot, control)
    }
}
