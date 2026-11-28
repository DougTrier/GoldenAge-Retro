/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.keys

import androidx.compose.runtime.Composable

/** Presentation slots preserve the original compact introduction → fields → feedback order. */
internal data class AccountEntry875(
    val information: @Composable () -> Unit, val fields: @Composable () -> Unit,
    val feedback: @Composable () -> Unit = {},
)
