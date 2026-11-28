/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos

/** Reveal storage feedback after its new size has reached the scrolling dialog. Never retries a write. */
@Composable
internal fun iconChoiceReveal1000(pending: Boolean, failed: Boolean): BringIntoViewRequester {
    val requester = remember { BringIntoViewRequester() }
    LaunchedEffect(pending, failed) {
        if (pending || failed) {
            withFrameNanos { }
            requester.bringIntoView()
        }
    }
    return requester
}
