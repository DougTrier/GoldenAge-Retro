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
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Unique disposable stores and synthetic provider data only. No account, network or restored execution. */
@RunWith(AndroidJUnit4::class)
class ScrapeRunStore969Test {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun createAndExactReplayKeepImmutableScope969() = runBlocking {
        withBulkLibrary(2) { b ->
            val plan = plan(b.sealed(b.allMatches()))
            val jobs = b.store.libraryScrapeRuns()
            assertEquals(ScrapeRunRead.NotRecorded, jobs.resolve(plan))
            val created = record(jobs.start(plan))
            assertEquals(plan, created.plan)
            assertEquals(ScrapeRunState.PAUSED, created.state)
            assertEquals(0L, created.claimed)
            assertTrue(created.pending.isEmpty())
            assertEquals(ScrapeRunCounts(0, 0, 0, 0, 0), created.counts)
            val revision = b.store.snapshot().revision
            same(created, record(jobs.start(plan)))
            same(created, record(jobs.resolve(plan)))
            same(created, record(jobs.inspect(plan.identity.jobId)))
            assertEquals("replay/inspection write nothing", revision, b.store.snapshot().revision)
            b.store.assetTransaction {
                usePrepared("SELECT length(digest),encodedBytes FROM operation_receipt WHERE operationId=?") {
                    it.bindText(1, plan.identity.jobId.toString()); assertTrue(it.step())
                    assertEquals("shared fixed-size digest", 64L, it.getLong(0))
                    assertEquals("shared receipt accounting", 124L, it.getLong(1))
                }
            }
            val different = plan.copy(options = ScrapeRunOptions(ScrapeRunProvider.SCREEN_SCRAPER,
                ScrapeRunRole.MANUAL.bit, true, 9))
            assertEquals(ScrapeRunRead.OperationIdReused, jobs.start(different))
            same(created, record(jobs.inspect(plan.identity.jobId)))
        }
    }

    @Test fun cancelledStateSurvivesStoreReopen969() = runBlocking {
        withBulkLibrary(1) { b ->
            val jobs = b.store.libraryScrapeRuns()
            val plan = plan(b.sealed(b.allMatches()))
            val created = record(jobs.start(plan))
            val operation = UUID.randomUUID()
            val cancelled = record(jobs.cancel(operation, created))
            assertEquals(ScrapeRunState.CANCELLED, cancelled.state)
            assertEquals(created.revision + 1, cancelled.revision)
            assertEquals(created.plan, cancelled.plan)
            b.store.close()
            val reopened = DurableStore.open(context, b.f.name)
            try {
                val revision = reopened.snapshot().revision
                val restored = reopened.libraryScrapeRuns()
                same(cancelled, record(restored.inspect(plan.identity.jobId)))
                same(cancelled, record(restored.resolveCancel(operation, created)))
                same(cancelled, record(restored.cancel(operation, created)))
                same(cancelled, record(restored.start(plan)))
                assertEquals("reopening/replay does not resume or write", revision, reopened.snapshot().revision)
            } finally { reopened.close() }
        }
    }

    @Test fun staleCancelAndOperationReuseCannotOverwrite969() = runBlocking {
        withBulkLibrary(1) { b ->
            val jobs = b.store.libraryScrapeRuns()
            val created = record(jobs.start(plan(b.sealed(b.allMatches()))))
            val differentRevision = ScrapeRunRecord(created.plan, created.revision + 1, created.state,
                created.counts, created.claimed, created.pending)
            assertEquals("an unmatched expected revision cannot cancel", ScrapeRunRead.Changed,
                jobs.cancel(UUID.randomUUID(), differentRevision))
            same(created, record(jobs.inspect(created.plan.identity.jobId)))
            val operation = UUID.randomUUID()
            val cancelled = record(jobs.cancel(operation, created))
            assertEquals(ScrapeRunRead.OperationIdReused, jobs.cancel(operation, differentRevision))
            assertEquals(ScrapeRunRead.Changed, jobs.cancel(UUID.randomUUID(), created))
            assertEquals(ScrapeRunRead.OperationIdReused, jobs.cancel(created.plan.identity.jobId, created))
            same(cancelled, record(jobs.inspect(created.plan.identity.jobId)))
        }
    }

    @Test fun unknownOrChangedCaptureNeverCreatesAJob969() = runBlocking {
        withBulkLibrary(1) { b ->
            val jobs = b.store.libraryScrapeRuns()
            val valid = plan(b.sealed(b.allMatches()))
            val variants = listOf(valid.copy(total = valid.total + 1),
                valid.copy(identity = valid.identity.copy(captureId = UUID.randomUUID())),
                valid.copy(identity = valid.identity.copy(snapshotId = UUID.randomUUID())),
                valid.copy(identity = valid.identity.copy(generation = UUID.randomUUID())),
                valid.copy(identity = valid.identity.copy(epoch = valid.identity.epoch + 1)))
            val revision = b.store.snapshot().revision
            for (candidate in variants) {
                assertEquals(ScrapeRunRead.Changed, jobs.start(candidate))
                assertEquals(ScrapeRunRead.NotRecorded, jobs.inspect(candidate.identity.jobId))
            }
            assertEquals(revision, b.store.snapshot().revision)
            val created = record(jobs.start(valid))
            b.store.assetTransaction {
                usePrepared("UPDATE library_scrape_job SET payload=? WHERE jobId=?") {
                    it.bindBlob(1, ByteArray(ScrapeRunCodec.MAX_BYTES + 1))
                    it.bindText(2, valid.identity.jobId.toString()); it.step()
                }
            }
            assertEquals(ScrapeRunRead.Unknown(valid.identity.jobId), jobs.inspect(valid.identity.jobId))
            assertEquals("corruption must not cause recreation", ScrapeRunRead.Unknown(valid.identity.jobId),
                jobs.start(created.plan))
        }
    }

    @Test fun jobCapacityRefusesWithoutDeletingHistory969() = runBlocking {
        withBulkLibrary(0) { b ->
            val capture = b.sealed(b.allMatches())
            val jobs = b.store.libraryScrapeRuns()
            val made = (1..50).map { record(jobs.start(plan(capture))) }
            val revision = b.store.snapshot().revision
            val extra = plan(capture)
            assertEquals(ScrapeRunRead.Capacity, jobs.start(extra))
            assertEquals(ScrapeRunRead.NotRecorded, jobs.inspect(extra.identity.jobId))
            assertEquals(revision, b.store.snapshot().revision)
            for (kept in made) same(kept, record(jobs.inspect(kept.plan.identity.jobId)))
        }
    }

    @Test fun scrapeReferenceProtectsCaptureRetirement969() = runBlocking {
        withBulkLibrary(0) { b ->
            val capture = b.sealed(b.allMatches())
            val kept = record(b.store.libraryScrapeRuns().start(plan(capture)))
            val history = b.captures.history(b.context) as LibraryCaptureHistoryRead.Ready
            val retire = LibraryCaptureRetireCommand(UUID.randomUUID(), capture, history.authority)
            val revision = b.store.snapshot().revision
            assertEquals(LibraryCaptureRetireResult.Referenced, b.captures.retire(retire))
            assertEquals(revision, b.store.snapshot().revision)
            same(kept, record(b.store.libraryScrapeRuns().inspect(kept.plan.identity.jobId)))
            assertTrue((b.captures.history(b.context) as LibraryCaptureHistoryRead.Ready)
                .captures.any { it.operationId == capture.operationId })
        }
    }

    @Test fun failedTransactionKeepsNoJobOrReceipt969() = runBlocking {
        withBulkLibrary(0) { b ->
            val plan = plan(b.sealed(b.allMatches()))
            val revision = b.store.snapshot().revision
            val failure = runCatching {
                b.store.callerBoundTransaction { meta ->
                    record(ScrapeRunRows.start(this, meta, plan))
                    throw IOException("synthetic refusal after both row and receipt, before commit")
                }
            }.exceptionOrNull()
            assertTrue("the planned transaction failure occurred", failure is IOException)
            val jobs = b.store.libraryScrapeRuns()
            assertEquals(ScrapeRunRead.NotRecorded, jobs.inspect(plan.identity.jobId))
            assertEquals(ScrapeRunRead.NotRecorded, jobs.resolve(plan))
            assertEquals("both changes rolled back", revision, b.store.snapshot().revision)
            record(jobs.start(plan))
        }
    }

    private fun plan(capture: LibraryCapturedSnapshot) = ScrapeRunPlan(ScrapeRunIdentity(UUID.randomUUID(),
        capture.generation, capture.operationId, capture.snapshotId, capture.epoch), capture.expectedCount,
        ScrapeRunOptions(ScrapeRunProvider.FREE_ART, ScrapeRunOptions.FREE_ROLES, false, -1))

    private fun record(value: ScrapeRunRead): ScrapeRunRecord {
        assertTrue("$value", value is ScrapeRunRead.Recorded)
        return (value as ScrapeRunRead.Recorded).record
    }

    private fun same(expected: ScrapeRunRecord, actual: ScrapeRunRecord) =
        assertArrayEquals(ScrapeRunCodec.encode(expected), ScrapeRunCodec.encode(actual))
}
