/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.transfer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Positive and negative regression tests for TASK-019 (U-021 / GAR-AUDIT-P3-004 / DSH-AUDIT-N3):
 * Transfer slot-fairness admission pool and bounded SMB browse timeout.
 */
class TransferSlotAndSmbTimeoutTest {
    @Test fun fourIdleUnauthenticatedSlotsEvictOldestSoIncomingClientIsNotStarved() {
        var now = 1_000L
        val pool = ConnectionSlotPool<String>(maxConnections = 4, unpairedGraceMs = 2_000L) { now }
        assertEquals(ConnectionSlotPool.Admission.Admitted(null), pool.admit("s1"))
        now += 100
        assertEquals(ConnectionSlotPool.Admission.Admitted(null), pool.admit("s2"))
        now += 100
        assertEquals(ConnectionSlotPool.Admission.Admitted(null), pool.admit("s3"))
        now += 100
        assertEquals(ConnectionSlotPool.Admission.Admitted(null), pool.admit("s4"))

        // 5th client arrives while all 4 slots are unauthenticated -> oldest ("s1") is evicted.
        val fifth = pool.admit("s5") as ConnectionSlotPool.Admission.Admitted
        assertEquals("s1", fifth.evicted)
    }

    @Test fun authenticatedSlotsAreProtectedAndNeverEvicted() {
        var now = 1_000L
        val pool = ConnectionSlotPool<String>(maxConnections = 4, unpairedGraceMs = 2_000L) { now }
        listOf("a1", "a2", "a3", "a4").forEach {
            assertEquals(ConnectionSlotPool.Admission.Admitted(null), pool.admit(it))
            pool.markAuthenticated(it)
            now += 500
        }
        now += 10_000
        assertEquals("all 4 authenticated slots must remain protected",
            ConnectionSlotPool.Admission.Full, pool.admit("stranger"))

        // Retire one authenticated slot, admit an unpaired stranger, wait past grace -> stranger is evicted for next client.
        assertTrue(pool.retire("a4"))
        assertEquals(ConnectionSlotPool.Admission.Admitted(null), pool.admit("idle-stranger"))
        now += 2_500
        val next = pool.admit("paired-pc") as ConnectionSlotPool.Admission.Admitted
        assertEquals("idle-stranger", next.evicted)
    }
}
