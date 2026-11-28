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
internal fun ImageNamespaceAction1026(theme: Theme, status: ImageStatus1013, entry: ImageArchiveEntry1016,
    slot: ImageNamespaceSlot1025, control: ImageControl1014) {
    if (!ImageNamespaceRestoreChecks1026.admits(status.snapshot, entry, slot)) return
    val label = when (slot.slot.substringAfterLast('/')) {
        "active.json" -> R.string.image1026_current
        "active.json.new" -> R.string.image1026_interrupted
        "active.json.bak" -> R.string.image1026_backup
        else -> R.string.image1026_selected
    }
    Copy(stringResource(R.string.image1026_scope), theme, MetricRole.CAPTION, ColorRole.MUTED)
    ImageAction1014(theme, status, label) {
        control.operate(status, ImageOperation1013.RestoreNamespace, entry, slot)
    }
}
