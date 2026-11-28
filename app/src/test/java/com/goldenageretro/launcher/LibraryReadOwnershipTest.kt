/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeout
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Library's read ownership, through the production [ownedRead] itself (baseline 191 C1; INV-03/80/88/89/90/91/92),
 * deterministically on one event loop. The read is the ticket-authorised seam: an old read is held as real blocking
 * IO is (not cancellable while it runs, as the store's query is), then completes after its owner was cancelled and a
 * newer read already published. A superseded read publishes nothing, fails nothing and settles nothing over the live
 * one; a read whose session was replaced publishes nothing into the live view; the live read's own genuine failure is
 * still a failure; and a cancellation is rethrown, never a failure.
 */
class LibraryReadOwnershipTest {
    private val log = mutableListOf<String>()

    private suspend fun read(name: String, owns: () -> Boolean = { true }, body: suspend () -> String) =
        ownedRead(owns, body, { log += "$name published $it" }, { log += "$name failed" }, { log += "$name settled" })

    /** An old read held as blocking IO is, the newer read's whole life, then the old one completing [late]ly. */
    private fun superseded(late: (CompletableDeferred<String>) -> Unit) = runBlocking {
        val held = CompletableDeferred<String>()
        val old = launch(start = CoroutineStart.UNDISPATCHED) {
            read("old") { withContext(NonCancellable) { held.await() } }
        }
        assertTrue("prerequisite: the old read is still waiting on its IO", old.isActive && log.isEmpty())
        old.cancel()
        launch { read("new") { "page" } }.join()
        late(held)
        old.join()
    }

    // 01
    @Test fun aSupersededReadsLateResultNeverPublishesOrSettlesOverTheLiveRead() {
        superseded { it.complete("old page") }
        assertEquals("a superseded read never publishes or settles over the live read",
            listOf("new published page", "new settled"), log)
    }

    // 02
    @Test fun aSupersededReadsLateFailureNeverFailsOrSettlesTheLiveRead() {
        superseded { it.completeExceptionally(IllegalStateException("the old store read failed late")) }
        assertEquals("a superseded read's late failure never fails or settles the live read",
            listOf("new published page", "new settled"), log)
    }

    // 03
    @Test fun aReadFromAReplacedSessionNeverPublishesIntoTheLiveView() {
        runBlocking { read("stale", owns = { false }) { "old session page" } }
        assertEquals("a read from a replaced session never publishes into the live view", emptyList<String>(), log)
    }

    // 04
    @Test fun theLiveReadsGenuineFailureIsStillAFailure() {
        runBlocking { read("live") { throw IllegalStateException("the store could not be read") } }
        assertEquals("the live read's genuine failure is still a failure, then settled",
            listOf("live failed", "live settled"), log)
    }

    // 05
    @Test fun aCancellationIsRethrownNeverAFailure() {
        val cancelled = runBlocking {
            val held = CompletableDeferred<String>()
            val job = launch(start = CoroutineStart.UNDISPATCHED) { read("cancelled") { held.await() } }
            job.cancel()
            job.join()
            job.isCancelled
        }
        assertTrue("prerequisite: the read's job ended cancelled", cancelled)
        assertEquals("a cancellation is rethrown, never a failure, and settles nothing", emptyList<String>(), log)
    }

    // 06 (191 C2: the restart gap, through the production restartRead and ownedRead)
    @Test fun anOldPageReadEndingWhileTheNewSessionOpensNeverReachesTheView() {
        val holder = mutableStateOf<String?>("old session")
        var retiredBeforeOpen = false
        runBlocking {
            val oldPage = CompletableDeferred<String>()
            val opening = CompletableDeferred<String>()
            // The page read, as LibraryBrowser's page effect runs it: it owns the view only while its session is held.
            val page = launch(start = CoroutineStart.UNDISPATCHED) {
                read("old page", owns = { holder.value == "old session" }) {
                    withContext(NonCancellable) { oldPage.await() }
                }
            }
            val restart = launch(start = CoroutineStart.UNDISPATCHED) {
                restartRead(holder, { log += "closed $it" }, { opening.await() }, { "first page of $it" },
                    { log += "new published $it" }, { log += "new failed" }, { log += "new settled" })
            }
            try {
                assertTrue("prerequisite: the new session is still opening", restart.isActive)
                retiredBeforeOpen = holder.value == null
                oldPage.complete("old games")
                page.join()
                opening.complete("new session")
                restart.join()
            } finally {
                oldPage.complete("old games")
                opening.complete("new session")
            }
        }
        assertTrue("an old page read ending while the new session opens never reaches the view: the old session " +
            "was retired before open suspended", retiredBeforeOpen)
        assertEquals("an old page read ending while the new session opens never reaches the view",
            listOf("closed old session", "new published first page of new session", "new settled"), log)
    }

    // 07
    @Test fun aGenuineOpenFailureAfterRetirementStillFails() {
        val holder = mutableStateOf<String?>("old session")
        runBlocking {
            restartRead<String, String>(holder, { log += "closed $it" },
                { throw IllegalStateException("the store could not be opened") }, { "unused" },
                { log += "new published $it" }, { log += "new failed" }, { log += "new settled" })
        }
        assertEquals("a genuine open failure after retirement still fails, then settles",
            listOf("closed old session", "new failed", "new settled"), log)
        assertEquals("and no session is held", null, holder.value)
    }

    private fun pagingChange(initial: Triple<Int, UUID?, Boolean>, updated: Triple<Int, UUID?, Boolean>) = runBlocking {
        val position = mutableStateOf(initial.first)
        val continuation = mutableStateOf(initial.second)
        val loading = mutableStateOf(initial.third)
        val observed = Channel<Triple<Int, UUID?, Boolean>>(Channel.UNLIMITED)
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            libraryPagingSignals({ position.value }, { continuation.value }, { loading.value })
                .collect { observed.send(it) }
        }
        try {
            assertEquals("the collector has observed its initial state", initial,
                withTimeout(2_000) { observed.receive() })
            Snapshot.withMutableSnapshot {
                position.value = updated.first
                continuation.value = updated.second
                loading.value = updated.third
            }
            assertEquals("paging is rechecked without requiring another scroll", updated,
                withTimeout(2_000) { observed.receive() })
        } finally { job.cancelAndJoin(); observed.close() }
    }

    @Test fun aStationaryBoundaryRechecksWhenItsFirstContinuationArrives() {
        pagingChange(Triple(47, null, false), Triple(47, UUID(0L, 1L), false))
    }

    @Test fun aStationaryBoundaryRechecksWhenLoadingFinishes() {
        val token = UUID(0L, 1L)
        pagingChange(Triple(47, token, true), Triple(47, token, false))
    }

    @Test fun anOrdinaryScrollStillRechecksThePageBoundary() {
        val token = UUID(0L, 1L)
        pagingChange(Triple(1, token, false), Triple(47, token, false))
    }

}
