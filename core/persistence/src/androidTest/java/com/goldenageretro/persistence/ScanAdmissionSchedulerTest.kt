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
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ScanAdmissionSchedulerTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var name: String
    private lateinit var store: DurableStore
    private var now = 0L

    @Before fun setup() { name = "persistence-test-scan-scheduler-${UUID.randomUUID()}.db"; store = DurableStore.open(context, name) }
    @After fun cleanup() = runBlocking { store.close(); deleteTestDatabase(context, name) }

    @Test fun retryUsesTheSingleDurableAttemptAndReturnsAtTheDurableTail() = runBlocking {
        val first = generation("first"); val second = generation("second")
        val scheduler = scheduler()
        assertEquals(ScanScheduleRequestResult.Queued, scheduler.request(first))
        assertEquals(ScanScheduleRequestResult.Queued, scheduler.request(second))
        val firstPermit = acquired(scheduler.acquire())
        assertEquals(first, firstPermit.generationId)
        assertEquals(ScanScheduleRetryResult.Requeued, scheduler.retryAfterQuiescence(firstPermit))
        val durable = store.scanAdmissions().checkpoint(first)
        assertEquals(1, durable?.attemptsStarted)
        assertEquals(ScanAdmissionCheckpoints.QUEUED, durable?.phase)
        assertEquals(second, acquired(scheduler.acquire()).generationId)
        now = 1_000
        assertEquals(first, acquired(scheduler.acquire()).generationId)
    }

    @Test fun chargedRecoveryMovesOnlyTheAmbiguousRowToTailAndWaitsFullDelay() = runBlocking {
        val first = generation("recover-first"); val second = generation("recover-second")
        val admissions = store.scanAdmissions()
        val firstQueued = queued(admissions.request(first)); admissions.request(second)
        admissions.charge(first, firstQueued.revision, 1_000)
        val scheduler = scheduler()
        assertTrue(scheduler.recover() is ScanAdmissionSnapshotResult.Available)
        assertEquals(second, acquired(scheduler.acquire()).generationId)
        assertNull(scheduler.acquire().permit)
        now = 1_000
        assertEquals(first, acquired(scheduler.acquire()).generationId)
        assertEquals(2, admissions.checkpoint(first)?.attemptsStarted)
    }

    @Test fun cancellationRetainsAnActivePermitUntilExplicitQuiescence() = runBlocking {
        val first = generation("cancel-first"); val second = generation("cancel-second")
        val scheduler = scheduler(maxPermits = 1)
        scheduler.request(first); scheduler.request(second)
        val permit = acquired(scheduler.acquire())
        assertEquals(ScanScheduleStopResult.CancellingActive, scheduler.stop(first))
        assertEquals(ScanScheduleAcquireResult.Waiting, scheduler.acquire().result)
        assertEquals(ScanScheduleRetryResult.Refused, scheduler.cancelAfterQuiescence(permit))
        assertEquals(ScanAdmissionCheckpoints.TERMINAL, store.scanAdmissions().checkpoint(first)?.phase)
        assertEquals(second, acquired(scheduler.acquire()).generationId)
    }

    @Test fun completedDirectoryRetainsItsChargedPermitUntilTheLaterFrontierDisposition() = runBlocking {
        val first = generation("continue-first"); val second = generation("continue-second")
        val scheduler = scheduler(maxPermits = 1)
        scheduler.request(first); scheduler.request(second)
        val permit = acquired(scheduler.acquire())
        assertEquals(ScanScheduleContinueResult.Retained, scheduler.continueAfterDirectory(permit))
        assertEquals(ScanScheduleAcquireResult.Waiting, scheduler.acquire().result)
        assertEquals(ScanScheduleRetryResult.Requeued, scheduler.retryAfterQuiescence(permit))
        assertEquals(second, acquired(scheduler.acquire()).generationId)
    }

    @Test fun cleanupMustSettleBeforeTheSingleDurableRetryMovesToTail() = runBlocking {
        val first = generation("cleanup-first"); val second = generation("cleanup-second")
        val scheduler = scheduler()
        scheduler.request(first); scheduler.request(second)
        val permit = acquired(scheduler.acquire())
        var cleanupCalls = 0
        assertEquals(ScanScheduleRetryResult.Requeued, scheduler.retryAfterCleanup(permit) {
            cleanupCalls += 1
            if (cleanupCalls == 1) ScanRequeueResult.Cleaning else ScanRequeueResult.Requeued
        })
        assertEquals(2, cleanupCalls)
        val durable = store.scanAdmissions().checkpoint(first)
        assertEquals(1, durable?.attemptsStarted)
        assertEquals(ScanAdmissionCheckpoints.QUEUED, durable?.phase)
        assertEquals(second, acquired(scheduler.acquire()).generationId)
        now = 1_000
        assertEquals(first, acquired(scheduler.acquire()).generationId)
    }

    @Test fun cleanupFenceFailureCancelsTheChargedCheckpointInsteadOfRetryingIt() = runBlocking {
        val generation = generation("cleanup-root-changed")
        val scheduler = scheduler()
        scheduler.request(generation)
        val permit = acquired(scheduler.acquire())
        assertEquals(ScanScheduleRetryResult.Refused, scheduler.retryAfterCleanup(permit) { ScanRequeueResult.RootChanged })
        assertEquals(ScanAdmissionCheckpoints.TERMINAL, store.scanAdmissions().checkpoint(generation)?.phase)
    }

    @Test fun storeCachesOneSchedulerPerCurrentStoreGeneration() = runBlocking {
        val original = store.scanScheduler()
        assertSame(original, store.scanScheduler())
        store.assetTransaction {
            usePrepared("UPDATE store_meta SET generation = ? WHERE id = 1") {
                it.bindText(1, UUID.randomUUID().toString()); it.step()
            }
        }
        assertNotSame(original, store.scanScheduler())
    }

    @Test fun changedRootRefusesChargeAndYieldsNoTemporaryPermit() = runBlocking {
        val generation = generation("changed-root")
        val scheduler = scheduler()
        assertEquals(ScanScheduleRequestResult.Queued, scheduler.request(generation))
        store.assetTransaction {
            usePrepared("UPDATE library_root SET availabilityRevision = 2 WHERE rootId = 'changed-root'") { it.step() }
        }
        val refused = scheduler.acquire()
        assertEquals(ScanScheduleAcquireResult.ChargeRefused, refused.result)
        assertNull(refused.permit)
        assertEquals(ScanAdmissionCheckpoints.QUEUED, store.scanAdmissions().checkpoint(generation)?.phase)
    }

    @Test fun replacedStoreOwnerRefusesOldSchedulerBeforePermitIssue() = runBlocking {
        val generation = generation("changed-owner")
        val scheduler = scheduler()
        assertEquals(ScanScheduleRequestResult.Queued, scheduler.request(generation))
        store.assetTransaction {
            usePrepared("UPDATE store_meta SET generation = ? WHERE id = 1") {
                it.bindText(1, UUID.randomUUID().toString()); it.step()
            }
        }
        val refused = scheduler.acquire()
        assertEquals(ScanScheduleAcquireResult.StoreChanged, refused.result)
        assertNull(refused.permit)
    }

    @Test fun oneCachedSchedulerNeverIssuesMoreThanFourTemporaryPermits() = runBlocking {
        val generations = (1..5).map { generation("capacity-$it") }
        val scheduler = scheduler()
        generations.forEach { assertEquals(ScanScheduleRequestResult.Queued, scheduler.request(it)) }
        val active = (1..4).map { acquired(scheduler.acquire()) }
        assertEquals(generations.take(4), active.map { it.generationId })
        assertEquals(ScanScheduleAcquireResult.Waiting, scheduler.acquire().result)
        scheduler.stop(active.first().generationId)
        assertEquals(ScanScheduleRetryResult.Refused, scheduler.cancelAfterQuiescence(active.first()))
        assertEquals(generations.last(), acquired(scheduler.acquire()).generationId)
    }

    private suspend fun scheduler(maxPermits: Int = 4) = ScanAdmissionScheduler(store.scanAdmissions(), { now },
        ScanRetryPolicy(baseDelayMillis = 1_000, maxDelayMillis = 1_000), maxPermits)
    private suspend fun generation(rootId: String): UUID {
        store.assetTransaction {
            usePrepared("INSERT INTO library_root(rootId, desiredPlatformId, grantUri, availability, availabilityRevision, androidProfile, providerAuthority, treeDocumentId) VALUES (?, NULL, ?, 'available', 1, 'personal', 'provider', ?)") {
                it.bindText(1, rootId); it.bindText(2, "content://provider/tree/$rootId"); it.bindText(3, rootId); it.step()
            }
        }
        val generation = UUID.randomUUID()
        assertEquals(ScanStageBeginResult.Staged, store.scans().begin(ScanGenerationRequest(generation, rootId, 1, rootId, 1)))
        return generation
    }
    private fun acquired(result: ScanScheduleAcquire): ScanScheduledPermit = requireNotNull(result.permit.also { assertEquals(ScanScheduleAcquireResult.Acquired, result.result) })
    private fun queued(result: ScanAdmissionRequestResult): ScanAdmissionCheckpoint = (result as ScanAdmissionRequestResult.Queued).checkpoint
}
