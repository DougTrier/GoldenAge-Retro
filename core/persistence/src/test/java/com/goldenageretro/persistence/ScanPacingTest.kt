/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Test

/** Gentle scanning while a game is in front (IMPLEMENTATION-BASELINE-38; INV-45 as amended). */
class ScanPacingTest {
    @After fun reset() { ScanPacing.throttled = false }

    private fun elapsed(block: suspend () -> Unit): Long = runBlocking {
        val start = System.nanoTime(); block(); (System.nanoTime() - start) / 1_000_000
    }

    @Test fun inFrontTheScanNeverWaits() {
        ScanPacing.throttled = false
        val millis = elapsed { repeat(20) { ScanPacing.pace() } }
        assertTrue("no pause in front: $millis ms", millis < 20 * ScanPacing.PAUSE_MILLIS / 4)
    }

    @Test fun behindAGameEveryBatchWaits() {
        ScanPacing.throttled = true
        val millis = elapsed { repeat(10) { ScanPacing.pace() } }
        assertTrue("each batch pauses: $millis ms", millis >= 10 * ScanPacing.PAUSE_MILLIS)
    }
}
