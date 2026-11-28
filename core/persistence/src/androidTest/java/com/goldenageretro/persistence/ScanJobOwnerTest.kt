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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ScanJobOwnerTest {
    @Test fun residentQueueBackpressureIncludesActiveAndRetriedRoots() {
        val owner = ScanJobOwner({ 0 })
        repeat(128) { assertEquals(ScanJobRequestResult.Queued, owner.request("root-$it", UUID.randomUUID())) }
        val permit = requireNotNull(owner.acquire())
        assertEquals(ScanJobRequestResult.Busy, owner.request("overflow", UUID.randomUUID()))
        assertEquals(ScanJobRetryResult.Requeued, owner.retry(permit))
        assertEquals(ScanJobRequestResult.Busy, owner.request("overflow", UUID.randomUUID()))
        assertEquals(ScanJobStopResult.CancelledQueued, owner.stop("root-1"))
        assertEquals(ScanJobRequestResult.Queued, owner.request("overflow", UUID.randomUUID()))
    }

    @Test fun closingStillAcceptsExactlyOneQuiescenceForEachActivePermit() {
        val owner = ScanJobOwner({ 0 })
        repeat(5) { owner.request("root-$it", UUID.randomUUID()) }
        val permits = (1..4).map { requireNotNull(owner.acquire()) }
        owner.close()
        assertEquals(ScanJobRequestResult.Closed, owner.request("late", UUID.randomUUID()))
        assertNull(owner.acquire())
        permits.forEach {
            assertEquals(ScanJobRetryResult.Closed, owner.retry(it))
            assertEquals(ScanJobFinishResult.Released, owner.quiesced(it))
            assertEquals(ScanJobFinishResult.InvalidPermit, owner.quiesced(it))
        }
    }

    @Test fun retryWaitIsEligibleOnlyAfterItsDeadlineWithoutBlockingNewerRoots() {
        var now = 10L
        val owner = ScanJobOwner({ now }, maxPermits = 1)
        owner.request("first", UUID.randomUUID())
        assertEquals(ScanJobRetryResult.Requeued, owner.retry(requireNotNull(owner.acquire())))
        owner.request("newer", UUID.randomUUID())
        val newer = requireNotNull(owner.acquire())
        assertEquals("newer", newer.rootId)
        owner.quiesced(newer)
        now = 1_009
        assertNull(owner.acquire())
        now = 1_010
        assertEquals("first", requireNotNull(owner.acquire()).rootId)
    }

    @Test fun policyFailureRetainsPermitAndDoesNotResetAttemptBudget() {
        var fail = true
        val policy = ScanRetryPolicy(maxAttempts = 2, baseDelayMillis = 0, jitter = { _, _ ->
            check(!fail) { "Injected policy failure" }; 0
        })
        val owner = ScanJobOwner({ 0 }, policy, maxPermits = 1)
        owner.request("root", UUID.randomUUID())
        val permit = requireNotNull(owner.acquire())
        assertThrows(IllegalStateException::class.java) { owner.retry(permit) }
        assertEquals(ScanJobRequestResult.Active, owner.request("root", UUID.randomUUID()))
        fail = false
        assertEquals(ScanJobRetryResult.Requeued, owner.retry(permit))
        assertEquals(ScanJobRetryResult.Exhausted, owner.retry(requireNotNull(owner.acquire())))
    }

    @Test fun overflowingDeadlineRetainsTheActivePermit() {
        var now = 0L
        val owner = ScanJobOwner({ now })
        owner.request("root", UUID.randomUUID())
        val permit = requireNotNull(owner.acquire())
        now = Long.MAX_VALUE
        assertThrows(ArithmeticException::class.java) { owner.retry(permit) }
        assertEquals(ScanJobFinishResult.Released, owner.quiesced(permit))
    }

    @Test fun jitterCannotEraseDelayOverflowOrExceedTheConfiguredCap() {
        assertEquals(1_000L, ScanRetryPolicy(jitter = { _, _ -> Long.MIN_VALUE }).nextDelayMillis(1))
        assertEquals(1_250L, ScanRetryPolicy(jitter = { _, _ -> Long.MAX_VALUE }).nextDelayMillis(1))
        val huge = ScanRetryPolicy(baseDelayMillis = Long.MAX_VALUE - 1, maxDelayMillis = Long.MAX_VALUE,
            jitter = { _, _ -> Long.MAX_VALUE })
        assertEquals(Long.MAX_VALUE, huge.nextDelayMillis(1))
        assertEquals(Long.MAX_VALUE, huge.nextDelayMillis(2))
        assertThrows(IllegalArgumentException::class.java) { huge.nextDelayMillis(0) }
    }

    @Test fun cancellationDuringInjectedPolicyCannotRequeueStoppedWork() {
        lateinit var owner: ScanJobOwner
        owner = ScanJobOwner({ 0 }, ScanRetryPolicy(jitter = { _, _ -> owner.stop("root"); 0 }))
        owner.request("root", UUID.randomUUID())
        val permit = requireNotNull(owner.acquire())
        assertEquals(ScanJobRetryResult.Cancelled, owner.retry(permit))
        assertEquals(ScanJobFinishResult.Released, owner.quiesced(permit))
        assertNull(owner.acquire())
    }

    @Test fun fifoAdmissionNeverExceedsFourLocalPermits() {
        val owner = ScanJobOwner({ 100 })
        val roots = (1..5).map { "root-$it" }
        roots.forEach { assertEquals(ScanJobRequestResult.Queued, owner.request(it, UUID.randomUUID())) }
        val first = (1..4).map { requireNotNull(owner.acquire()) }
        assertEquals(roots.take(4), first.map { it.rootId }); assertNull(owner.acquire())
        assertEquals(ScanJobFinishResult.Released, owner.quiesced(first.first()))
        assertEquals("root-5", requireNotNull(owner.acquire()).rootId)
    }

    @Test fun retryReturnsAtTailAndKeepsItsFiniteAttemptBudget() {
        var now = 0L
        val owner = ScanJobOwner({ now }, ScanRetryPolicy(maxAttempts = 2, baseDelayMillis = 0), maxPermits = 1)
        assertEquals(ScanJobRequestResult.Queued, owner.request("first", UUID.randomUUID()))
        assertEquals(ScanJobRequestResult.Queued, owner.request("newer", UUID.randomUUID()))
        val first = requireNotNull(owner.acquire())
        assertEquals(ScanJobRetryResult.Requeued, owner.retry(first))
        val newer = requireNotNull(owner.acquire())
        assertEquals("newer", newer.rootId)
        assertEquals(ScanJobFinishResult.Released, owner.quiesced(newer))
        val retry = requireNotNull(owner.acquire())
        assertEquals("first", retry.rootId)
        assertEquals(ScanJobRetryResult.Exhausted, owner.retry(retry))
    }

    @Test fun cancellationHoldsItsPermitUntilQuiescenceAndFencesStaleFinish() {
        val owner = ScanJobOwner({ 0 }, maxPermits = 1)
        assertEquals(ScanJobRequestResult.Queued, owner.request("root", UUID.randomUUID()))
        val permit = requireNotNull(owner.acquire())
        assertEquals(ScanJobStopResult.CancellingActive, owner.stop("root"))
        assertEquals(ScanJobRequestResult.Active, owner.request("root", UUID.randomUUID()))
        assertNull(owner.acquire())
        assertEquals(ScanJobRetryResult.Cancelled, owner.retry(permit))
        assertEquals(ScanJobFinishResult.Released, owner.quiesced(permit))
        assertEquals(ScanJobFinishResult.InvalidPermit, owner.quiesced(permit))
        assertEquals(ScanJobRequestResult.Queued, owner.request("root", UUID.randomUUID()))
    }
}
