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
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ScanSessionCoordinatorTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var name: String
    private lateinit var store: DurableStore

    @Before fun setup() {
        name = "persistence-test-session-coordinator-${UUID.randomUUID()}.db"
        store = DurableStore.open(context, name)
    }

    @After fun cleanup() = runBlocking { store.close(); deleteTestDatabase(context, name) }

    @Test fun startCreatesNoQueryAndCallerControlsTheOnlyContinuation() = runBlocking {
        val request = request("caller")
        var queries = 0
        val session = session {
            queries += 1
            rows(arrayOf("game", "application/octet-stream", "Game.rom", 4L, 5L, 0L))
        }

        assertEquals(ScanScheduleStartResult.Started, session.start(request))
        assertEquals(0, queries)
        val first = requireDirectory(session.dispatchNext(), ScanDirectoryAdapterResult.DirectoryComplete)
        assertEquals(1, queries)
        val completed = session.dispatch(requireNotNull(first.continuation)) as ScanEntryDispatchResult.CompletedRoot
        assertEquals(request.generationId, completed.receipt.generationId)
        assertEquals(request.rootId, completed.receipt.rootId)
        assertEquals(1, queries)
    }

    @Test fun queuedStopDelegatesWithoutCallingTheReader() = runBlocking {
        val request = request("stop")
        var queries = 0
        val session = session { queries += 1; rows() }

        assertEquals(ScanScheduleStartResult.Started, session.start(request))
        assertEquals(ScanScheduleStopResult.CancelledQueued, session.stop(request.generationId))
        assertEquals(ScanEntryDispatchResult.Admission(ScanScheduleAcquireResult.Empty), session.dispatchNext())
        assertEquals(0, queries)
        store.assetTransaction {
            assertEquals("cancelled", text("SELECT terminalReason FROM scan_admission_checkpoint WHERE generationId = '$requestGeneration'"))
            assertEquals("fenced", text("SELECT state FROM scan_generation WHERE generationId = '$requestGeneration'"))
        }
        val later = request.copy(generationId = UUID.randomUUID())
        assertEquals(ScanScheduleStartResult.Started, session.start(later))
        assertEquals(0, queries)
    }

    @Test fun freshSessionRejectsOldPermitThenRecoversOnlyTheDurableQueue() = runBlocking {
        val request = request("replacement")
        var firstQueries = 0
        val original = session {
            firstQueries += 1
            rows(arrayOf("folder", "vnd.android.document/directory", "Folder", null, null, 0L))
        }
        assertEquals(ScanScheduleStartResult.Started, original.start(request))
        val old = requireDirectory(original.dispatchNext(), ScanDirectoryAdapterResult.DirectoryComplete)
        val oldPermit = requireNotNull(old.continuation)
        assertEquals(1, firstQueries)

        store.close()
        store = DurableStore.open(context, name)
        var replacementQueries = 0
        val fresh = session {
            replacementQueries += 1
            rows(arrayOf("game", "application/octet-stream", "Game.rom", 4L, 5L, 0L))
        }
        val stale = requireDirectory(fresh.dispatch(oldPermit), ScanDirectoryAdapterResult.InvalidPermit)
        assertNull(stale.continuation)
        assertEquals(0, replacementQueries)

        val recovered = fresh.recover()
        assertFalse(recovered is ScanAdmissionSnapshotResult.StoreChanged)
        assertEquals(ScanEntryDispatchResult.Admission(ScanScheduleAcquireResult.Waiting),
            fresh.dispatchNext())
        assertEquals(0, replacementQueries)
        delay(1_100)
        val resumed = requireDirectory(fresh.dispatchNext(), ScanDirectoryAdapterResult.DirectoryComplete)
        assertNotSame(oldPermit, requireNotNull(resumed.continuation))
        assertEquals(1, replacementQueries)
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

    private suspend fun session(query: () -> Cursor): ScanSessionCoordinator = ScanSessionCoordinator.open(
        store,
        FakeGrants(true),
        SafChildReader { _, _, _ -> query() },
    )

    private fun requireDirectory(result: ScanEntryDispatchResult,
        expected: ScanDirectoryAdapterResult): ScanEntryDispatchResult.Directory =
        (result as? ScanEntryDispatchResult.Directory).also { assertEquals(expected, it?.result) }
            ?: error("Expected directory result")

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
