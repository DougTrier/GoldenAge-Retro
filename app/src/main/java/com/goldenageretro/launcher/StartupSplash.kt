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
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Grace period before showing Safe Recovery escapes during a normal healthy cold boot (INV-ONB-07). */
internal const val STARTUP_RECOVERY_GRACE_MS = 3_500L

/**
 * INV-ONB-07: Normal cold boot displays a calm branded splash instead of flashing Safe Recovery
 * buttons (`Change Home app`, `App info`). Any startup failure, restore, upgrade, or stall past
 * [STARTUP_RECOVERY_GRACE_MS] falls through immediately to `RecoveryScreen` (preserving INV-23).
 */
internal fun shouldShowStartupSplash(
    startupReady: Boolean,
    startupFailed: Boolean,
    restoring: Boolean,
    upgrading: Boolean,
    graceElapsed: Boolean,
): Boolean = !startupReady && !startupFailed && !restoring && !upgrading && !graceElapsed

/** Minimal zero-DB, zero-theme branded startup splash shown during healthy cold startup (INV-ONB-07). */
@Composable
internal fun CalmStartupSplash() {
    Box(
        modifier = Modifier.fillMaxSize().background(Color(0xFF071222)).padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            BasicText(
                text = stringResource(R.string.brand_wordmark),
                style = TextStyle(
                    color = Color(0xFFE9C46A),
                    fontSize = 30.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 2.sp,
                ),
            )
            BasicText(
                text = stringResource(R.string.recovery_starting_title),
                style = TextStyle(
                    color = Color(0xFF9FB4CC),
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                ),
            )
        }
    }
}
