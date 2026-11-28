/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember

/** Recheck the active field when the IME changes its reader viewport; newer reader movement wins. */
@Composable
internal fun rememberManualImeReveal1205(entry: KeyboardOnRequest, reading: ManualReading,
    query: String): BringIntoViewRequester {
    val requester = remember { BringIntoViewRequester() }
    val typing = entry.typing
    val requestedAt = remember(entry, reading, typing, query) { reading.intents }
    val intent = reading.intents
    val keyboard = rememberKeyboardShown()
    val viewport = reading.scroll.viewportSize
    LaunchedEffect(requester, reading, typing, keyboard, viewport, intent, query) {
        if (typing && keyboard && viewport > 0 && intent == requestedAt) requester.bringIntoView()
    }
    return requester
}
