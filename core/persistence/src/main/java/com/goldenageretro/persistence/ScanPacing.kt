/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import kotlinx.coroutines.delay

/**
 * Gentle scanning while another app, such as an emulator, is in front (IMPLEMENTATION-BASELINE-38; INV-45 as amended:
 * "slow the scan rate so that in game play does not suffer"). The scan pauses between batches of work; it never skips
 * work or weakens a commit.
 */
object ScanPacing {
    /** Set by the app: true while Goldenage is not the app in front. */
    @Volatile var throttled: Boolean = false
    internal const val PAUSE_MILLIS = 50L

    /** Called between batches of scan work. */
    suspend fun pace() { if (throttled) delay(PAUSE_MILLIS) }
}
