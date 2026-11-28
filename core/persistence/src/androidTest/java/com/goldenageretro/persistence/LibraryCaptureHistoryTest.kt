/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Captured-selection history and its explicit cleanup (IMP-07.06; IMPLEMENTATION-BASELINE-276, deferred cases written
 * by baseline 505): history is read in bounded pages bound to one authority; at most fifty captures are kept and a new
 * one is refused rather than pruning any; Forget refuses a capture in use or referenced by a Favorite job, forgets only
 * that capture, answers its repeat from its record and never lets the original capture be made again. Real scanned
 * library games; one disposable store per case.
 */
@RunWith(AndroidJUnit4::class)
class LibraryCaptureHistoryTest {
    /**
     * INV-09, INV-90, INV-118: fifty captures are the bound, a fifty-first is refused without pruning any, history pages
     * them 48 at a time, and a cursor from before an explicit Forget is Changed rather than skipping or repeating one.
     */
    @Test fun historyIsPagedAndFiftyCapturesAreTheBoundWithoutPruning() = runBlocking {
        withBulkLibrary(2) { b ->
            val shown = b.displayed()
            val draft = b.selections.read(b.context)
            fun empty() = LibraryCaptureCommand(UUID.randomUUID(), draft, b.query, LibraryCaptureMode.Selected, shown, 0)
            val made = (1..50).map { b.sealed(empty()) }
            assertEquals("a fifty-first capture is refused", LibraryCaptureResult.Capacity, b.captures.capture(empty()))

            val first = b.captures.history(b.context) as LibraryCaptureHistoryRead.Ready
            assertEquals(48, first.captures.size)
            val next = requireNotNull(first.next) { "50 captures leave a second page" }
            val second = b.captures.history(b.context, next) as LibraryCaptureHistoryRead.Ready
            assertEquals(2, second.captures.size)
            assertNull(second.next)
            assertEquals("none was pruned to make room", made.map { it.operationId }.toSet(),
                (first.captures + second.captures).map { it.operationId }.toSet())

            val victim = first.captures.first()
            val forget = LibraryCaptureRetireCommand(UUID.randomUUID(), victim, first.authority)
            assertEquals(LibraryCaptureRetireResult.Retired(victim.operationId), b.captures.retire(forget))
            assertEquals("a cursor from before the Forget is stale", LibraryCaptureHistoryRead.Changed,
                b.captures.history(b.context, next))
            b.sealed(empty())
            val now = b.captures.history(b.context) as LibraryCaptureHistoryRead.Ready
            val rest = b.captures.history(b.context, requireNotNull(now.next)) as LibraryCaptureHistoryRead.Ready
            assertEquals(50, now.captures.size + rest.captures.size)
            assertTrue("the forgotten capture is gone", (now.captures + rest.captures).none { it.operationId == victim.operationId })
        }
    }

    /**
     * INV-90, INV-91, INV-118: Forget refuses a capture in use and one a Favorite job references, then forgets only the
     * free one: its repeat and resolution answer Retired, the original capture is never made again, and the draft, the
     * other capture, its job and every Favorite stay.
     */
    @Test fun forgetRefusesAnInUseOrReferencedCaptureAndForgetsOnlyThatCapture() = runBlocking {
        withBulkLibrary(5) { b ->
            val draft = b.select(b.games().take(2))
            val usedCommand = b.allMatches()
            val used = b.sealed(usedCommand)
            val referenced = b.sealed(b.allMatches())
            val job = b.start(referenced)
            val lease = requireNotNull(b.captures.use(used)) { "a sealed capture can be used" }
            val history = b.captures.history(b.context) as LibraryCaptureHistoryRead.Ready
            val forgetUsed = LibraryCaptureRetireCommand(UUID.randomUUID(), used, history.authority)
            try {
                assertEquals("a capture in use is never forgotten", LibraryCaptureRetireResult.Busy, b.captures.retire(forgetUsed))
                assertEquals(6, b.targets(used).size)
            } finally { lease.close() }
            val forgetReferenced = LibraryCaptureRetireCommand(UUID.randomUUID(), referenced, history.authority)
            assertEquals("a job's capture is never forgotten", LibraryCaptureRetireResult.Referenced,
                b.captures.retire(forgetReferenced))
            assertEquals(job, b.inspect(job.jobId))

            val retired = LibraryCaptureRetireResult.Retired(used.operationId)
            assertEquals(retired, b.captures.retire(forgetUsed))
            assertEquals("an exact repeat answers from its record", retired, b.captures.retire(forgetUsed))
            assertEquals(retired, b.captures.resolveRetire(forgetUsed))
            assertEquals("the original capture is never made again", LibraryCaptureResult.Retired(usedCommand.operationId),
                b.captures.capture(usedCommand))
            assertNull("a forgotten capture cannot be used", b.captures.use(used))
            try {
                b.captures.page(used)
                fail("a forgotten capture's targets were read")
            } catch (_: IllegalStateException) { }

            val now = b.captures.history(b.context) as LibraryCaptureHistoryRead.Ready
            assertEquals("only that capture was forgotten", listOf(referenced), now.captures)
            assertEquals(6, b.targets(referenced).size)
            assertEquals(job, b.inspect(job.jobId))
            assertEquals("the draft is kept", draft, b.selections.read(b.context))
            assertEquals("no Favorite changed", 0L, b.favoriteCount())
        }
    }
}
