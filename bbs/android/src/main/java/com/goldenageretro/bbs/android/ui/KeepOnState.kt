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
 * Keep my BBS on (baseline 653; INV-45 as amended): whether it is kept on, unknown until read, and whether Android lets
 * a call's notice show. Off by default; a choice shows only once it is kept. Turned on, Android 13 or later is asked
 * for notifications when they are off, and the page says when they are, so a call is never silently unseen. Memory
 * only; the screen reads, keeps and asks.
 */
internal class KeepOnState {
    /** Whether the BBS is kept on, or null until it has been read. */
    var kept by mutableStateOf<Boolean?>(null)
        private set

    /** Android lets a call's notice show. */
    var notices by mutableStateOf(true)
        private set

    /** The page read [keptOn] and whether notices are [allowed]. */
    fun loaded(keptOn: Boolean, allowed: Boolean) {
        kept = keptOn
        notices = allowed
    }

    /** The person chose [on]; it shows only once it was [saved]. */
    fun chose(on: Boolean, saved: Boolean) {
        if (saved) kept = on
    }

    /** Android answered the notification question; notices are now [allowed] or not. */
    fun noticesChecked(allowed: Boolean) {
        notices = allowed
    }

    /** True when choosing [on] should ask Android for notifications: they are not [allowed] and it [canAsk]. */
    fun asksForNotices(on: Boolean, allowed: Boolean, canAsk: Boolean): Boolean = on && !allowed && canAsk

    /** True when the page must say a call's notice will not show: kept on, with notices off. */
    val warnsNoNotices: Boolean get() = kept == true && !notices
}
