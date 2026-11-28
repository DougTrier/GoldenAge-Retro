/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Reveal the requested input after its resized scrolling ancestor is placed; never requests focus or a write. */
@Composable
internal fun Modifier.gameEditReveal1184(typing: Boolean, viewportHeight: Dp): Modifier {
    val requester = remember { BringIntoViewRequester() }
    LaunchedEffect(typing, viewportHeight) {
        if (typing) {
            withFrameNanos { }
            requester.bringIntoView()
        }
    }
    return bringIntoViewRequester(requester).padding(bottom = if (typing) HANDLE_CLEARANCE_DP.dp else 0.dp)
}

/** Pinned Compose cursor height; keep its footprint below the visual field inside the reveal bounds. */
private const val HANDLE_CLEARANCE_DP = 25
