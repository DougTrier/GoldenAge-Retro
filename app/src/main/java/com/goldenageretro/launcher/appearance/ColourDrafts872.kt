/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import androidx.compose.runtime.mutableStateMapOf
import com.goldenageretro.theme.ColorRole

/** Only a draft for this exact role/baseline may populate its editor; selecting another property never discards it. */
internal class ColourDrafts872 {
    private val drafts = mutableStateMapOf<ColorRole, Pair<String, String>>()
    fun value(role: ColorRole, baseline: String): String =
        drafts[role]?.takeIf { it.first == baseline }?.second ?: baseline
    fun update(role: ColorRole, baseline: String, typed: String) { drafts[role] = baseline to typed }
}
