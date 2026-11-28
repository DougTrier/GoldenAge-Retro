/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.room.execSQL
import org.junit.After
import android.database.MatrixCursor
import android.database.CursorWrapper
import android.net.Uri
import android.os.Bundle
import android.provider.DocumentsContract
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LibraryScanControllerTest {
    private val fixtureStores = mutableListOf<Pair<DurableStore, String>>()

    @After fun closeControllerFixtures() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        for ((store, name) in fixtureStores) { store.close(); deleteTestDatabase(context, name) }
    }

    /** Lifecycle doubles use real action rows; only their core event timing is simulated. */
    private suspend fun controller(roots: LibraryFolderRoots, sourceFactory: suspend () -> LibraryScanEventSource): LibraryScanController {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "persistence-test-controller-action-${UUID.randomUUID()}.db"
        val store = DurableStore.open(context, name)
        fixtureStores += store to name
        var cursor: String? = null
        do {
            val page = roots.availableScanRoots(cursor)
            store.assetTransaction {
                for (root in page.roots) usePrepared("INSERT INTO library_root VALUES (?,NULL,?,'available',?,'personal','fixture',?)") {
                    it.bindText(1, root.rootId); it.bindText(2, "content://fixture/tree/${root.treeDocumentId}")
                    it.bindLong(3, root.availabilityRevision); it.bindText(4, root.treeDocumentId); it.step()
                }
            }
            cursor = if (page.hasMore) page.roots.last().rootId else null
        } while (cursor != null)
        return LibraryScanController.forTesting(store, sourceFactory = sourceFactory)
    }

    @Test fun realSessionStagesTwoSelectedRootsAndRecoveryDoesNotClaimCompletion() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "persistence-test-library-controller-${UUID.randomUUID()}.db"
        val store = DurableStore.open(context, name)
        try {
            val roots = StoreLibraryFolderRoots(store)
            listOf("one", "two").forEach { id ->
                roots.register(LibraryFolderCandidate("content://fixture/tree/$id", "personal", "fixture", id))
            }
            var queries = 0
            val events = ScanSessionEventCoordinator.open(store, Granted(), SafChildReader { _, _, _ ->
                queries += 1
                MatrixCursor(SafChildReader.projection())
            })
            val controller = LibraryScanController.forTesting(store) { events }
            assertEquals(LibraryScanStatus.Idle, controller.recover())
            assertEquals(0, queries)
            assertEquals(LibraryScanStatus.Staged, controller.scanGames())
            assertEquals(2, queries)
            store.assetTransaction {
                usePrepared("SELECT COUNT(*) FROM scan_generation WHERE state = 'complete_staged'") {
                    check(it.step()); assertEquals(2L, it.getLong(0))
                }
                usePrepared("SELECT COUNT(*) FROM scan_publication_receipt") { check(it.step()); assertEquals(2L, it.getLong(0)) }
                usePrepared("SELECT COUNT(*) FROM content_set") { check(it.step()); assertEquals(0L, it.getLong(0)) }
            }
            assertEquals(LibraryScanStatus.RecoveryAvailable, controller.recover())
            assertEquals(2, queries)
        } finally {
            store.close()
            deleteTestDatabase(context, name)
        }
    }

    @Test fun refusalAfterAnAcceptedRootFencesThatQueuedWork() = runBlocking {
        val source = ScriptedSource(
            ScanSessionEventResult.Recovery(ScanAdmissionSnapshotResult.Available(emptyList())),
            ScanSessionEventResult.Started(ScanScheduleStartResult.Started),
            ScanSessionEventResult.Started(ScanScheduleStartResult.AdmissionRefused(ScanAdmissionRequestResult.AtCapacity)),
            ScanSessionEventResult.Stopped(ScanScheduleStopResult.CancelledQueued),
        )
        val roots = PagedRoots(mapOf(null to LibraryScanRootPage(listOf(root("one"), root("two")), false)))
        assertEquals(LibraryScanStatus.NotStarted, controller(roots) { source }.scanGames())
        val first = source.events.filterIsInstance<ScanSessionEvent.Start>().first().request.generationId
        val started = source.events.filterIsInstance<ScanSessionEvent.Start>().map { it.request.generationId }
        assertEquals(first, started.first())
        assertEquals(started.map { ScanSessionEvent.Stop(it) }, source.events.filterIsInstance<ScanSessionEvent.Stop>())
        assertTrue(source.events.none { it is ScanSessionEvent.Wake })
    }

    @Test fun stopFencesAnUncooperativeQueryAndReplacementRecoveryNeverRevivesIt() = runBlocking {
        withTimeout(10_000) {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val name = "persistence-test-library-controller-stop-${UUID.randomUUID()}.db"
            val store = DurableStore.open(context, name)
            val entered = CountDownLatch(1)
            val release = CountDownLatch(1)
            val oldQueries = AtomicInteger()
            val replacementQueries = AtomicInteger()
            try {
                val roots = StoreLibraryFolderRoots(store)
                roots.register(candidate("stopped-root"))
                val oldEvents = ScanSessionEventCoordinator.open(store, Granted(), SafChildReader { _, _, _ ->
                    oldQueries.incrementAndGet()
                    entered.countDown()
                    check(release.await(5, TimeUnit.SECONDS))
                    MatrixCursor(SafChildReader.projection())
                })
                val old = LibraryScanController.forTesting(store) { oldEvents }
                val oldAction = async { old.scanGames() }
                assertTrue(withContext(Dispatchers.IO) { entered.await(5, TimeUnit.SECONDS) })
                assertEquals(LibraryScanStatus.Stopped, old.stop())
                assertEquals(1L, count(store, "SELECT COUNT(*) FROM scan_generation WHERE state = 'fenced'"))

                val replacementEvents = ScanSessionEventCoordinator.open(store, Granted(), SafChildReader { _, _, _ ->
                    replacementQueries.incrementAndGet()
                    MatrixCursor(SafChildReader.projection())
                })
                val replacement = LibraryScanController.forTesting(store) { replacementEvents }
                assertEquals(LibraryScanStatus.Busy, replacement.recover())
                assertEquals(LibraryScanStatus.Busy, replacement.scanGames())
                assertEquals(1, oldQueries.get())
                assertEquals(0, replacementQueries.get())

                release.countDown()
                assertEquals(LibraryScanStatus.Stopped, oldAction.await())
                assertEquals(1L, count(store, "SELECT COUNT(*) FROM scan_generation WHERE state = 'fenced'"))
                assertEquals(0L, count(store, "SELECT COUNT(*) FROM scan_generation WHERE state = 'complete_staged'"))
                assertEquals(LibraryScanStatus.Staged, replacement.scanGames())
                assertEquals(1, replacementQueries.get())
                assertEquals(1L, count(store, "SELECT COUNT(*) FROM scan_generation WHERE state = 'complete_staged'"))
            } finally {
                release.countDown()
                store.close()
                deleteTestDatabase(context, name)
            }
        }
    }

    @Test fun explicitRetryCompletesEveryPartiallyStartedRootWithoutCompletingTheRetry() = runBlocking {
        withTimeout(10_000) {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val name = "persistence-test-library-controller-retry-${UUID.randomUUID()}.db"
            val store = DurableStore.open(context, name)
            try {
                val roots = StoreLibraryFolderRoots(store)
                roots.register(candidate("retry-one"))
                roots.register(candidate("retry-two"))
                val queries = AtomicInteger()
                val events = ScanSessionEventCoordinator.open(store, Granted(), SafChildReader { _, _, _ ->
                    if (queries.incrementAndGet() == 1) loadingCursor() else MatrixCursor(SafChildReader.projection())
                })
                val controller = LibraryScanController.forTesting(store) { events }
                assertEquals(LibraryScanStatus.WaitingForProvider, controller.scanGames())
                assertEquals(1, queries.get())
                assertEquals(0L, count(store, "SELECT COUNT(*) FROM scan_generation WHERE state = 'complete_staged'"))
                assertEquals(2L, count(store, "SELECT COUNT(*) FROM scan_generation WHERE state = 'staging'"))

                delay(1_100)
                assertEquals(LibraryScanStatus.Staged, controller.scanGames())
                assertEquals(3, queries.get())
                assertEquals(2L, count(store, "SELECT COUNT(*) FROM scan_generation WHERE state = 'complete_staged'"))
                assertEquals(0L, count(store, "SELECT COUNT(*) FROM scan_generation WHERE state = 'staging'"))
            } finally {
                store.close()
                deleteTestDatabase(context, name)
            }
        }
    }

    @Test fun realStorePagesPast128RootsWithoutSkippingOrPublishing() = runBlocking {
        withTimeout(30_000) {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val name = "persistence-test-library-controller-pages-${UUID.randomUUID()}.db"
            val store = DurableStore.open(context, name)
            try {
                val roots = StoreLibraryFolderRoots(store)
                (1..129).forEach { roots.register(candidate("page-${it.toString().padStart(3, '0')}")) }
                val queries = AtomicInteger()
                val events = ScanSessionEventCoordinator.open(store, Granted(), SafChildReader { _, _, _ ->
                    if (queries.incrementAndGet() == 1) runBlocking {
                        assertEquals(129L, count(store, "SELECT COUNT(*) FROM scan_action_root r JOIN scan_action a ON a.actionId=r.actionId WHERE a.activeSlot=1 AND a.phase='sealed'"))
                        assertEquals(1L, count(store, "SELECT COUNT(*) FROM scan_action WHERE phase='stopped'"))
                    }
                    MatrixCursor(SafChildReader.projection())
                })
                var changed = false
                val controller = LibraryScanController.forTesting(store, actionsFactory = {
                    val real = StoreLibraryScanActions.open(store)
                    object : LibraryScanActions by real {
                        override suspend fun capture(action: ScanActionSnapshot): ScanActionMembershipResult {
                            val result = real.capture(action)
                            if (!changed && result is ScanActionMembershipResult.Found && result.action.phase == "collecting") {
                                changed = true
                                store.assetTransaction { execSQL("UPDATE library_root SET availabilityRevision=availabilityRevision+1 WHERE rootId=(SELECT MIN(rootId) FROM library_root)") }
                            }
                            return result
                        }
                    }
                }) { events }
                assertEquals(LibraryScanStatus.Staged, controller.scanGames())
                assertEquals(129, queries.get())
                assertEquals(129L, count(store, "SELECT COUNT(*) FROM scan_generation WHERE state = 'complete_staged'"))
                assertEquals(0L, count(store, "SELECT COUNT(*) FROM content_set"))
            } finally {
                store.close()
                deleteTestDatabase(context, name)
            }
        }
    }

    private class Granted : PersistedSafGrants {
        override fun hasPersistedRead(uri: Uri): Boolean = true
        override fun takePersistedRead(uri: Uri, activityResultFlags: Int): Boolean = true
    }

    @Test fun emptyRecoveryDoesNotClaimACompletedScan() = runBlocking {
        val source = ScriptedSource(ScanSessionEventResult.Recovery(ScanAdmissionSnapshotResult.Available(emptyList())))
        assertEquals(LibraryScanStatus.Idle,
            controller(PagedRoots.single(root("one"))) { source }.recover())
    }

    @Test fun refusedStartsNeverFallThroughToStaged() = runBlocking {
        val refused = listOf(
            ScanScheduleStartResult.StageRefused(ScanStageBeginResult.RootUnavailable),
            ScanScheduleStartResult.StageRefused(ScanStageBeginResult.RootChanged),
            ScanScheduleStartResult.StageRefused(ScanStageBeginResult.ActiveGeneration),
            ScanScheduleStartResult.AdmissionRefused(ScanAdmissionRequestResult.AtCapacity),
            ScanScheduleStartResult.OrphanFenced,
        )
        for (result in refused) {
            val source = ScriptedSource(
                ScanSessionEventResult.Recovery(ScanAdmissionSnapshotResult.Available(emptyList())),
                ScanSessionEventResult.Started(result),
            )
            assertEquals(LibraryScanStatus.NotStarted,
                controller(PagedRoots.single(root("one"))) { source }.scanGames())
            assertTrue(source.events.none { it is ScanSessionEvent.Wake })
        }
    }

    @Test fun unrelatedLegacyGenerationIsFencedBeforeExplicitNewAction() = runBlocking {
        val checkpoint = ScanAdmissionCheckpoint("one", UUID.randomUUID(), 1L, 1L, 1, 100L, "queued", null)
        val source = ScriptedSource(
            ScanSessionEventResult.Recovery(ScanAdmissionSnapshotResult.Available(listOf(checkpoint))),
            ScanSessionEventResult.Stopped(ScanScheduleStopResult.CancelledQueued),
            ScanSessionEventResult.Started(ScanScheduleStartResult.Started),
            dispatch(ScanEntryDispatchResult.Admission(ScanScheduleAcquireResult.Waiting)),
        )
        assertEquals(LibraryScanStatus.WaitingForProvider,
            controller(PagedRoots.single(root("one"))) { source }.scanGames())
    }

    @Test fun duplicateActionIsRejectedWhileStoppedProviderIsStillReturning() = runBlocking {
        withTimeout(5_000) {
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val source = BlockingSource(entered, release, blockStart = false)
            val controller = controller(PagedRoots.single(root("one"))) { source }
            val first = async { controller.scanGames() }
            entered.await()
            assertEquals(LibraryScanStatus.Stopped, controller.stop())
            val duplicate = async(start = CoroutineStart.UNDISPATCHED) { controller.scanGames() }
            assertTrue("A second scan must not queue behind the old provider", duplicate.isCompleted)
            assertEquals(LibraryScanStatus.Busy, duplicate.await())
            assertEquals(LibraryScanStatus.Busy, controller.recover())
            release.complete(Unit)
            assertEquals(LibraryScanStatus.Stopped, first.await())
            assertEquals(1, source.events.filterIsInstance<ScanSessionEvent.Start>().size)
            assertEquals(1, source.events.filterIsInstance<ScanSessionEvent.Wake>().size)
        }
    }

    @Test fun cancellationDuringStartFencesThePossiblyCommittedGeneration() = runBlocking {
        withTimeout(5_000) {
            val entered = CompletableDeferred<Unit>()
            val source = BlockingSource(entered, null, blockStart = true)
            val controller = controller(PagedRoots.single(root("one"))) { source }
            val scan = launch { controller.scanGames() }
            entered.await()
            scan.cancelAndJoin()
            val generation = source.events.filterIsInstance<ScanSessionEvent.Start>().single().request.generationId
            assertTrue(source.events.contains(ScanSessionEvent.Stop(generation)))
            assertTrue(source.events.none { it is ScanSessionEvent.Wake })
        }
    }

    @Test fun stopDuringRecoveryFencesLateRecoveredWorkWithoutDispatch() = runBlocking {
        withTimeout(5_000) {
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val generation = UUID.randomUUID()
            val events = mutableListOf<ScanSessionEvent>()
            val source = object : LibraryScanEventSource {
                override suspend fun handle(event: ScanSessionEvent): ScanSessionEventResult {
                    events += event
                    return when (event) {
                        ScanSessionEvent.Recover -> {
                            entered.complete(Unit)
                            release.await()
                            ScanSessionEventResult.Recovery(ScanAdmissionSnapshotResult.Available(listOf(
                                ScanAdmissionCheckpoint("one", generation, 1L, 1L, 0, 0L, "queued", null),
                            )))
                        }
                        is ScanSessionEvent.Stop -> ScanSessionEventResult.Stopped(ScanScheduleStopResult.CancelledQueued)
                        else -> error("Stop must prevent new work")
                    }
                }
            }
            val controller = controller(PagedRoots.single(root("one"))) { source }
            val scan = async { controller.scanGames() }
            entered.await()
            assertEquals(LibraryScanStatus.Stopped, controller.stop())
            release.complete(Unit)
            assertEquals(LibraryScanStatus.Stopped, scan.await())
            assertEquals(listOf(ScanSessionEvent.Recover, ScanSessionEvent.Stop(generation)), events)
        }
    }

    @Test fun storeFailureIsVisibleAndActionOwnershipIsReleased() = runBlocking {
        var fail = true
        val source = object : LibraryScanEventSource {
            override suspend fun handle(event: ScanSessionEvent): ScanSessionEventResult {
                if (fail) { fail = false; error("Injected read failure") }
                return ScanSessionEventResult.Recovery(ScanAdmissionSnapshotResult.Available(emptyList()))
            }
        }
        val controller = controller(PagedRoots.single(root("one"))) { source }
        assertEquals(LibraryScanStatus.Failed, controller.recover())
        assertEquals(LibraryScanStatus.Idle, controller.recover())
    }

    private class BlockingSource(private val entered: CompletableDeferred<Unit>,
        private val release: CompletableDeferred<Unit>?, private val blockStart: Boolean) : LibraryScanEventSource {
        val events = mutableListOf<ScanSessionEvent>()
        override suspend fun handle(event: ScanSessionEvent): ScanSessionEventResult {
            events += event
            return when (event) {
                ScanSessionEvent.Recover -> ScanSessionEventResult.Recovery(ScanAdmissionSnapshotResult.Available(emptyList()))
                is ScanSessionEvent.Start -> {
                    if (blockStart) { entered.complete(Unit); awaitCancellation() }
                    ScanSessionEventResult.Started(ScanScheduleStartResult.Started)
                }
                is ScanSessionEvent.Wake -> {
                    entered.complete(Unit)
                    requireNotNull(release).await()
                    dispatch(ScanEntryDispatchResult.Admission(ScanScheduleAcquireResult.Empty))
                }
                is ScanSessionEvent.Stop -> ScanSessionEventResult.Stopped(ScanScheduleStopResult.CancellingActive)
                else -> error("Unexpected event")
            }
        }
    }

    @Test fun refusedReceiptStopsTheForegroundActionWithoutAnotherDispatch() = runBlocking {
        for ((refusal, status) in listOf(
            ScanPublicationAdmissionResult.GenerationIneligible to LibraryScanStatus.Stopped,
            ScanPublicationAdmissionResult.StoreChanged to LibraryScanStatus.StoreChanged)) {
            val source = ScriptedSource(
                ScanSessionEventResult.Recovery(ScanAdmissionSnapshotResult.Available(emptyList())),
                ScanSessionEventResult.Started(ScanScheduleStartResult.Started),
                dispatch(ScanEntryDispatchResult.ReceiptRefused(refusal)),
            )
            val roots = PagedRoots(mapOf(null to LibraryScanRootPage(listOf(root("first")), hasMore = false)))
            assertEquals(status, controller(roots) { source }.scanGames())
            assertEquals(1, source.events.filterIsInstance<ScanSessionEvent.Wake>().size)
        }
    }

    @Test fun unrelatedCompletionCannotBeAdoptedAfterReturnedContinuation() = runBlocking {
        val permit = ScanScheduledPermit("first", UUID.randomUUID(), UUID.randomUUID())
        val source = ScriptedSource(
            ScanSessionEventResult.Recovery(ScanAdmissionSnapshotResult.Available(emptyList())),
            ScanSessionEventResult.Started(ScanScheduleStartResult.Started),
            ScanSessionEventResult.Started(ScanScheduleStartResult.Started),
            dispatch(ScanEntryDispatchResult.Directory(ScanDirectoryAdapterResult.DirectoryComplete, permit)),
            dispatch(ScanEntryDispatchResult.CompletedRoot(ScanPublicationReceipt(permit.rootId, permit.generationId, 1, 1))),
            ScanSessionEventResult.Stopped(ScanScheduleStopResult.CancelledQueued),
            ScanSessionEventResult.Stopped(ScanScheduleStopResult.CancelledQueued),
        )
        val roots = PagedRoots(
            mapOf(
                null to LibraryScanRootPage(listOf(root("first")), hasMore = true),
                "first" to LibraryScanRootPage(listOf(root("second")), hasMore = false),
            ),
        )

        assertEquals(LibraryScanStatus.Stopped, controller(roots) { source }.scanGames())
        assertEquals(listOf(null, "first"), roots.requests)
        assertEquals(listOf("first", "second"), source.events.filterIsInstance<ScanSessionEvent.Start>()
            .map { it.request.rootId })
        assertEquals(1, source.events.filterIsInstance<ScanSessionEvent.Continue>().size)
        assertEquals(1, source.events.filterIsInstance<ScanSessionEvent.Wake>().size)
    }

    @Test fun waitingRetryReturnsWithoutCreatingASecondDispatchOrTimer() = runBlocking {
        val source = ScriptedSource(
            ScanSessionEventResult.Recovery(ScanAdmissionSnapshotResult.Available(emptyList())),
            ScanSessionEventResult.Started(ScanScheduleStartResult.Started),
            dispatch(ScanEntryDispatchResult.Admission(ScanScheduleAcquireResult.Waiting)),
        )

        assertEquals(
            LibraryScanStatus.WaitingForProvider,
            controller(PagedRoots.single(root("one"))) { source }.scanGames(),
        )
        assertEquals(1, source.events.filterIsInstance<ScanSessionEvent.Wake>().size)
        assertTrue(source.events.none { it is ScanSessionEvent.Continue })
    }

    @Test fun recoverAndStopReportDurableWorkWithoutDispatchingIt() = runBlocking {
        val generation = UUID.randomUUID()
        val checkpoint = ScanAdmissionCheckpoint("one", generation, 1L, 1L, 0, 0L, "queued", null)
        val source = ScriptedSource(
            ScanSessionEventResult.Recovery(ScanAdmissionSnapshotResult.Available(listOf(checkpoint))),
            ScanSessionEventResult.Stopped(ScanScheduleStopResult.CancelledQueued),
        )
        val controller = controller(PagedRoots.single(root("one"))) { source }

        assertEquals(LibraryScanStatus.RecoveryAvailable, controller.recover())
        assertEquals(LibraryScanStatus.Stopped, controller.stop())
        assertEquals(
            listOf(ScanSessionEvent.Recover, ScanSessionEvent.Stop(generation)),
            source.events,
        )
    }

    private class PagedRoots(private val pages: Map<String?, LibraryScanRootPage>) : LibraryFolderRoots {
        val requests = mutableListOf<String?>()

        override suspend fun readiness(): LibraryFolderReadiness = LibraryFolderReadiness.NoFolders

        override suspend fun register(candidate: LibraryFolderCandidate): LibraryFolderRegistration? = null

        override suspend fun availableScanRoots(afterRootId: String?): LibraryScanRootPage {
            requests += afterRootId
            return requireNotNull(pages[afterRootId])
        }

        companion object {
            fun single(root: LibraryScanRoot): PagedRoots = PagedRoots(
                mapOf(null to LibraryScanRootPage(listOf(root), hasMore = false)),
            )
        }
    }

    private class ScriptedSource(vararg results: ScanSessionEventResult) : LibraryScanEventSource {
        private val results = ArrayDeque(results.toList())
        val events = mutableListOf<ScanSessionEvent>()

        override suspend fun handle(event: ScanSessionEvent): ScanSessionEventResult {
            events += event
            if (results.isEmpty() && event is ScanSessionEvent.Stop) return ScanSessionEventResult.Stopped(ScanScheduleStopResult.Missing)
            return results.removeFirst()
        }
    }

    private companion object {
        fun root(id: String): LibraryScanRoot = LibraryScanRoot(id, 4L, "tree-$id")

        fun candidate(id: String): LibraryFolderCandidate = LibraryFolderCandidate(
            "content://fixture/tree/$id", "personal", "fixture", id,
        )

        fun loadingCursor(): CursorWrapper = object : CursorWrapper(MatrixCursor(SafChildReader.projection())) {
            override fun getExtras(): Bundle = Bundle().apply {
                putBoolean(DocumentsContract.EXTRA_LOADING, true)
            }
        }

        suspend fun count(store: DurableStore, query: String): Long = store.assetTransaction {
            usePrepared(query) { check(it.step()); it.getLong(0) }
        }

        fun dispatch(result: ScanEntryDispatchResult): ScanSessionEventResult.Dispatch =
            ScanSessionEventResult.Dispatch(ScanSessionWakeSource.ForegroundCaller, result)
    }
}
