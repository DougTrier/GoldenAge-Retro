/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.transfer

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * An account or stream key kept from the computer's page (INV-799; Doug, 2026-11-04: RetroAchievements showed active
 * only after "I had to back out and go back in for it to refresh"): a page that shows an account reads it again when
 * this changes, so what arrived is shown at once. Only a count; nothing about the account is in it.
 */
internal object AccountArrivals {
    private val count = MutableStateFlow(0L)
    val revision: StateFlow<Long> = count
    fun arrived() { count.value = count.value + 1 }
}
