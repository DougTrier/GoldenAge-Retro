/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import android.database.Cursor
import android.database.CursorWrapper
import android.database.MatrixCursor
import android.net.Uri
import android.os.CancellationSignal
import android.os.Bundle
import android.provider.DocumentsContract
import androidx.room.execSQL
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ScanDirectoryAdapterTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var name: String
    private lateinit var store: DurableStore
    private var now = 0L

    @Before fun setup() { name = "persistence-test-directory-adapter-${UUID.randomUUID()}.db"; store = DurableStore.open(context, name) }
    @After fun cleanup() = runBlocking { store.close(); deleteTestDatabase(context, name) }

    @Test fun completeDirectoryRetainsPermitAndStagesOnlyThatDirectory() = runBlocking {
        val generation = generation("complete")
        val scheduler = scheduler(maxPermits = 1)
        scheduler.request(generation)
        val permit = acquired(scheduler.acquire())
        val adapter = adapter(scheduler, grants = true, cursor = rows(
            arrayOf("game", "application/octet-stream", "Game.rom", 4L, 5L, 0L),
            arrayOf("folder", "vnd.android.document/directory", "Folder", null, null, 0L),
        ))
        assertEquals(ScanDirectoryAdapterResult.DirectoryComplete, adapter.run(permit))
        store.assetTransaction {
            assertEquals(2L, count("SELECT COUNT(*) FROM scan_observation WHERE generationId = '$generation'"))
            assertEquals("complete", text("SELECT state FROM scan_frontier WHERE generationId = '$generation' AND documentId = 'tree-document'"))
            assertEquals("pending", text("SELECT state FROM scan_frontier WHERE generationId = '$generation' AND documentId = 'folder'"))
            assertEquals(0L, count("SELECT COUNT(*) FROM content_set"))
        }
        assertEquals(ScanScheduleFinishResult.Incomplete, scheduler.finishAfterRootComplete(permit))
        assertEquals(ScanScheduleAcquireResult.Waiting, scheduler.acquire().result)
    }

    @Test fun fixtureCursorCloseEvidenceExcludesOldEpochsAndDuplicateCloses() {
        val provider = RealSafFixtureProvider()
        val events = RealSafFixtureProvider.Events
        events.reset()
        val old = requireNotNull(provider.queryChildDocuments("goldenage-fixture-root", SafChildReader.projection(), sortOrder = null))
        old.close()
        old.close()
        assertEquals(1, events.closeCount.get())
        val delayed = requireNotNull(provider.queryChildDocuments("goldenage-fixture-root", SafChildReader.projection(), sortOrder = null))
        events.reset()
        val current = requireNotNull(provider.queryChildDocuments("goldenage-fixture-root", SafChildReader.projection(), sortOrder = null))
        try {
            old.close()
            delayed.close()
            assertEquals(0, events.closeCount.get())
            current.close()
            current.close()
            assertEquals(1, events.childQueryCount.get())
            assertEquals(1, events.closeCount.get())
        } finally { old.close(); delayed.close(); current.close(); events.reset() }
    }

    @Test fun explicitRootSealTerminalizesOnlyACompleteCurrentFrontier() = runBlocking {
        val generation = generation("root-seal")
        val scheduler = scheduler(maxPermits = 1)
        scheduler.request(generation)
        val permit = acquired(scheduler.acquire())
        assertEquals(ScanDirectoryAdapterResult.DirectoryComplete,
            adapter(scheduler, true, rows(arrayOf("game", "application/octet-stream", "Game.rom", null, null, 0L))).run(permit))
        assertEquals(ScanScheduleFinishResult.Completed, scheduler.finishAfterRootComplete(permit))
        val checkpoint = store.scanAdmissions().checkpoint(generation)
        assertEquals(ScanAdmissionCheckpoints.TERMINAL, checkpoint?.phase)
        assertEquals(ScanAdmissionCheckpoints.COMPLETED_FRONTIER, checkpoint?.terminalReason)
        store.assetTransaction {
            assertEquals("complete_staged", text("SELECT state FROM scan_generation WHERE generationId = '$generation'"))
            assertEquals(0L, count("SELECT COUNT(*) FROM content_set"))
        }
        assertEquals(ScanScheduleAcquireResult.Empty, scheduler.acquire().result)
        val later = UUID.randomUUID()
        assertEquals(ScanStageBeginResult.Staged, store.scans().begin(ScanGenerationRequest(later, "root-seal", 1, "tree-document", 2)))
        assertEquals(ScanScheduleRequestResult.Queued, scheduler.request(later))
    }

    @Test fun staleRootFinishPermitCannotFenceItsReplacementAttempt() = runBlocking {
        val generation = generation("stale-root-finish")
        val scheduler = scheduler(maxPermits = 1)
        assertEquals(ScanScheduleRequestResult.Queued, scheduler.request(generation))
        val old = acquired(scheduler.acquire())
        assertEquals(ScanScheduleRetryResult.Requeued, scheduler.retryAfterQuiescence(old))
        now = 1_000L
        val replacement = acquired(scheduler.acquire())
        val gate = ScanRootFinishGate(store.scans(), scheduler, FakeGrants(true))
        assertEquals(ScanRootFinishResult.InvalidPermit, gate.finish(old))
        assertEquals(ScanAdmissionCheckpoints.CHARGED, store.scanAdmissions().checkpoint(generation)?.phase)
        store.assetTransaction {
            assertEquals("staging", text("SELECT state FROM scan_generation WHERE generationId = '$generation'"))
            assertEquals("pending", text("SELECT state FROM scan_frontier WHERE generationId = '$generation' AND documentId = 'tree-document'"))
        }
        assertEquals(ScanScheduleFinishResult.Incomplete, scheduler.finishAfterRootComplete(replacement))
    }

    @Test fun changedRootRefusesExplicitRootSealAndRetainsTheChargedPermit() = runBlocking {
        val generation = generation("root-seal-stale")
        val scheduler = scheduler(maxPermits = 1)
        scheduler.request(generation)
        val permit = acquired(scheduler.acquire())
        assertEquals(ScanDirectoryAdapterResult.DirectoryComplete,
            adapter(scheduler, true, rows()).run(permit))
        store.assetTransaction { execSQL("UPDATE library_root SET availabilityRevision = 2 WHERE rootId = 'root-seal-stale'") }
        assertEquals(ScanScheduleFinishResult.Refused, scheduler.finishAfterRootComplete(permit))
        assertEquals(ScanAdmissionCheckpoints.CHARGED, store.scanAdmissions().checkpoint(generation)?.phase)
        assertEquals(ScanScheduleAcquireResult.Waiting, scheduler.acquire().result)
    }

    @Test fun rootFinishGrantLookupCannotFenceAReplacementPermit() = runBlocking {
        val generation = generation("root-finish-grant-race")
        val scheduler = scheduler(maxPermits = 1)
        assertEquals(ScanScheduleRequestResult.Queued, scheduler.request(generation))
        val old = acquired(scheduler.acquire())
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val grants = object : PersistedSafGrants {
            override fun hasPersistedRead(uri: Uri): Boolean {
                entered.countDown()
                check(release.await(5, TimeUnit.SECONDS))
                return false
            }
            override fun takePersistedRead(uri: Uri, activityResultFlags: Int): Boolean = false
        }
        val finishing = async(Dispatchers.Default) { ScanRootFinishGate(store.scans(), scheduler, grants).finish(old) }
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            assertEquals(ScanScheduleRetryResult.Requeued, scheduler.retryAfterQuiescence(old))
            now = 1_000L
            val replacement = acquired(scheduler.acquire())
            release.countDown()
            assertEquals(ScanRootFinishResult.InvalidPermit, finishing.await())
            assertEquals(ScanAdmissionCheckpoints.CHARGED, store.scanAdmissions().checkpoint(generation)?.phase)
            store.assetTransaction {
                assertEquals("staging", text("SELECT state FROM scan_generation WHERE generationId = '$generation'"))
            }
            assertEquals(ScanScheduleFinishResult.Incomplete, scheduler.finishAfterRootComplete(replacement))
        } finally {
            release.countDown()
            finishing.join()
        }
    }

    @Test fun loadingDirectoryCleansBeforeItsOnlyDurableTailRetry() = runBlocking {
        val generation = generation("loading")
        val scheduler = scheduler()
        scheduler.request(generation)
        val permit = acquired(scheduler.acquire())
        val loading = object : CursorWrapper(rows(arrayOf("partial", "application/octet-stream", "Partial.rom", null, null, 0L))) {
            override fun getExtras(): Bundle = Bundle().apply { putBoolean(DocumentsContract.EXTRA_LOADING, true) }
        }
        assertEquals(ScanDirectoryAdapterResult.Retrying, adapter(scheduler, true, loading).run(permit))
        store.assetTransaction {
            assertEquals("staging", text("SELECT state FROM scan_generation WHERE generationId = '$generation'"))
            assertEquals(0L, count("SELECT COUNT(*) FROM scan_observation WHERE generationId = '$generation'"))
        }
        val checkpoint = store.scanAdmissions().checkpoint(generation)
        assertEquals(1, checkpoint?.attemptsStarted)
        assertEquals(ScanAdmissionCheckpoints.QUEUED, checkpoint?.phase)
        assertEquals(ScanScheduleAcquireResult.Waiting, scheduler.acquire().result)
        now = 1_000
        assertEquals(generation, acquired(scheduler.acquire()).generationId)
    }

    @Test fun absentPersistedGrantIssuesNoProviderQueryAndFencesAttempt() = runBlocking {
        val generation = generation("no-grant")
        val scheduler = scheduler()
        scheduler.request(generation)
        val permit = acquired(scheduler.acquire())
        var queries = 0
        val adapter = ScanDirectoryAdapter(store.scans(), scheduler, FakeGrants(false), SafChildReader { _, _, _ ->
            queries += 1; error("A missing grant must not query")
        })
        assertEquals(ScanDirectoryAdapterResult.GrantUnavailable, adapter.run(permit))
        assertEquals(0, queries)
        assertEquals(ScanAdmissionCheckpoints.TERMINAL, store.scanAdmissions().checkpoint(generation)?.phase)
        store.assetTransaction { assertEquals("fenced", text("SELECT state FROM scan_generation WHERE generationId = '$generation'")) }
    }

    @Test fun stopSignalsInFlightReaderFencesCallbacksAndWaitsForQuiescence() = runBlocking {
        val generation = generation("stop")
        val scheduler = scheduler(maxPermits = 1)
        scheduler.request(generation)
        val permit = acquired(scheduler.acquire())
        val entered = CountDownLatch(1); val release = CountDownLatch(1)
        var moves = 0
        val cursor = object : CursorWrapper(rows(*(0..200).map {
            arrayOf<Any?>("document-$it", "application/octet-stream", "Game-$it.rom", null, null, 0L)
        }.toTypedArray())) {
            override fun moveToNext(): Boolean {
                moves += 1
                if (moves == 201) { entered.countDown(); check(release.await(5, TimeUnit.SECONDS)) }
                return super.moveToNext()
            }
        }
        val adapter = adapter(scheduler, true, cursor)
        val running = async { adapter.run(permit) }
        assertTrue(withContext(Dispatchers.IO) { entered.await(5, TimeUnit.SECONDS) })
        assertEquals(ScanScheduleStopResult.CancellingActive, adapter.stop(generation))
        assertEquals(ScanScheduleAcquireResult.Waiting, scheduler.acquire().result)
        release.countDown()
        assertEquals(ScanDirectoryAdapterResult.Cancelled, running.await())
        assertEquals(ScanAdmissionCheckpoints.TERMINAL, store.scanAdmissions().checkpoint(generation)?.phase)
        store.assetTransaction { assertEquals("fenced", text("SELECT state FROM scan_generation WHERE generationId = '$generation'")) }
    }

    @Test fun deadlineSignalsLateReaderRetainsCapacityUntilCleanupRequeues() = runBlocking {
        val generation = generation("timeout")
        val nextGeneration = generation("timeout-next")
        val scheduler = scheduler(maxPermits = 1)
        assertEquals(ScanScheduleRequestResult.Queued, scheduler.request(generation))
        assertEquals(ScanScheduleRequestResult.Queued, scheduler.request(nextGeneration))
        val permit = acquired(scheduler.acquire())
        now = 0L
        val deadlineWaiting = CountDownLatch(1)
        val releaseDeadline = CountDownLatch(1)
        val readerBlocked = CountDownLatch(1)
        val releaseReader = CountDownLatch(1)
        lateinit var signal: CancellationSignal
        var moves = 0
        val cursor = object : CursorWrapper(rows(*(0..400).map {
            arrayOf<Any?>("timeout-$it", "application/octet-stream", "Timeout-$it.rom", null, null, 0L)
        }.toTypedArray())) {
            override fun moveToNext(): Boolean {
                moves += 1
                if (moves == 401) {
                    readerBlocked.countDown()
                    check(releaseReader.await(5, TimeUnit.SECONDS))
                }
                return super.moveToNext()
            }
        }
        val reader = SafChildReader { _, _, observed -> signal = observed; cursor }
        val adapter = ScanDirectoryAdapter(store.scans(), scheduler, FakeGrants(true), reader,
            monotonicMillis = { now }, waitForDeadline = {
                deadlineWaiting.countDown()
                check(withContext(Dispatchers.IO) { releaseDeadline.await(5, TimeUnit.SECONDS) })
            })
        val running = async(Dispatchers.Default) { adapter.run(permit) }
        try {
            assertTrue(withContext(Dispatchers.IO) { readerBlocked.await(5, TimeUnit.SECONDS) })
            assertTrue(withContext(Dispatchers.IO) { deadlineWaiting.await(5, TimeUnit.SECONDS) })
            now = 30_000L
            releaseDeadline.countDown()
            withTimeout(5_000) { while (!signal.isCanceled) yield() }
            assertFalse("deadline must wait for reader/cursor quiescence", running.isCompleted)
            assertEquals(ScanScheduleAcquireResult.Waiting, scheduler.acquire().result)
            store.assetTransaction {
                assertEquals(200L, count("SELECT COUNT(*) FROM scan_observation WHERE generationId = '$generation'"))
                assertEquals("leased", text("SELECT state FROM scan_frontier WHERE generationId = '$generation' AND documentId = 'tree-document'"))
            }
            releaseReader.countDown()
            assertEquals(ScanDirectoryAdapterResult.TimedOut, running.await())
            val checkpoint = store.scanAdmissions().checkpoint(generation)
            assertEquals(ScanAdmissionCheckpoints.QUEUED, checkpoint?.phase)
            assertEquals(1, checkpoint?.attemptsStarted)
            assertEquals(1_000L, checkpoint?.retryDelayMillis)
            store.assetTransaction {
                assertEquals("staging", text("SELECT state FROM scan_generation WHERE generationId = '$generation'"))
                assertEquals("pending", text("SELECT state FROM scan_frontier WHERE generationId = '$generation' AND documentId = 'tree-document'"))
                assertEquals(0L, count("SELECT COUNT(*) FROM scan_observation WHERE generationId = '$generation'"))
                assertEquals(0L, count("SELECT COUNT(*) FROM content_set"))
            }
            now = 31_000L
            val next = acquired(scheduler.acquire())
            assertEquals(nextGeneration, next.generationId)
            assertEquals(ScanScheduleRetryResult.Refused, scheduler.cancelAfterQuiescence(next))
        } finally {
            releaseDeadline.countDown()
            releaseReader.countDown()
            running.join()
        }
    }

    @Test fun repeatedTimeoutsReachTheExistingFiniteExhaustionBound() = runBlocking {
        val generation = generation("timeout-exhaustion")
        val scheduler = scheduler(maxPermits = 1)
        assertEquals(ScanScheduleRequestResult.Queued, scheduler.request(generation))
        now = 0L
        var deadlineWaiting = CountDownLatch(0)
        var releaseDeadline = CountDownLatch(0)
        var readerWaiting = CountDownLatch(0)
        var releaseReader = CountDownLatch(0)
        lateinit var signal: CancellationSignal
        val reader = SafChildReader { _, _, observed ->
            signal = observed
            readerWaiting.countDown()
            check(releaseReader.await(5, TimeUnit.SECONDS))
            rows()
        }
        val adapter = ScanDirectoryAdapter(store.scans(), scheduler, FakeGrants(true), reader,
            monotonicMillis = { now }, waitForDeadline = {
                deadlineWaiting.countDown()
                check(withContext(Dispatchers.IO) { releaseDeadline.await(5, TimeUnit.SECONDS) })
            })
        var permit = acquired(scheduler.acquire())
        repeat(ScanAdmissionCheckpoints.MAX_ATTEMPTS) { index ->
            deadlineWaiting = CountDownLatch(1)
            releaseDeadline = CountDownLatch(1)
            readerWaiting = CountDownLatch(1)
            releaseReader = CountDownLatch(1)
            val running = async(Dispatchers.Default) { adapter.run(permit) }
            try {
                assertTrue(withContext(Dispatchers.IO) { readerWaiting.await(5, TimeUnit.SECONDS) })
                assertTrue(withContext(Dispatchers.IO) { deadlineWaiting.await(5, TimeUnit.SECONDS) })
                now += 30_000L
                releaseDeadline.countDown()
                withTimeout(5_000) { while (!signal.isCanceled) yield() }
                assertEquals(ScanScheduleAcquireResult.Waiting, scheduler.acquire().result)
                releaseReader.countDown()
                assertEquals(ScanDirectoryAdapterResult.TimedOut, running.await())
                val checkpoint = store.scanAdmissions().checkpoint(generation)
                if (index + 1 < ScanAdmissionCheckpoints.MAX_ATTEMPTS) {
                    assertEquals(ScanAdmissionCheckpoints.QUEUED, checkpoint?.phase)
                    assertEquals(index + 1, checkpoint?.attemptsStarted)
                    now += 1_000L
                    permit = acquired(scheduler.acquire())
                } else {
                    assertEquals(ScanAdmissionCheckpoints.TERMINAL, checkpoint?.phase)
                    assertEquals(ScanAdmissionCheckpoints.EXHAUSTED, checkpoint?.terminalReason)
                    store.assetTransaction {
                        assertEquals("fenced", text("SELECT state FROM scan_generation WHERE generationId = '$generation'"))
                        assertEquals(0L, count("SELECT COUNT(*) FROM scan_observation WHERE generationId = '$generation'"))
                        assertEquals(0L, count("SELECT COUNT(*) FROM content_set"))
                    }
                    assertEquals(ScanScheduleAcquireResult.Empty, scheduler.acquire().result)
                }
            } finally {
                releaseDeadline.countDown()
                releaseReader.countDown()
                running.join()
            }
        }
    }

    @Test fun queryRowAndCloseFailuresEachCleanupBeforeRetrying() = runBlocking {
        for (fault in listOf("query", "row", "close")) {
            val generation = generation("failure-$fault")
            val scheduler = scheduler()
            scheduler.request(generation)
            val permit = acquired(scheduler.acquire())
            val reader = when (fault) {
                "query" -> SafChildReader { _, _, _ -> error("fixture query failure") }
                "row" -> SafChildReader { _, _, _ -> object : CursorWrapper(rows(arrayOf("row", "application/octet-stream", "Row.rom", null, null, 0L))) {
                    override fun moveToNext(): Boolean = error("fixture row failure")
                } }
                else -> SafChildReader { _, _, _ -> object : CursorWrapper(rows()) {
                    override fun close() { super.close(); error("fixture close failure") }
                } }
            }
            assertEquals(ScanDirectoryAdapterResult.Retrying,
                ScanDirectoryAdapter(store.scans(), scheduler, FakeGrants(true), reader).run(permit))
            assertEquals(ScanAdmissionCheckpoints.QUEUED, store.scanAdmissions().checkpoint(generation)?.phase)
            store.assetTransaction {
                assertEquals("staging", text("SELECT state FROM scan_generation WHERE generationId = '$generation'"))
                assertEquals(0L, count("SELECT COUNT(*) FROM scan_observation WHERE generationId = '$generation'"))
            }
        }
    }

    @Test fun changedRootBetweenReaderPagesFencesLateSinkInsteadOfRetryingIt() = runBlocking {
        val generation = generation("changed-between-pages")
        val scheduler = scheduler()
        scheduler.request(generation)
        val permit = acquired(scheduler.acquire())
        var moves = 0
        val cursor = object : CursorWrapper(rows(*(0..200).map {
            arrayOf<Any?>("document-$it", "application/octet-stream", "Game-$it.rom", null, null, 0L)
        }.toTypedArray())) {
            override fun moveToNext(): Boolean {
                moves += 1
                if (moves == 201) runBlocking { store.assetTransaction {
                    execSQL("UPDATE library_root SET availabilityRevision = 2 WHERE rootId = 'changed-between-pages'")
                } }
                return super.moveToNext()
            }
        }
        assertEquals(ScanDirectoryAdapterResult.Fenced, adapter(scheduler, true, cursor).run(permit))
        assertEquals(ScanAdmissionCheckpoints.TERMINAL, store.scanAdmissions().checkpoint(generation)?.phase)
        store.assetTransaction {
            assertEquals("fenced", text("SELECT state FROM scan_generation WHERE generationId = '$generation'"))
            assertEquals(0L, count("SELECT COUNT(*) FROM scan_observation WHERE generationId = '$generation'"))
        }
    }

    @Test fun unavailableAndProviderNoticeEachRemainIncompleteAndRetry() = runBlocking {
        for (outcome in listOf("unavailable", "notice")) {
            val generation = generation(outcome)
            val scheduler = scheduler()
            scheduler.request(generation)
            val permit = acquired(scheduler.acquire())
            val reader = if (outcome == "unavailable") SafChildReader { _, _, _ -> null }
            else SafChildReader { _, _, _ -> object : CursorWrapper(rows()) {
                override fun getExtras(): Bundle = Bundle().apply { putString(DocumentsContract.EXTRA_INFO, "fixture") }
            } }
            assertEquals(ScanDirectoryAdapterResult.Retrying,
                ScanDirectoryAdapter(store.scans(), scheduler, FakeGrants(true), reader).run(permit))
            assertEquals(ScanAdmissionCheckpoints.QUEUED, store.scanAdmissions().checkpoint(generation)?.phase)
            store.assetTransaction { assertEquals("staging", text("SELECT state FROM scan_generation WHERE generationId = '$generation'")) }
        }
    }

    @Test fun twoReaderPagesStageBeforeOnlyTheFinalPageCompletesDirectory() = runBlocking {
        val generation = generation("two-pages")
        val scheduler = scheduler()
        scheduler.request(generation)
        val permit = acquired(scheduler.acquire())
        val cursor = rows(*(0..200).map {
            arrayOf<Any?>("document-$it", "application/octet-stream", "Game-$it.rom", null, null, 0L)
        }.toTypedArray())
        assertEquals(ScanDirectoryAdapterResult.DirectoryComplete, adapter(scheduler, true, cursor).run(permit))
        store.assetTransaction {
            assertEquals(201L, count("SELECT COUNT(*) FROM scan_observation WHERE generationId = '$generation'"))
            assertEquals("complete", text("SELECT state FROM scan_frontier WHERE generationId = '$generation' AND documentId = 'tree-document'"))
        }
    }

    @Test fun replacedStoreOwnerRefusesLateReaderCallbackWithoutMutatingTheNewOwner() = runBlocking {
        val generation = generation("store-replaced")
        val scheduler = scheduler()
        scheduler.request(generation)
        val permit = acquired(scheduler.acquire())
        var moves = 0
        val cursor = object : CursorWrapper(rows(*(0..200).map {
            arrayOf<Any?>("document-$it", "application/octet-stream", "Game-$it.rom", null, null, 0L)
        }.toTypedArray())) {
            override fun moveToNext(): Boolean {
                moves += 1
                if (moves == 201) runBlocking { store.assetTransaction {
                    execSQL("UPDATE store_meta SET generation = '${UUID.randomUUID()}' WHERE id = 1")
                } }
                return super.moveToNext()
            }
        }
        assertEquals(ScanDirectoryAdapterResult.StoreChanged, adapter(scheduler, true, cursor).run(permit))
        store.assetTransaction {
            assertEquals(0L, count("SELECT COUNT(*) FROM scan_observation WHERE generationId = '$generation'"))
            assertEquals("leased", text("SELECT state FROM scan_frontier WHERE generationId = '$generation' AND documentId = 'tree-document'"))
        }
        assertEquals(ScanScheduleRetryResult.StoreChanged,
            scheduler.cancelAfterQuiescence(permit))
    }

    @Test fun retriedDirectoryRejectsItsOldLeaseAndOnlyFreshAttemptCanComplete() = runBlocking {
        val generation = generation("late-after-retry")
        val scheduler = scheduler()
        scheduler.request(generation)
        val first = acquired(scheduler.acquire())
        var oldLease: ScanFrontierLease? = null
        val loading = SafChildReader { _, _, _ ->
            oldLease = runBlocking { store.assetTransaction {
                usePrepared("SELECT leaseToken FROM scan_frontier WHERE generationId = ? AND documentId = 'tree-document'") {
                    it.bindText(1, generation.toString()); check(it.step())
                    ScanFrontierLease(ScanFrontierEntry("tree-document", null, 0), UUID.fromString(it.getText(0)))
                }
            } }
            object : CursorWrapper(rows()) {
                override fun getExtras(): Bundle = Bundle().apply { putBoolean(DocumentsContract.EXTRA_LOADING, true) }
            }
        }
        assertEquals(ScanDirectoryAdapterResult.Retrying,
            ScanDirectoryAdapter(store.scans(), scheduler, FakeGrants(true), loading).run(first))
        val stale = requireNotNull(oldLease)
        assertEquals(ScanObservationResult.InvalidParent, store.scans().record(generation, stale,
            listOf(ScanObservation("late", "tree-document", null, null, null, null, null))))
        now = 1_000
        val replacement = acquired(scheduler.acquire())
        assertEquals(ScanDirectoryAdapterResult.DirectoryComplete,
            adapter(scheduler, true, rows(arrayOf("fresh", "application/octet-stream", "Fresh.rom", null, null, 0L))).run(replacement))
        store.assetTransaction {
            assertEquals(1L, count("SELECT COUNT(*) FROM scan_observation WHERE generationId = '$generation'"))
            assertEquals("Fresh.rom", text("SELECT displayName FROM scan_observation WHERE generationId = '$generation'"))
        }
    }

    private suspend fun adapter(scheduler: ScanAdmissionScheduler, grants: Boolean, cursor: Cursor) =
        ScanDirectoryAdapter(store.scans(), scheduler, FakeGrants(grants), SafChildReader { _, _, _ -> cursor })
    private suspend fun scheduler(maxPermits: Int = 4) = ScanAdmissionScheduler(store.scanAdmissions(), { now },
        ScanRetryPolicy(baseDelayMillis = 1_000, maxDelayMillis = 1_000), maxPermits)
    private suspend fun generation(
        rootId: String,
        grantUri: String = "content://fixture/tree/tree-document",
        providerAuthority: String = "fixture",
        treeDocumentId: String = "tree-document",
    ): UUID {
        store.assetTransaction {
            execSQL("INSERT INTO library_root(rootId, desiredPlatformId, grantUri, availability, availabilityRevision, androidProfile, providerAuthority, treeDocumentId) VALUES ('$rootId', NULL, '$grantUri', 'available', 1, 'personal', '$providerAuthority', '$treeDocumentId')")
        }
        return UUID.randomUUID().also { generation ->
            assertEquals(ScanStageBeginResult.Staged, store.scans().begin(ScanGenerationRequest(generation, rootId, 1, treeDocumentId, 1)))
        }
    }
    private fun acquired(result: ScanScheduleAcquire): ScanScheduledPermit = requireNotNull(result.permit)
    private fun rows(vararg rows: Array<Any?>): MatrixCursor = MatrixCursor(SafChildReader.projection()).also { cursor -> rows.forEach(cursor::addRow) }
    private suspend fun androidx.room.PooledConnection.count(sql: String): Long = usePrepared(sql) { check(it.step()); it.getLong(0) }
    private suspend fun androidx.room.PooledConnection.text(sql: String): String = usePrepared(sql) { check(it.step()); it.getText(0) }
    private class FakeGrants(private val granted: Boolean) : PersistedSafGrants {
        override fun hasPersistedRead(uri: Uri): Boolean = granted
        override fun takePersistedRead(uri: Uri, activityResultFlags: Int): Boolean = granted
    }
}
