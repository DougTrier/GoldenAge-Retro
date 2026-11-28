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
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ScanSessionEventCoordinatorTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var name: String
    private lateinit var store: DurableStore

    @Before fun setup() {
        name = "persistence-test-session-events-${UUID.randomUUID()}.db"
        store = DurableStore.open(context, name)
    }

    @After fun cleanup() = runBlocking { store.close(); deleteTestDatabase(context, name) }

    @Test fun recoverAndStartObserveWithoutQueryThenOneWakeRunsOneDirectory() = runBlocking {
        var queries = 0
        val events = events {
            queries += 1
            rows(arrayOf("folder", "vnd.android.document/directory", "Folder", null, null, 0L))
        }

        val initial = recovery(events.handle(ScanSessionEvent.Recover))
        assertTrue(initial is ScanAdmissionSnapshotResult.Available)
        assertEquals(0, (initial as ScanAdmissionSnapshotResult.Available).checkpoints.size)
        val request = request("observed")
        assertEquals(ScanScheduleStartResult.Started, started(events.handle(ScanSessionEvent.Start(request))))
        assertEquals(0, queries)

        val first = dispatch(events.handle(ScanSessionEvent.Wake(ScanSessionWakeSource.ForegroundCaller)))
        assertEquals(ScanSessionWakeSource.ForegroundCaller, first.source)
        val directory = directory(first.result, ScanDirectoryAdapterResult.DirectoryComplete)
        assertEquals(1, queries)
        assertEquals(2, storedFrontier(request.generationId))
        assertEquals(1, queries)
        assertEquals(request.generationId, requireNotNull(directory.continuation).generationId)
    }

    @Test fun retryWakeReportsWaitingUntilASeparateEligibleEvent() = runBlocking {
        val request = request("retry")
        val original = events { throw IOException("controlled retry") }
        assertEquals(ScanScheduleStartResult.Started, started(original.handle(ScanSessionEvent.Start(request))))
        assertEquals(ScanDirectoryAdapterResult.Retrying, directory(
            dispatch(original.handle(ScanSessionEvent.Wake(ScanSessionWakeSource.ForegroundCaller))).result,
            ScanDirectoryAdapterResult.Retrying,
        ).result)

        store.close()
        store = DurableStore.open(context, name)
        var replacementQueries = 0
        val recovered = events { replacementQueries += 1; rows() }
        val snapshot = recovery(recovered.handle(ScanSessionEvent.Recover))
        assertTrue(snapshot is ScanAdmissionSnapshotResult.Available)
        val available = snapshot as ScanAdmissionSnapshotResult.Available
        assertEquals(1, available.checkpoints.size)
        assertEquals(request.generationId, available.checkpoints.single().generationId)
        val waiting = dispatch(recovered.handle(ScanSessionEvent.Wake(ScanSessionWakeSource.RetryEligible)))
        assertEquals(ScanSessionWakeSource.RetryEligible, waiting.source)
        assertEquals(ScanEntryDispatchResult.Admission(ScanScheduleAcquireResult.Waiting), waiting.result)
        assertEquals(0, replacementQueries)

        delay(1_100)
        val later = dispatch(recovered.handle(ScanSessionEvent.Wake(ScanSessionWakeSource.RetryEligible)))
        assertEquals(ScanDirectoryAdapterResult.DirectoryComplete,
            directory(later.result, ScanDirectoryAdapterResult.DirectoryComplete).result)
        assertEquals(1, replacementQueries)
    }

    @Test fun stopBeforeExplicitContinuationFencesWithoutAnotherQuery() = runBlocking {
        val request = request("stop")
        var queries = 0
        val events = events {
            queries += 1
            if (queries == 1) rows(arrayOf("folder", "vnd.android.document/directory", "Folder", null, null, 0L))
            else rows(arrayOf("game", "application/octet-stream", "Game.rom", 4L, 5L, 0L))
        }
        assertEquals(ScanScheduleStartResult.Started, started(events.handle(ScanSessionEvent.Start(request))))
        val retained = directory(dispatch(events.handle(
            ScanSessionEvent.Wake(ScanSessionWakeSource.ForegroundCaller),
        )).result, ScanDirectoryAdapterResult.DirectoryComplete)
        val permit = requireNotNull(retained.continuation)
        assertEquals(1, queries)

        assertEquals(ScanScheduleStopResult.CancellingActive,
            stopped(events.handle(ScanSessionEvent.Stop(request.generationId))))
        assertEquals(ScanDirectoryAdapterResult.Cancelled, directory(dispatch(events.handle(
            ScanSessionEvent.Continue(ScanSessionWakeSource.ForegroundCaller, permit),
        )).result, ScanDirectoryAdapterResult.Cancelled).result)
        assertEquals(1, queries)
        store.assetTransaction {
            assertEquals("fenced", text("SELECT state FROM scan_generation WHERE generationId = '$requestGeneration'"))
        }
    }

    private lateinit var requestGeneration: UUID

    private suspend fun request(rootId: String): ScanGenerationRequest {
        store.assetTransaction {
            execSQL("INSERT INTO library_root(rootId, desiredPlatformId, grantUri, availability, availabilityRevision, androidProfile, providerAuthority, treeDocumentId) VALUES ('$rootId', NULL, 'content://fixture/tree/tree-document', 'available', 1, 'personal', 'fixture', 'tree-document')")
        }
        return ScanGenerationRequest(UUID.randomUUID(), rootId, 1, "tree-document", 1).also {
            requestGeneration = it.generationId
        }
    }

    private suspend fun events(query: () -> Cursor): ScanSessionEventCoordinator =
        ScanSessionEventCoordinator.open(store, FakeGrants(true), SafChildReader { _, _, _ -> query() })

    private fun recovery(result: ScanSessionEventResult): ScanAdmissionSnapshotResult =
        (result as? ScanSessionEventResult.Recovery)?.result ?: error("Expected recovery result")
    private fun started(result: ScanSessionEventResult): ScanScheduleStartResult =
        (result as? ScanSessionEventResult.Started)?.result ?: error("Expected start result")
    private fun stopped(result: ScanSessionEventResult): ScanScheduleStopResult =
        (result as? ScanSessionEventResult.Stopped)?.result ?: error("Expected stop result")
    private fun dispatch(result: ScanSessionEventResult): ScanSessionEventResult.Dispatch =
        result as? ScanSessionEventResult.Dispatch ?: error("Expected dispatch result")
    private fun directory(result: ScanEntryDispatchResult,
        expected: ScanDirectoryAdapterResult): ScanEntryDispatchResult.Directory =
        (result as? ScanEntryDispatchResult.Directory).also { assertEquals(expected, it?.result) }
            ?: error("Expected directory result")
    private suspend fun storedFrontier(generationId: UUID): Long = store.assetTransaction {
        usePrepared("SELECT COUNT(*) FROM scan_frontier WHERE generationId = '$generationId'") {
            check(it.step()); it.getLong(0)
        }
    }
    private fun rows(vararg rows: Array<Any?>): MatrixCursor = MatrixCursor(SafChildReader.projection()).also {
        cursor -> rows.forEach(cursor::addRow)
    }
    private suspend fun androidx.room.PooledConnection.text(sql: String): String =
        usePrepared(sql) { check(it.step()); it.getText(0) }
    private class FakeGrants(private val granted: Boolean) : PersistedSafGrants {
        override fun hasPersistedRead(uri: Uri): Boolean = granted
        override fun takePersistedRead(uri: Uri, activityResultFlags: Int): Boolean = granted
    }
}
