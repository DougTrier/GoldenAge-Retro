/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class ReconciliationGrowthBudgetTest {
    @Test fun headroomUsesFixedAndPercentageReservesAtExactBoundary() {
        val peak = 1024L * 1024
        for (total in listOf(1024L * 1024 * 1024, 20L * 1024 * 1024 * 1024)) {
            val required = maxOf(128L * 1024 * 1024, total / 50) + peak
            assertTrue(ReconciliationGrowthBudget.hasHeadroom(required, total, peak))
            assertFalse(ReconciliationGrowthBudget.hasHeadroom(required - 1, total, peak))
        }
        for ((available, total, estimate) in listOf(Triple(-1L, 10L, 1L), Triple(11L, 10L, 1L),
            Triple(0L, 0L, 1L), Triple(10L, 10L, 0L), Triple(Long.MAX_VALUE, Long.MAX_VALUE, Long.MAX_VALUE))) {
            assertFalse(ReconciliationGrowthBudget.hasHeadroom(available, total, estimate))
        }
        assertTrue(ReconciliationGrowthBudget.hasHeadroom(Long.MAX_VALUE, Long.MAX_VALUE, 1L))
    }

    @Test fun estimationIncludesEveryRowAndUtf16StringUnitAndStopsAtEnvelope() {
        assertEquals(1024L * 1024, ReconciliationGrowthBudget.estimate(null))
        val member = UnclassifiedContentMemberLayout(0, "disc", "opaque", "é.bin", "hash")
        val track = UnclassifiedContentTrackLayout(0, 0, 1, "AUDIO", 0, "hash")
        val set = UnclassifiedContentSetLayout(UUID(0, 1), UUID(0, 2), listOf(member), listOf(track))
        val expected = 1024L * 1024 + 3 * 16L * 1024 + 12L * (72 + 4 + 6 + 5 + 4 + 5 + 4)
        assertEquals(expected, ReconciliationGrowthBudget.estimate(UnclassifiedContentLayoutResult.Layout(listOf(set))))
        assertNull(ReconciliationGrowthBudget.estimate(UnclassifiedContentLayoutResult.Layout(listOf(set.copy(tracks = List(32768) { track })))))
    }

    @Test fun completionMarginIsCombinedWithLayoutAndOverflowRefuses() {
        val margin = 1024L * 1024
        assertEquals(2 * margin, ReconciliationGrowthBudget.estimate(null, margin))
        val max = ReconciliationGrowthBudget.MAX_ESTIMATED_PEAK
        assertEquals(max, ReconciliationGrowthBudget.estimate(null, max - margin))
        assertNull(ReconciliationGrowthBudget.estimate(null, max - margin + 1))
        assertNull(ReconciliationGrowthBudget.estimate(null, -1))
        assertNull(ReconciliationGrowthBudget.estimate(null, Long.MAX_VALUE))
    }

    @Test fun invalidEstimateNeverSamplesSpace() = runBlocking {
        val track = UnclassifiedContentTrackLayout(0, 0, 1, "AUDIO", 0, "hash")
        val set = UnclassifiedContentSetLayout(UUID(0, 1), UUID(0, 2), emptyList(), List(32768) { track })
        val budget = ReconciliationGrowthBudget({ error("must not sample") }, { 0 })
        assertFalse(budget.capture(UnclassifiedContentLayoutResult.Layout(listOf(set))).allowsGrowth())
    }

    @Test fun unknownSpaceRefusesButCancellationPropagates() = runBlocking {
        for (failure in listOf(IOException(), SecurityException(), IllegalArgumentException())) {
            val budget = ReconciliationGrowthBudget({ throw failure }, { 0 })
            assertFalse(budget.capture(null).allowsGrowth())
        }
        try {
            ReconciliationGrowthBudget({ throw CancellationException("fixture") }, { 0 }).capture(null)
            fail("cancellation swallowed")
        } catch (_: CancellationException) { }
    }

    @Test fun allowanceExpiresAndRejectsBackwardsOrNegativeClocks() = runBlocking {
        var now = 0L
        val budget = ReconciliationGrowthBudget({ true }, { now })
        val allowance = budget.capture(null)
        now = 30_000_000_000L; assertTrue(allowance.allowsGrowth())
        now++; assertFalse(allowance.allowsGrowth())
        now = -1; assertFalse(allowance.allowsGrowth())
        assertFalse(budget.capture(null).allowsGrowth())
        now = 20; val later = budget.capture(null)
        now = 19; assertFalse(later.allowsGrowth())
    }
}
