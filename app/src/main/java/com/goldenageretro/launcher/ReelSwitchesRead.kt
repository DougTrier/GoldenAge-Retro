/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** What Retry on the Systems panel does next. */
internal enum class ReelRetry { OpenAgain, RetryEditor }

/**
 * The person's reel switches as the slot machine reads them (baseline 682, INV-585): read-only until a switch; the
 * editor [E] once opened (the screen's `ReelSystemsEditor`), and whether the switches could be read at all, null while
 * reading. Unreadable switches leave every system on, and the panel says so. Retry opens them again when they never
 * opened, or asks the open editor to retry its read. Memory only.
 */
internal class ReelSwitchesRead<E : Any> {
    /** Which opening this is; a new one opens the switches again. */
    var attempt by mutableIntStateOf(0)
        private set

    /** The switches' editor, once opened, or null. */
    var editor by mutableStateOf<E?>(null)
        private set

    /** Whether the switches could be read; null while reading. */
    var readable by mutableStateOf<Boolean?>(null)
        private set

    /** True when the switches could not be read: every system stays on, and the panel says so. */
    val unreadable: Boolean get() = readable == false

    /** The opening came to [found], an editor, or null when the switches could not be read. */
    fun opened(found: E?) {
        editor = found
        readable = found != null
    }

    /** Retry pressed: open the switches again when they never opened, else retry the open editor's read. */
    fun retry(): ReelRetry {
        if (editor != null) return ReelRetry.RetryEditor
        attempt++
        return ReelRetry.OpenAgain
    }
}
