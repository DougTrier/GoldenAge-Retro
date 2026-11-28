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
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Synthetic sealed games and unique disposable stores. No provider requests or restored worker execution. */
@RunWith(AndroidJUnit4::class)
class ScrapeRunStore970Test {
    @Test fun claimIsIndexedBoundedAndReplayCannotGrantExecution970() = runBlocking {
        withScrape970(2) { b, capture, jobs, initial ->
            val target = b.targets(capture).first()
            val attempt = UUID.randomUUID()
            val claimed = claim(jobs.claim(initial, attempt))
            assertTrue(claimed.created)
            assertEquals(target.gameId, claimed.item.pending.gameId)
            assertEquals(target.identityLinkRevision, claimed.item.identityLinkRevision)
            assertEquals(0L, claimed.item.pending.ordinal)
            assertEquals(ScrapeRunState.INTERRUPTED, claimed.record.state)
            val revision = b.store.snapshot().revision
            assertFalse(claim(jobs.claim(initial, attempt)).created)
            assertFalse(claim(jobs.resolveClaim(initial, attempt)).created)
            assertEquals(ScrapeRunRead.NotRecorded, jobs.resolveClaim(claimed.record, UUID.randomUUID()))
            assertEquals(revision, b.store.snapshot().revision)
            val inspected = jobs.item(initial.plan.identity.jobId, target.gameId) as ScrapeRunRead.Item
            assertEquals(claimed.item, inspected.item)
            b.store.assetTransaction {
                usePrepared("EXPLAIN QUERY PLAN SELECT gameId FROM library_capture_target " +
                    "WHERE operationId=? AND gameId>? ORDER BY gameId LIMIT 1") {
                    it.bindText(1, capture.operationId.toString()); it.bindText(2, target.gameId.toString())
                    val details = buildList { while (it.step()) add(it.getText(3)) }
                    assertTrue("indexed target cursor: $details", details.any { line ->
                        line.contains("SEARCH") && line.contains("library_capture_target") })
                    assertTrue(details.none { line -> line.contains("TEMP B-TREE") })
                }
            }
        }
    }

    @Test fun completionIsDurableIdempotentAndUsesNoGlobalReceipt970() = runBlocking {
        withScrape970(1) { b, capture, jobs, initial ->
            val targets = b.targets(capture).map { it.gameId }
            val before = receipts(b.store)
            val attempt = UUID.randomUUID()
            val first = claim(jobs.claim(initial, attempt))
            val completion = completion(first, ScrapeRunDisposition.SAVED, 2)
            val saved = record(jobs.finish(completion))
            assertEquals(ScrapeRunCounts(1, 0, 0, 0, 2), saved.counts)
            assertEquals(ScrapeRunState.PAUSED, saved.state)
            val revision = b.store.snapshot().revision
            same(saved, record(jobs.finish(completion)))
            same(saved, record(jobs.resolveFinish(completion)))
            assertEquals(revision, b.store.snapshot().revision)
            b.store.close()
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val reopened = DurableStore.open(context, b.f.name)
            try {
                val restored = reopened.libraryScrapeRuns()
                same(saved, record(restored.inspect(initial.plan.identity.jobId)))
                assertFalse(claim(restored.resolveClaim(initial, attempt)).created)
                val next = claim(restored.claim(saved, UUID.randomUUID()))
                assertEquals(targets.last(), next.item.pending.gameId)
                val done = record(restored.finish(completion(next, ScrapeRunDisposition.NOT_FOUND, 1)))
                assertEquals(ScrapeRunState.COMPLETE, done.state)
                assertEquals(ScrapeRunCounts(1, 1, 0, 0, 3), done.counts)
                assertTrue(done.pending.isEmpty())
                assertEquals(before, receipts(reopened))
            } finally { reopened.close() }
        }
    }

    @Test fun staleClaimsAndFourPendingLimitRefuseWithoutAdvancing970() = runBlocking {
        withScrape970(5) { b, _, jobs, initial ->
            var current = claim(jobs.claim(initial, UUID.randomUUID())).record
            val revision = b.store.snapshot().revision
            assertEquals("a stale claim cannot take another game", ScrapeRunRead.Changed,
                jobs.claim(initial, UUID.randomUUID()))
            assertEquals(revision, b.store.snapshot().revision)
            repeat(3) { current = claim(jobs.claim(current, UUID.randomUUID())).record }
            assertEquals(4, current.pending.size)
            val fullRevision = b.store.snapshot().revision
            assertEquals(ScrapeRunRead.PendingLimit, jobs.claim(current, UUID.randomUUID()))
            assertEquals(fullRevision, b.store.snapshot().revision)
            val cancelled = record(jobs.cancel(UUID.randomUUID(), current))
            assertEquals(current.pending, cancelled.pending)
            assertEquals(ScrapeRunRead.Changed, jobs.claim(cancelled, UUID.randomUUID()))
            same(cancelled, record(jobs.inspect(initial.plan.identity.jobId)))
        }
    }

    @Test fun outOfOrderResultsAndCancelPreserveEveryOutcome970() = runBlocking {
        withScrape970(2) { b, _, jobs, initial ->
            val first = claim(jobs.claim(initial, UUID.randomUUID()))
            val second = claim(jobs.claim(first.record, UUID.randomUUID()))
            val third = claim(jobs.claim(second.record, UUID.randomUUID()))
            val skip = completion(second, ScrapeRunDisposition.SKIPPED, 0)
            val skipped = record(jobs.finish(skip))
            assertEquals(2, skipped.pending.size)
            val failed = record(jobs.finish(completion(third, ScrapeRunDisposition.FAILED, 1)))
            val cancelled = record(jobs.cancel(UUID.randomUUID(), failed))
            val done = record(jobs.finish(completion(first, ScrapeRunDisposition.SAVED, 2)))
            assertEquals(ScrapeRunState.CANCELLED, cancelled.state)
            assertEquals(ScrapeRunState.CANCELLED, done.state)
            assertEquals(ScrapeRunCounts(1, 0, 1, 1, 3), done.counts)
            assertTrue(done.pending.isEmpty())
            val revision = b.store.snapshot().revision
            same(done, record(jobs.finish(skip)))
            assertEquals(ScrapeRunRead.OperationIdReused, jobs.finish(skip.copy(operationId = UUID.randomUUID())))
            assertEquals(ScrapeRunRead.OperationIdReused,
                jobs.finish(skip.copy(disposition = ScrapeRunDisposition.NOT_FOUND)))
            assertEquals(revision, b.store.snapshot().revision)
        }
    }

    @Test fun reusedIdsForeignTargetsAndCorruptRowsNeverAcknowledge970() = runBlocking {
        withScrape970(2) { b, _, jobs, initial ->
            val claimed = claim(jobs.claim(initial, UUID.randomUUID()))
            val id = initial.plan.identity
            val reusedPlan = initial.plan.copy(identity = id.copy(jobId = claimed.item.pending.attemptId))
            assertEquals(ScrapeRunRead.OperationIdReused, jobs.start(reusedPlan))
            assertEquals(ScrapeRunRead.OperationIdReused, jobs.cancel(claimed.item.pending.attemptId, claimed.record))
            val other = record(jobs.start(initial.plan.copy(identity = id.copy(jobId = UUID.randomUUID()))))
            val cancelledNonce = UUID.randomUUID()
            record(jobs.cancel(cancelledNonce, other))
            assertEquals(ScrapeRunRead.OperationIdReused, jobs.claim(claimed.record, cancelledNonce))
            val finish = completion(claimed, ScrapeRunDisposition.SAVED, 1)
            assertEquals(ScrapeRunRead.OperationIdReused, jobs.finish(finish.copy(operationId = cancelledNonce)))
            assertEquals(ScrapeRunRead.Changed,
                jobs.finish(finish.copy(pending = finish.pending.copy(gameId = UUID.randomUUID()))))
            same(claimed.record, record(jobs.inspect(id.jobId)))
            b.store.assetTransaction {
                usePrepared("UPDATE library_scrape_item SET attemptId=? WHERE jobId=? AND gameId=?") {
                    it.bindBlob(1, ByteArray(ScrapeItemWire.UUID_BYTES + 1)); it.bindText(2, id.jobId.toString())
                    it.bindBlob(3, ScrapeItemWire.bytes(claimed.item.pending.gameId)); it.step()
                }
            }
            assertEquals(ScrapeRunRead.Unknown(id.jobId), jobs.inspect(id.jobId))
            assertEquals(ScrapeRunRead.Unknown(finish.operationId), jobs.finish(finish))
        }
    }

    @Test fun rollbackKeepsHeaderItemAndClockTogether970() = runBlocking {
        withScrape970(0) { b, capture, jobs, initial ->
            val attempt = UUID.randomUUID()
            val revision = b.store.snapshot().revision
            val refusal = runCatching { b.store.callerBoundTransaction { meta ->
                claim(ScrapeRunItems.claim(this, meta, initial, attempt))
                throw IOException("synthetic failure after intent/header/clock, before commit")
            } }.exceptionOrNull()
            assertTrue(refusal is IOException)
            same(initial, record(jobs.inspect(initial.plan.identity.jobId)))
            assertEquals(ScrapeRunRead.NotRecorded,
                jobs.item(initial.plan.identity.jobId, b.targets(capture).single().gameId))
            assertEquals(revision, b.store.snapshot().revision)
            val claimed = claim(jobs.claim(initial, attempt))
            val finish = completion(claimed, ScrapeRunDisposition.SAVED, 1)
            val nextRevision = b.store.snapshot().revision
            val failure = runCatching { b.store.callerBoundTransaction { meta ->
                record(ScrapeRunItems.finish(this, meta, finish))
                throw IOException("synthetic failure after outcome/header/clock, before commit")
            } }.exceptionOrNull()
            assertTrue(failure is IOException)
            same(claimed.record, record(jobs.inspect(initial.plan.identity.jobId)))
            assertEquals(ScrapeRunRead.NotRecorded, jobs.resolveFinish(finish))
            assertEquals(nextRevision, b.store.snapshot().revision)
            assertEquals(1L, record(jobs.finish(finish)).counts.saved)
        }
    }

    private fun claim(value: ScrapeRunRead): ScrapeRunRead.Claimed {
        assertTrue("$value", value is ScrapeRunRead.Claimed)
        return value as ScrapeRunRead.Claimed
    }

    private fun completion(claim: ScrapeRunRead.Claimed, disposition: ScrapeRunDisposition, requests: Long) =
        ScrapeRunCompletion(UUID.randomUUID(), claim.record.plan.identity, claim.item.pending, disposition, requests)

    private fun record(value: ScrapeRunRead): ScrapeRunRecord = when (value) {
        is ScrapeRunRead.Recorded -> value.record
        else -> error("Expected a recorded snapshot, got $value")
    }

    private fun same(a: ScrapeRunRecord, b: ScrapeRunRecord) =
        assertArrayEquals(ScrapeRunCodec.encode(a), ScrapeRunCodec.encode(b))

    private suspend fun receipts(store: DurableStore): List<Long> = store.assetTransaction { meta ->
        listOf(meta.epoch, meta.receiptCount, meta.receiptBytes)
    }
}

/** Existing capture fixture, reused without adding another test database or provider framework. */
internal suspend fun withScrape970(extra: Int,
    test: suspend (LibraryBulkFixture, LibraryCapturedSnapshot, LibraryScrapeRuns, ScrapeRunRecord) -> Unit) {
    withBulkLibrary(extra) { b ->
        val capture = b.sealed(b.allMatches())
        val id = ScrapeRunIdentity(UUID.randomUUID(), capture.generation, capture.operationId,
            capture.snapshotId, capture.epoch)
        val plan = ScrapeRunPlan(id, capture.expectedCount,
            ScrapeRunOptions(ScrapeRunProvider.FREE_ART, ScrapeRunOptions.FREE_ROLES, false, -1))
        val jobs = b.store.libraryScrapeRuns()
        val started = jobs.start(plan)
        assertTrue("$started", started is ScrapeRunRead.Recorded)
        test(b, capture, jobs, (started as ScrapeRunRead.Recorded).record)
    }
}
