/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import android.database.MatrixCursor
import android.net.Uri
import androidx.room.execSQL
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LibraryScanActionControllerTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var name: String
    private lateinit var store: DurableStore
    private var queries = 0
    private val grants = object : PersistedSafGrants {
        override fun hasPersistedRead(uri: Uri) = true
        override fun takePersistedRead(uri: Uri, activityResultFlags: Int) = true
    }
    private fun reader() = SafChildReader { _, _, _ -> queries++; MatrixCursor(SafChildReader.projection()) }

    @Before fun setup() { name = "persistence-test-action-controller-${UUID.randomUUID()}.db"; store = DurableStore.open(context, name) }
    @After fun cleanup() = runBlocking { store.close(); deleteTestDatabase(context, name) }

    @Test fun accessFailureStatusWithoutTerminalEvidenceCannotLoopOrBecomePartialSuccess() = runBlocking {
        root("available",true)
        val real=ScanSessionEventCoordinator.open(store,grants,reader())
        var wakes=0
        val source=object : LibraryScanEventSource {
            override suspend fun handle(event: ScanSessionEvent): ScanSessionEventResult {
                if(event is ScanSessionEvent.Wake) {
                    wakes++
                    return ScanSessionEventResult.Dispatch(event.source,ScanEntryDispatchResult.Directory(ScanDirectoryAdapterResult.GrantUnavailable))
                }
                return real.handle(event)
            }
        }
        assertEquals(LibraryScanStatus.AccessUnavailable,LibraryScanController.forTesting(store) { source }.scanGames())
        assertEquals(1,wakes); assertEquals(0,queries)
        assertEquals(0L,count("SELECT COUNT(*) FROM scan_action_root WHERE phase IN ('failed','completed')"))
        assertEquals(1L,count("SELECT COUNT(*) FROM scan_action WHERE phase='stopped'"))
    }

    @Test fun mixedAvailabilityProducesExplicitPartialScopeAndFreshScanKeepsHistory() = runBlocking {
        root("available", true); root("offline", false)
        val events = ScanSessionEventCoordinator.open(store, grants, reader())
        val controller = LibraryScanController.forTesting(store) { events }
        assertEquals(LibraryScanStatus.StagedPartial, controller.scanGames())
        assertEquals(1, queries)
        assertEquals(1L, count("SELECT COUNT(*) FROM scan_action_root WHERE phase='completed'"))
        assertEquals(1L, count("SELECT COUNT(*) FROM scan_action_root WHERE phase='unavailable' AND requestedGenerationId IS NULL"))
        val original = store.scanPublicationReceipts().receipt("available")
        assertEquals(LibraryScanStatus.RecoveryAvailable, controller.recover()); assertEquals(1, queries)
        assertEquals(LibraryScanStatus.StagedPartial, controller.scanGames())
        assertEquals(2, queries)
        assertEquals(1L, count("SELECT COUNT(*) FROM scan_action WHERE phase='stopped'"))
        assertEquals(1L, count("SELECT COUNT(*) FROM scan_action WHERE phase='partial' AND activeSlot=1"))
        assertTrue(original?.generationId != store.scanPublicationReceipts().receipt("available")?.generationId)
        assertEquals(4L, count("SELECT COUNT(*) FROM scan_action_root"))
        assertEquals(0L, count("SELECT COUNT(*) FROM content_set"))
    }

    @Test fun unavailableOnlyScopeIsPreservedAndNeverQueriesAProvider() = runBlocking {
        root("offline", false)
        val events = ScanSessionEventCoordinator.open(store, grants, reader())
        assertEquals(LibraryScanStatus.NoAvailableFolders, LibraryScanController.forTesting(store) { events }.scanGames())
        assertEquals(0, queries); assertEquals(0L, count("SELECT COUNT(*) FROM scan_generation"))
        assertEquals(1L, count("SELECT COUNT(*) FROM scan_action_root WHERE phase='unavailable'"))
        assertEquals(1L, count("SELECT COUNT(*) FROM scan_action WHERE phase='partial'"))
    }

    @Test fun schedulerEmptyCannotSkipAMissingRequestedGeneration() = runBlocking {
        root("available", true)
        val delivered = mutableListOf<ScanSessionEvent>()
        val source = object : LibraryScanEventSource {
            override suspend fun handle(event: ScanSessionEvent): ScanSessionEventResult {
                delivered += event
                return when (event) {
                    ScanSessionEvent.Recover -> ScanSessionEventResult.Recovery(ScanAdmissionSnapshotResult.Available(emptyList()))
                    is ScanSessionEvent.Start -> ScanSessionEventResult.Started(ScanScheduleStartResult.Started)
                    is ScanSessionEvent.Wake -> ScanSessionEventResult.Dispatch(event.source, ScanEntryDispatchResult.Admission(ScanScheduleAcquireResult.Empty))
                    is ScanSessionEvent.Stop -> ScanSessionEventResult.Stopped(ScanScheduleStopResult.Missing)
                    else -> error("No continuation was supplied")
                }
            }
        }
        assertEquals(LibraryScanStatus.NotStarted, LibraryScanController.forTesting(store) { source }.scanGames())
        assertEquals(1, delivered.filterIsInstance<ScanSessionEvent.Start>().size)
        assertEquals(1, delivered.filterIsInstance<ScanSessionEvent.Wake>().size)
        assertEquals(1, delivered.filterIsInstance<ScanSessionEvent.Stop>().size)
        assertEquals(1L, count("SELECT COUNT(*) FROM scan_action WHERE phase='stopped'"))
        assertEquals(1L, count("SELECT COUNT(*) FROM scan_action_root WHERE phase='requested' AND receiptRevision IS NULL"))
        assertEquals(0L, count("SELECT COUNT(*) FROM scan_publication_receipt"))
    }

    @Test fun explicitScanRecoversActualCompletedGenerationWithoutStartingOrQueryingAgain() = runBlocking {
        root("available", true)
        val membership = ScanActionMembership.forStore(store); val progress = ScanActionProgress.forStore(store)
        var action = (membership.begin(UUID.randomUUID()) as ScanActionMembershipResult.Found).action
        action = (membership.captureNext(action.actionId, action.revision) as ScanActionMembershipResult.Found).action
        val requested = progress.request(action.actionId, action.revision, "available") as ScanActionProgressResult.Requested
        assertEquals(ScanScheduleStartResult.Started, ScanStartCoordinator.open(store).start(requested.request))
        val entry = ScanEntryCoordinator.open(store, grants, reader()) { throw CancellationException("cut before receipt") }
        val first = entry.dispatchNext() as ScanEntryDispatchResult.Directory
        var interrupted = false
        try { entry.dispatch(checkNotNull(first.continuation)) } catch (_: CancellationException) { interrupted = true }
        assertTrue(interrupted); assertEquals(1, queries)
        assertEquals(0L, count("SELECT COUNT(*) FROM scan_publication_receipt"))
        store.close(); store = DurableStore.open(context, name)
        val real = ScanSessionEventCoordinator.open(store, grants, reader())
        val delivered = mutableListOf<ScanSessionEvent>()
        val observed = object : LibraryScanEventSource {
            override suspend fun handle(event: ScanSessionEvent): ScanSessionEventResult { delivered += event; return real.handle(event) }
        }
        val controller = LibraryScanController.forTesting(store) { observed }
        assertEquals(LibraryScanStatus.RecoveryAvailable, controller.recover())
        assertEquals(0L, count("SELECT COUNT(*) FROM scan_publication_receipt")); assertEquals(1, queries)
        assertEquals(LibraryScanStatus.Staged, controller.scanGames())
        assertEquals(1, queries); assertTrue(delivered.all { it == ScanSessionEvent.Recover })
        assertEquals(requested.request.generationId, store.scanPublicationReceipts().receipt("available")?.generationId)
        assertEquals(1L, count("SELECT COUNT(*) FROM scan_generation"))
        assertEquals(1L, count("SELECT COUNT(*) FROM scan_action WHERE phase='ready' AND activeSlot=1"))
    }

    @Test fun staleControllerStopCannotStopANewerControllersAction() = runBlocking {
        withTimeout(10_000) {
            root("available", true)
            val real = ScanSessionEventCoordinator.open(store, grants, reader())
            val old = LibraryScanController.forTesting(store) { real }
            assertEquals(LibraryScanStatus.Staged, old.scanGames())
            val oldId = (ScanActionMembership.forStore(store).active() as ScanActionMembershipResult.Found).action.actionId
            val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
            var held = false
            val source = object : LibraryScanEventSource {
                override suspend fun handle(event: ScanSessionEvent): ScanSessionEventResult {
                    if (!held && event is ScanSessionEvent.Wake) { held = true; entered.complete(Unit); release.await() }
                    return real.handle(event)
                }
            }
            val newer = LibraryScanController.forTesting(store) { source }
            val running = async { newer.scanGames() }
            try {
                entered.await()
                val current = (ScanActionMembership.forStore(store).active() as ScanActionMembershipResult.Found).action
                assertTrue(current.actionId != oldId)
                assertEquals(LibraryScanStatus.Stopped, old.stop())
                assertEquals(ScanActionMembershipResult.Found(current), ScanActionMembership.forStore(store).active())
                assertEquals(1L, count("SELECT COUNT(*) FROM scan_admission_checkpoint WHERE phase='queued'"))
                release.complete(Unit)
                assertEquals(LibraryScanStatus.Staged, running.await()); assertEquals(2, queries)
            } finally { release.complete(Unit); running.join() }
        }
    }

    /**
     * October 14 (baseline 629, INV-545): a scan its process left sealed and unowned holds the active slot, so Clear said
     * "A scan is still finishing" for ever. Stop alone stops only what this controller owns; adopted by recover() first,
     * it stops, the slot is free and the clear is made, with Undo.
     */
    @Test fun aScanLeftByAnEndedProcessIsStoppedOnceAdoptedSoAClearCanBeMade() = runBlocking {
        root("available", true)
        val membership = ScanActionMembership.forStore(store)
        var action = (membership.begin(UUID.randomUUID()) as ScanActionMembershipResult.Found).action
        action = (membership.captureNext(action.actionId, action.revision) as ScanActionMembershipResult.Found).action
        assertEquals("prerequisite: a sealed scan holds the slot", "sealed", action.phase)
        store.close(); store = DurableStore.open(context, name)
        val events = ScanSessionEventCoordinator.open(store, grants, reader())
        val clear = LibraryClear.forTesting(store)
        val unadopted = LibraryScanController.forTesting(store) { events }
        unadopted.stop()
        assertEquals("Stop alone leaves a scan it does not own", LibraryClearResult.ScanActive, clear.clear(false))
        val controller = LibraryScanController.forTesting(store) { events }
        assertEquals(LibraryScanStatus.RecoveryAvailable, controller.recover())
        controller.stop()
        assertEquals(1L, count("SELECT COUNT(*) FROM scan_action WHERE phase='stopped' AND activeSlot IS NULL"))
        assertEquals("adopted and stopped, the clear is made", LibraryClearResult.Cleared, clear.clear(false))
        assertTrue("and Undo is offered", clear.undoAvailable())
        assertEquals("nothing was queried", 0, queries)
    }

    private suspend fun root(id: String, available: Boolean) = store.assetTransaction {
        val state = if (available) "available" else "unavailable"
        execSQL("INSERT INTO library_root VALUES ('$id',NULL,'content://fixture/tree/$id','$state',1,'personal','fixture','$id')")
    }
    private suspend fun count(sql: String) = store.assetTransaction { usePrepared(sql) { check(it.step()); it.getLong(0) } }
}
