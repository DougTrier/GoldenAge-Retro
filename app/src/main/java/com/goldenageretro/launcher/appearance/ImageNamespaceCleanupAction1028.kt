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
import com.goldenageretro.launcher.R
import com.goldenageretro.theme.Theme

@Composable
internal fun ImageNamespaceCleanupAction1028(theme: Theme, status: ImageStatus1013, entry: ImageArchiveEntry1016,
    group: ImageNestedEntry1027, control: ImageControl1014) {
    val slot = group.slots.firstOrNull { ImageNamespaceCleanupChecks1028.admits(status.snapshot, entry, it) }
    if (slot != null) ImageAction1014(theme, status, R.string.image1018_clean) {
        control.operate(status, ImageOperation1013.ReclaimNamespace, entry, slot)
    }
}
