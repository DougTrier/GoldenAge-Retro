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
import android.os.Bundle
import androidx.room.execSQL
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/**
 * DiagnosticPhase diagnostics for the actual API 30 failure of LibraryScanControllerTest
 * realStorePagesPast128RootsWithoutSkippingOrPublishing (TimeoutCancellationException at 30000 ms; phase and cause
 * unknown). The original route is reproduced exactly: 129 registered folders, the one availability change at the
 * first collecting capture, the real controller scan, 129 queries, 129 complete_staged generations and no content set,
 * within the unchanged 30000 ms deadline. A reference route is the same shape without that change.
 *
 * Baseline 199 (B198-1): progress leaves incrementally through [PhaseObserver] before each operation (open,
 * registration milestones, initial clock, scan, query milestones, availability change, assertions, close, delete), a
 * body failure is emitted before the close is entered, and the terminal line follows only after release returns. A
 * close that never returns leaves its last line as partial with cleanup pending; the store is never read for it and
 * nothing is deleted beneath it. Fixed labels and numbers only, never paths or content. A timeout stays a FAIL; no
 * host, clock or storage cause is claimed.
 */
@RunWith(AndroidJUnit4::class)
class ScanPhaseDiagnosticTest {
    private class Granted : PersistedSafGrants {
        override fun hasPersistedRead(uri: Uri): Boolean = true
        override fun takePersistedRead(uri: Uri, activityResultFlags: Int): Boolean = true
    }

    private fun candidate(id: String) = LibraryFolderCandidate("content://fixture/tree/$id", "personal", "fixture", id)

    private suspend fun count(store: DurableStore, query: String): Long = store.assetTransaction {
        usePrepared(query) { check(it.step()); it.getLong(0) }
    }

    private suspend fun revision(store: DurableStore): Long =
        (store.assetTransaction { LibraryMembershipEpoch.current(this) } as? MembershipClock.Valid)?.revision ?: -1L

    /**
     * The original route's real actions, recording each capture; with [change], one availability revision is bumped at
     * the first collecting capture exactly as the original does.
     */
    private suspend fun actions(store: DurableStore, change: Boolean, observer: PhaseObserver): LibraryScanActions {
        val real = StoreLibraryScanActions.open(store)
        return object : LibraryScanActions by real {
            private var changed = false
            private var captures = 0L
            override suspend fun capture(action: ScanActionSnapshot): ScanActionMembershipResult {
                observer.begin(DiagnosticPhase.CAPTURE, captures)
                val result = real.capture(action)
                observer.end(DiagnosticPhase.CAPTURE, ++captures)
                val phase = (result as? ScanActionMembershipResult.Found)?.action?.phase
                if (change && !changed && phase == "collecting") {
                    changed = true
                    observer.begin(DiagnosticPhase.CHANGE)
                    store.assetTransaction { execSQL(CHANGE) }
                    observer.end(DiagnosticPhase.CHANGE)
                }
                return result
            }
        }
    }

    /** The 129 registrations, with a milestone after every [MARK_EVERY]. */
    private suspend fun register(store: DurableStore, observer: PhaseObserver) {
        val roots = StoreLibraryFolderRoots(store)
        observer.begin(DiagnosticPhase.REGISTER)
        for (index in 1..ROOTS) {
            roots.register(candidate("page-${index.toString().padStart(3, '0')}"))
            if (index % MARK_EVERY == 0) observer.end(DiagnosticPhase.REGISTER_MILESTONE, index.toLong())
        }
        observer.end(DiagnosticPhase.REGISTER, ROOTS.toLong())
    }

    /** The original assertions in order, each operation marked before it starts and after it completes. */
    private suspend fun scan(store: DurableStore, change: Boolean, observer: PhaseObserver) {
        register(store, observer)
        observer.begin(DiagnosticPhase.CLOCK)
        observer.end(DiagnosticPhase.CLOCK, revision(store))
        val queries = AtomicInteger()
        val events = ScanSessionEventCoordinator.open(store, Granted(), SafChildReader { _, _, _ ->
            val query = queries.incrementAndGet()
            if (query == 1 || query % MARK_EVERY == 0 || query == ROOTS) {
                observer.end(DiagnosticPhase.QUERY, query.toLong())
            }
            if (query == 1) runBlocking {
                assertEquals(ROOTS.toLong(), count(store, SEALED))
                assertEquals(if (change) 1L else 0L, count(store, STOPPED))
            }
            MatrixCursor(SafChildReader.projection())
        })
        val controller = LibraryScanController.forTesting(store,
            actionsFactory = { actions(store, change, observer) }) { events }
        observer.begin(DiagnosticPhase.SCAN)
        val status = controller.scanGames()
        observer.end(DiagnosticPhase.SCAN, queries.get().toLong())
        observer.begin(DiagnosticPhase.ASSERT)
        assertEquals(LibraryScanStatus.Staged, status)
        assertEquals(ROOTS, queries.get())
        assertEquals(ROOTS.toLong(),
            count(store, "SELECT COUNT(*) FROM scan_generation WHERE state = 'complete_staged'"))
        assertEquals(0L, count(store, "SELECT COUNT(*) FROM content_set"))
        observer.end(DiagnosticPhase.ASSERT)
        observer.begin(DiagnosticPhase.CLOCK)
        observer.end(DiagnosticPhase.CLOCK, revision(store))
    }

    /** One diagnostic route inside the original deadline; its progress leaves first, then its outcome is rethrown. */
    private fun diagnose(change: Boolean) = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "persistence-test-scan-phase-${UUID.randomUUID()}.db"
        val observer = PhaseObserver(if (change) "availability_change" else "unchanged_membership", { line ->
            InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply {
                putString("stream", "\n$line scope=emulator_debug_diagnostic\n")
            })
        })
        val previous = ScanTrace.totals.toMap()
        ScanTrace.totals.clear()
        try {
            withTimeout(DEADLINE_MILLIS) {
                observedOwnedResource(observer, { DurableStore.open(context, name) }, { it.close() },
                    { deleteTestDatabase(context, name) }) { store -> scan(store, change, observer) }
            }
        } finally {
            // A failed diagnostic sink cannot replace the original failure; incomplete snapshots are unqualified.
            try { runCatching { transactionTrace(change) } } finally {
                ScanTrace.totals.clear()
                ScanTrace.totals.putAll(previous)
            }
        }
    }

    /** Passive existing debug timers after the original timed body and owned cleanup, never another store read. */
    private fun transactionTrace(change: Boolean) {
        val route = if (change) "availability_change" else "unchanged_membership"
        for (label in listOf("statfs", "txn.total", "txn.qualify", "txn.transaction", "txn.initialize", "txn.body")) {
            val row = ScanTrace.totals[label]
            val line = "SCAN_TXN_208 route=$route label=$label calls=${row?.get(0) ?: 0L} " +
                "total_ns=${row?.get(1) ?: 0L} max_ns=${row?.get(2) ?: 0L} scope=emulator_debug_diagnostic"
            InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply {
                putString("stream", "\n$line\n")
            })
        }
    }

    /** P01: the original availability-change route, with ordered phase records on success or failure. */
    @Test fun p01OriginalAvailabilityChangeRouteRecordsOrderedPhasesWithinTheOriginalDeadline() = diagnose(true)

    /** P02: the same shape with unchanged membership, as a reference. */
    @Test fun p02UnchangedMembershipReferenceRecordsOrderedPhasesWithinTheOriginalDeadline() = diagnose(false)

    private companion object {
        /** The original test's own deadline, unchanged. */
        const val DEADLINE_MILLIS = 30_000L
        const val ROOTS = 129
        const val MARK_EVERY = 32
        const val SEALED = "SELECT COUNT(*) FROM scan_action_root r JOIN scan_action a ON a.actionId=r.actionId " +
            "WHERE a.activeSlot=1 AND a.phase='sealed'"
        const val STOPPED = "SELECT COUNT(*) FROM scan_action WHERE phase='stopped'"
        const val CHANGE = "UPDATE library_root SET availabilityRevision=availabilityRevision+1 " +
            "WHERE rootId=(SELECT MIN(rootId) FROM library_root)"
    }
}
