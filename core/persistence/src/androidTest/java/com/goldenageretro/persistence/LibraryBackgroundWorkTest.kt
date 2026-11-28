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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The shared optional-work budget (IMP-07.06; IMPLEMENTATION-BASELINE-277, deferred cases written by baseline 505): at
 * most four charged operations run at once across every store, at most 128 wait and the next is refused at once; a
 * cancelled or failed operation gives its slot back exactly once; nested admission is refused rather than deadlocking;
 * and Cancel, foreground edits and read-only inspection never wait behind it. Each operation is started UNDISPATCHED,
 * so it holds its slot (or waits, or is refused) before the call returns: no sleep decides an order. The budget is
 * process-wide, so every case releases and cancels everything it started.
 */
@RunWith(AndroidJUnit4::class)
class LibraryBackgroundWorkTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    /** One charged operation: [entered] once it holds a slot, [refused] if turned away, [failed] what its own work threw. */
    private class Held {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val refused = CompletableDeferred<Unit>()
        val failed = CompletableDeferred<Throwable>()
        lateinit var job: Job
    }

    /** Starts operations on this thread up to their first suspension; [close] releases and ends every one of them. */
    private class Budget(private val scope: CoroutineScope) {
        private val all = mutableListOf<Held>()
        fun hold(work: suspend () -> Unit = {}): Held = Held().also { held ->
            all += held
            held.job = scope.launch(Dispatchers.Default, CoroutineStart.UNDISPATCHED) {
                try {
                    LibraryBackgroundWork.run { held.entered.complete(Unit); work(); held.release.await() }
                } catch (_: LibraryBackgroundBusyException) {
                    held.refused.complete(Unit)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    held.failed.complete(failure)
                }
            }
        }
        suspend fun close() {
            all.forEach { it.release.complete(Unit) }
            all.forEach { it.job.cancel() }
            all.forEach { it.job.join() }
        }
    }

    private suspend fun budget(block: suspend CoroutineScope.(Budget) -> Unit) = coroutineScope {
        val budget = Budget(this)
        try { block(budget) } finally { withContext(NonCancellable) { budget.close() } }
    }

    /**
     * INV-46, INV-91, INV-118: four operations on two stores fill the four slots; a fifth waits whichever store it is
     * for, and a real capture waits and records nothing, while a selection edit and history inspection still complete;
     * one slot freed on the other store lets the waiting work run to a sealed capture.
     */
    @Test fun fourSlotsAreSharedAcrossTwoStoresAndAFifthWaitsForOne() = runBlocking {
        withBulkLibrary(4) { b ->
            val name = "persistence-test-background-${UUID.randomUUID()}.db"
            val other = DurableStore.open(context, name)
            try {
                val command = b.allMatches()
                val game = b.games().first()
                val elsewhere = b.query.context(UUID.randomUUID())
                budget { work ->
                    val held = listOf(
                        work.hold { b.store.libraryFavorites().jobs() }, work.hold { b.store.librarySelections().read(b.context) },
                        work.hold { other.libraryFavorites().jobs() }, work.hold { other.librarySelections().read(b.context) })
                    assertTrue("four operations on two stores hold the four slots", held.all { it.entered.isCompleted })
                    val fifth = work.hold()
                    assertFalse("a fifth waits", fifth.entered.isCompleted)
                    assertFalse("it is not refused", fifth.refused.isCompleted)
                    val capture = async(Dispatchers.Default) { b.captures.capture(command) }

                    val edit = withTimeout(30_000) {
                        b.selections.edit(LibrarySelectionCommand(UUID.randomUUID(), b.selections.read(elsewhere),
                            LibrarySelectionAction.Select, game.gameId, game.identityLinkRevision))
                    }
                    assertTrue("a foreground edit never waits for a slot: $edit", edit is LibrarySelectionResult.Durable)
                    val history = withTimeout(30_000) { b.captures.history(b.context) }
                    assertTrue("$history", history is LibraryCaptureHistoryRead.Ready)
                    assertTrue("the waiting capture has recorded nothing",
                        (history as LibraryCaptureHistoryRead.Ready).captures.isEmpty())
                    assertFalse("it cannot finish without a slot", capture.isCompleted)

                    held[2].release.complete(Unit)
                    withTimeout(30_000) { fifth.entered.await() }
                    fifth.release.complete(Unit)
                    val result = withTimeout(60_000) { capture.await() }
                    assertTrue("$result", result is LibraryCaptureResult.Recorded && result.snapshot.state == LibraryCaptureState.Ready)
                }
            } finally {
                other.close(); deleteTestDatabase(context, name)
            }
        }
    }

    /**
     * INV-46, INV-90: with four running, 128 wait and the next is refused at once, a capture past the bound answers Busy
     * and records nothing, a cancelled waiter's place is given back, and once all is released the capture runs.
     */
    @Test fun atMost128WaitAndTheNextIsRefusedAtOnce() = runBlocking {
        withBulkLibrary(1) { b ->
            val command = b.allMatches()
            budget { work ->
                val held = (1..4).map { work.hold() }
                val waiting = (1..128).map { work.hold() }
                assertTrue(held.all { it.entered.isCompleted })
                assertTrue("128 wait, none refused", waiting.none { it.entered.isCompleted || it.refused.isCompleted })
                assertTrue("the 129th is refused at once", work.hold().refused.isCompleted)
                assertEquals("a capture past the bound is Busy at once", LibraryCaptureResult.Busy,
                    withTimeout(30_000) { b.captures.capture(command) })
                val history = b.captures.history(b.context) as LibraryCaptureHistoryRead.Ready
                assertTrue("a refused capture records nothing", history.captures.isEmpty())

                waiting[0].job.cancel()
                waiting[0].job.join()
                val late = work.hold()
                assertFalse("a cancelled waiter's place is given back", late.refused.isCompleted)
                assertFalse(late.entered.isCompleted)
                assertTrue("and the bound holds again", work.hold().refused.isCompleted)
            }
            val result = withTimeout(60_000) { b.captures.capture(command) }
            assertTrue("all released, the capture runs: $result",
                result is LibraryCaptureResult.Recorded && result.snapshot.state == LibraryCaptureState.Ready)
        }
    }

    /**
     * INV-46, INV-90: work cancelled while waiting takes no slot, work cancelled or failing while running gives its slot
     * back, and work cancelled as a slot is handed to it gives that slot back too; never twice, so four is still the bound.
     */
    @Test fun cancelledOrFailedWorkGivesItsSlotBackExactlyOnce() = runBlocking {
        budget { work ->
            val held = (1..4).map { work.hold() }
            assertTrue(held.all { it.entered.isCompleted })
            val queued = work.hold()
            assertFalse(queued.entered.isCompleted)
            queued.job.cancel()
            queued.job.join()
            held[0].job.cancel()
            held[0].job.join()
            assertTrue("the cancelled operation's slot is free", work.hold().entered.isCompleted)

            held[1].release.completeExceptionally(IllegalStateException("fixture failure"))
            val failure = withTimeout(10_000) { held[1].failed.await() }
            assertEquals("fixture failure", failure.message)
            held[1].job.join()
            assertTrue("the failed operation's slot is free", work.hold().entered.isCompleted)
            val fifth = work.hold()
            assertFalse("still exactly four: nothing was given back twice", fifth.entered.isCompleted)

            held[2].release.complete(Unit)
            fifth.job.cancel()
            held[2].job.join()
            fifth.job.join()
            val one = work.hold()
            val two = work.hold()
            assertTrue("the slot freed under a cancelled waiter is free", one.entered.isCompleted)
            assertFalse("and only that one", two.entered.isCompleted)
        }
    }

    /** INV-46, INV-90: admission inside charged work is refused at once, not left waiting for a slot its own parent holds. */
    @Test fun nestedAdmissionIsRefusedAtOnceRatherThanDeadlocking() = runBlocking {
        budget { work ->
            repeat(3) { assertTrue(work.hold().entered.isCompleted) }
            val nested = CompletableDeferred<Throwable?>()
            val outer = work.hold {
                nested.complete(try { LibraryBackgroundWork.run { }; null } catch (refused: IllegalStateException) { refused })
            }
            assertTrue(outer.entered.isCompleted)
            val refused = withTimeout(10_000) { nested.await() }
            assertTrue("refused as nested, not as busy: $refused",
                refused is IllegalStateException && refused !is LibraryBackgroundBusyException)
        }
    }

    /** INV-46, INV-90, INV-118: a Favorite run started inside charged work is refused at its first batch: Unknown, nothing applied. */
    @Test fun aFavoriteRunInsideChargedWorkIsRefusedAndAppliesNothing() = runBlocking {
        withBulkLibrary(4) { b ->
            val job = b.start(b.sealed(b.allMatches()))
            val resume = LibraryFavoriteCommand(UUID.randomUUID(), job, LibraryFavoriteAction.Resume)
            val result = withTimeout(60_000) { LibraryBackgroundWork.run { b.favorites.execute(resume) } }
            assertEquals(LibraryFavoriteResult.Unknown(resume.operationId), result)
            assertEquals(0L, b.favoriteCount())
            assertEquals(0L, b.inspect(job.jobId).counts.processed)
        }
    }

    /**
     * INV-46, INV-91, INV-118: with every slot busy, an admitted Resume waits for its first batch while Cancel takes its
     * own lane and revokes it; once slots free, the revoked run applies nothing and the job stays Cancelled.
     */
    @Test fun cancelTakesItsOwnLaneWhileEverySlotIsBusyAndTheRevokedRunAppliesNothing() = runBlocking {
        withBulkLibrary(5) { b ->
            val job = b.start(b.sealed(b.allMatches()))
            budget { work ->
                val held = (1..4).map { work.hold() }
                assertTrue(held.all { it.entered.isCompleted })
                val admitted = CompletableDeferred<LibraryFavoriteSnapshot>()
                val resume = LibraryFavoriteCommand(UUID.randomUUID(), job, LibraryFavoriteAction.Resume)
                val running = async(Dispatchers.IO) { b.favorites.execute(resume) { admitted.complete(it) } }
                val granted = withTimeout(30_000) { admitted.await() }
                assertEquals(resume.operationId, granted.executionId)
                val cancel = withTimeout(30_000) {
                    b.favorites.execute(LibraryFavoriteCommand(UUID.randomUUID(), granted, LibraryFavoriteAction.Cancel))
                }
                assertTrue("Cancel never waits for a slot: $cancel", cancel is LibraryFavoriteResult.Recorded)
                val cancelled = (cancel as LibraryFavoriteResult.Recorded).snapshot
                assertEquals(LibraryFavoriteState.Cancelled, cancelled.state)
                assertNull(cancelled.executionId)
                held.forEach { it.release.complete(Unit) }
                assertEquals("the revoked run applies nothing", LibraryFavoriteResult.Changed, withTimeout(60_000) { running.await() })
            }
            assertEquals(0L, b.favoriteCount())
            val now = b.inspect(job.jobId)
            assertEquals(LibraryFavoriteState.Cancelled, now.state)
            assertEquals(0L, now.counts.processed)
        }
    }
}
