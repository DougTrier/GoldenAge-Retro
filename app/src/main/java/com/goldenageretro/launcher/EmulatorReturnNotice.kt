/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.view.View
import androidx.compose.runtime.Composable
import com.goldenageretro.launcher.launch.StillOpenDialog
import com.goldenageretro.launcher.launch.StillOpenNotice
import com.goldenageretro.theme.Theme

/** The shell's one current game-return notice; never a game launch or an emulator-close command. */
@Composable
internal fun EmulatorReturnNotice(theme: Theme, shown: StillOpenNotice.Shown,
    observeWindow: ((View?) -> Unit)? = null, onDone: () -> Unit) {
    // The notice and the selected game's details share Android's real input window stack on either layout.
    CompanionGameDetails { StillOpenDialog(theme, shown, observeWindow = observeWindow, onDone = onDone) }
}
