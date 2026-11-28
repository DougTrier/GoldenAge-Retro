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
import android.database.MatrixCursor
import android.net.Uri
import androidx.room.execSQL
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.CancellationException
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ScanEntryCoordinatorTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var name: String
    private lateinit var store: DurableStore

    @Before fun setup() {
        name = "persistence-test-entry-coordinator-${UUID.randomUUID()}.db"
        store = DurableStore.open(context, name)
    }

    @After fun cleanup() = runBlocking { store.close(); deleteTestDatabase(context, name) }

    @Test fun emptySchedulerDoesNotQueryOrCreateAnAdmission() = runBlocking {
        var queries = 0
        val coordinator = coordinator { queries += 1; rows() }

        assertEquals(
            ScanEntryDispatchResult.Admission(ScanScheduleAcquireResult.Empty),
            coordinator.dispatchNext(),
        )
        assertEquals(0, queries)
    }

    @Test fun oneDirectoryAtATimeRetainsPermitAndOnlyLaterEmptyFrontierFinishesRoot() = runBlocking {
        val generation = generation("entry-bridge")
        val scheduler = store.scanScheduler()
        assertEquals(ScanScheduleRequestResult.Queued, scheduler.request(generation))
        var queries = 0
        val coordinator = coordinator {
            queries += 1
            if (queries == 1) rows(
                arrayOf("folder", "vnd.android.document/directory", "Folder", null, null, 0L),
            ) else rows(
                arrayOf("game", "application/octet-stream", "Game.rom", 4L, 5L, 0L),
            )
        }

        val first = requireDirectory(coordinator.dispatchNext(), ScanDirectoryAdapterResult.DirectoryComplete)
        assertEquals(1, queries)
        store.assetTransaction {
            assertEquals("staging", text("SELECT state FROM scan_generation WHERE generationId = '$generation'"))
            assertEquals("attempt_charged", text("SELECT phase FROM scan_admission_checkpoint WHERE generationId = '$generation'"))
            assertEquals("pending", text("SELECT state FROM scan_frontier WHERE generationId = '$generation' AND documentId = 'folder'"))
        }

        val second = requireDirectory(coordinator.dispatch(requireNotNull(first.continuation)),
            ScanDirectoryAdapterResult.DirectoryComplete)
        assertEquals(2, queries)
        store.assetTransaction {
            assertEquals("attempt_charged", text("SELECT phase FROM scan_admission_checkpoint WHERE generationId = '$generation'"))
            assertEquals("complete", text("SELECT state FROM scan_frontier WHERE generationId = '$generation' AND documentId = 'folder'"))
        }

        val finished = coordinator.dispatch(requireNotNull(second.continuation)) as ScanEntryDispatchResult.CompletedRoot
        assertEquals(ScanPublicationReceipt("entry-bridge", generation, 1, 1), finished.receipt)
        assertEquals(finished.receipt, store.scanPublicationReceipts().receipt("entry-bridge"))
        assertEquals(2, queries)
        store.assetTransaction {
            assertEquals("complete_staged", text("SELECT state FROM scan_generation WHERE generationId = '$generation'"))
            assertEquals("completed_frontier", text("SELECT terminalReason FROM scan_admission_checkpoint WHERE generationId = '$generation'"))
            assertEquals(0L, count("SELECT COUNT(*) FROM content_set"))
        }
    }

    @Test fun stopAfterRetainedDirectoryFencesBeforeAResumedProviderQuery() = runBlocking {
        val generation = generation("entry-stop")
        val scheduler = store.scanScheduler()
        assertEquals(ScanScheduleRequestResult.Queued, scheduler.request(generation))
        var queries = 0
        val coordinator = coordinator {
            queries += 1
            rows(arrayOf("game", "application/octet-stream", "Game.rom", 4L, 5L, 0L))
        }
        val first = requireDirectory(coordinator.dispatchNext(), ScanDirectoryAdapterResult.DirectoryComplete)

        assertEquals(ScanScheduleStopResult.CancellingActive, coordinator.stop(generation))
        val cancelled = requireDirectory(coordinator.dispatch(requireNotNull(first.continuation)),
            ScanDirectoryAdapterResult.Cancelled)
        assertNull(cancelled.continuation)
        assertEquals(1, queries)
        store.assetTransaction {
            assertEquals("fenced", text("SELECT state FROM scan_generation WHERE generationId = '$generation'"))
            assertEquals("cancelled", text("SELECT terminalReason FROM scan_admission_checkpoint WHERE generationId = '$generation'"))
            assertEquals(0L, count("SELECT COUNT(*) FROM content_set"))
            assertEquals(0L, count("SELECT COUNT(*) FROM scan_publication_receipt"))
        }
    }

    @Test fun rootOrCheckpointReplacementAfterSealCannotEmitAReceipt() = runBlocking {
        for ((root, sql) in listOf("changed-root" to "UPDATE library_root SET availabilityRevision=2 WHERE rootId='changed-root'",
            "changed-checkpoint" to "UPDATE scan_admission_checkpoint SET terminalReason='cancelled' WHERE rootId='changed-checkpoint'")) {
            val generation = generation(root)
            assertEquals(ScanScheduleRequestResult.Queued, store.scanScheduler().request(generation))
            val coordinator = ScanEntryCoordinator.open(store, FakeGrants(true), SafChildReader { _, _, _ -> rows() }) {
                store.assetTransaction { execSQL(sql) }
            }
            val first = requireDirectory(coordinator.dispatchNext(), ScanDirectoryAdapterResult.DirectoryComplete)
            assertEquals(ScanEntryDispatchResult.ReceiptRefused(ScanPublicationAdmissionResult.GenerationIneligible),
                coordinator.dispatch(requireNotNull(first.continuation)))
            assertNull(store.scanPublicationReceipts().receipt(root))
        }
    }

    @Test fun cancellationAfterSealDoesNotEmitOrAdmitAReceipt() = runBlocking {
        val generation = generation("cancelled-handoff")
        assertEquals(ScanScheduleRequestResult.Queued, store.scanScheduler().request(generation))
        val coordinator = ScanEntryCoordinator.open(store, FakeGrants(true), SafChildReader { _, _, _ -> rows() }) {
            throw CancellationException("foreground stopped after seal")
        }
        val first = requireDirectory(coordinator.dispatchNext(), ScanDirectoryAdapterResult.DirectoryComplete)
        var cancelled = false
        try { coordinator.dispatch(requireNotNull(first.continuation)) } catch (_: CancellationException) { cancelled = true }
        assertEquals(true, cancelled)
        assertNull(store.scanPublicationReceipts().receipt("cancelled-handoff"))
        store.assetTransaction { assertEquals("complete_staged", text("SELECT state FROM scan_generation WHERE generationId='$generation'")) }
    }

    @Test fun storeReplacementAfterSealCannotEmitAReceipt() = runBlocking {
        val generation = generation("changed-store")
        assertEquals(ScanScheduleRequestResult.Queued, store.scanScheduler().request(generation))
        val coordinator = ScanEntryCoordinator.open(store, FakeGrants(true), SafChildReader { _, _, _ -> rows() }) {
            store.assetTransaction { execSQL("UPDATE store_meta SET generation='${UUID.randomUUID()}'") }
        }
        val first = requireDirectory(coordinator.dispatchNext(), ScanDirectoryAdapterResult.DirectoryComplete)
        assertEquals(ScanEntryDispatchResult.ReceiptRefused(ScanPublicationAdmissionResult.StoreChanged),
            coordinator.dispatch(requireNotNull(first.continuation)))
        store.assetTransaction { assertEquals(0L, count("SELECT COUNT(*) FROM scan_publication_receipt")) }
    }

    private suspend fun coordinator(query: () -> Cursor): ScanEntryCoordinator = ScanEntryCoordinator.open(
        store,
        FakeGrants(true),
        SafChildReader { _, _, _ -> query() },
    )

    private suspend fun generation(rootId: String): UUID {
        store.assetTransaction {
            execSQL("INSERT INTO library_root(rootId, desiredPlatformId, grantUri, availability, availabilityRevision, androidProfile, providerAuthority, treeDocumentId) VALUES ('$rootId', NULL, 'content://fixture/tree/tree-document', 'available', 1, 'personal', 'fixture', 'tree-document')")
        }
        return UUID.randomUUID().also { generation ->
            assertEquals(ScanStageBeginResult.Staged,
                store.scans().begin(ScanGenerationRequest(generation, rootId, 1, "tree-document", 1)))
        }
    }

    private fun requireDirectory(result: ScanEntryDispatchResult,
        expected: ScanDirectoryAdapterResult): ScanEntryDispatchResult.Directory =
        (result as? ScanEntryDispatchResult.Directory).also { assertEquals(expected, it?.result) }
            ?: error("Expected directory result")

    private fun rows(vararg rows: Array<Any?>): MatrixCursor = MatrixCursor(SafChildReader.projection()).also {
        cursor -> rows.forEach(cursor::addRow)
    }
    private suspend fun androidx.room.PooledConnection.count(sql: String): Long =
        usePrepared(sql) { check(it.step()); it.getLong(0) }
    private suspend fun androidx.room.PooledConnection.text(sql: String): String =
        usePrepared(sql) { check(it.step()); it.getText(0) }
    private class FakeGrants(private val granted: Boolean) : PersistedSafGrants {
        override fun hasPersistedRead(uri: Uri): Boolean = granted
        override fun takePersistedRead(uri: Uri, activityResultFlags: Int): Boolean = granted
    }
}
