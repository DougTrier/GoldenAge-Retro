/*
 * Goldenage Private BBS
 * A Trier OS Technology
 *
 * Copyright © 2026 Doug Trier
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */

package com.goldenageretro.bbs.android.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * One BBS action that works for a moment and shows itself busy meanwhile (acknowledging notices, choosing the built-in
 * folder): it runs once per press, and a second press before the first has ended is refused (INV-879); whether the
 * last run failed is kept for the screen to say. Memory only.
 */
internal class BusyAction {
    /** A run is under way; the control shows itself busy. */
    var busy by mutableStateOf(false)
        private set

    /** The last run failed. */
    var failed by mutableStateOf(false)
        private set

    /** A press: true when a run begins, with any older failure cleared; false while one is already under way. */
    fun start(): Boolean {
        if (busy) return false
        busy = true
        failed = false
        return true
    }

    /** The run failed. */
    fun fail() {
        failed = true
    }

    /** The run is over, whatever came of it. */
    fun end() {
        busy = false
    }
}
