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
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

// T-case coverage (baseline 649): IA-15.
/**
 * Durable bulk Favorites over a sealed capture (IMP-07.06; IMPLEMENTATION-BASELINE-266's executor and controls,
 * baseline 274's retirement; deferred cases written by baseline 505): Start reserves Undo and adds nothing; only an
 * explicit Resume runs; outcomes are counted honestly; Cancel stops the remainder without undoing what applied and a
 * later Resume runs only what is left; Undo reverts only this job's own additions; only an explicit Retire forgets a
 * finished job, never its Favorites. Real scanned library games; the store's own TransactionProbe gates the one
 * interleaving, restored in finally; no sleep decides an order.
 */
@RunWith(AndroidJUnit4::class)
class LibraryBulkFavoritesTest {
    @After fun restoreProbe() { TransactionProbe.onStep = { _, _ -> } }

    private fun counts(processed: Long, added: Long, already: Long = 0, missing: Long = 0, conflict: Long = 0,
        undoProcessed: Long = 0, undone: Long = 0, undoMissing: Long = 0, undoConflict: Long = 0) =
        LibraryFavoriteCounts(processed, added, already, missing, conflict, undoProcessed, undone, undoMissing, undoConflict)

    /** INV-89, INV-90, INV-118: Start reserves Undo and writes no Favorite, a repeat is the same job, and only an explicit Resume adds, durably and counted. */
    @Test fun startAddsNothingUntilAnExplicitResumeAndTheOutcomeIsDurable() = runBlocking {
        withBulkLibrary(11) { b ->
            val games = b.games()
            val ids = games.map { it.gameId }
            val prior = games[0]
            b.userFavorite(prior, true)
            val capture = b.sealed(b.allMatches())
            val start = LibraryFavoriteStart(UUID.randomUUID(), capture.generation, capture.epoch, capture)
            assertEquals("never sent, nothing recorded", LibraryFavoriteResult.NotRecorded, b.favorites.resolve(start))
            val started = b.favorites.start(start)
            assertTrue("$started", started is LibraryFavoriteResult.Recorded)
            val paused = (started as LibraryFavoriteResult.Recorded).snapshot
            assertEquals(LibraryFavoriteState.Paused, paused.state)
            assertEquals(counts(0, 0), paused.counts)
            assertEquals(12L, paused.expectedCount)
            assertNull("Start grants no execution", paused.executionId)
            assertTrue("Undo is reserved before any addition", paused.undoAvailable)
            assertEquals(start.operationId, paused.undoOwnerId)
            assertTrue(paused.inspectionOnly)
            assertEquals("Start writes no Favorite", 1, b.favorited(ids))
            assertEquals("an exact repeat is the same job", started, b.favorites.start(start))
            assertEquals(started, b.favorites.resolve(start))
            assertEquals(LibraryFavoriteJobsRead.Ready(listOf(paused), null), b.favorites.jobs())
            assertEquals("inspection never runs it", paused, b.inspect(paused.jobId))
            assertEquals(1, b.favorited(ids))

            val done = b.run(paused, LibraryFavoriteAction.Resume)
            assertEquals(LibraryFavoriteState.Complete, done.state)
            assertNull(done.executionId)
            assertEquals("added and already-favourite are counted apart", counts(12, 11, already = 1), done.counts)
            assertEquals(12, b.favorited(ids))
            assertEquals("a fresh owner reads the same durable outcome", done, b.inspect(paused.jobId))
        }
    }

    /**
     * INV-90, INV-91, INV-118: a selected game relinked since it was picked is reported Missing and never substituted, a
     * game favourited meanwhile is AlreadyFavorite, and one the user turned on and off again is a Conflict that keeps the
     * user's later choice; the job completes with every outcome counted.
     */
    @Test fun changesAfterSelectionAreCountedHonestlyAndNeverOverwritten() = runBlocking {
        withBulkLibrary(5) { b ->
            val games = b.games()
            val (a, e, c, d, r) = games.take(5)
            val draft = b.select(listOf(a, e, c, d, r))
            assertEquals(5L, draft.selectedCount)
            // The stored pick of r names an older link of the same game, as if the game were relinked after it was picked.
            b.store.assetTransaction {
                usePrepared("UPDATE library_selection_target SET identityLinkRevision=identityLinkRevision+1 WHERE contextId=? AND gameId=?") {
                    it.bindText(1, b.context.id.toString()); it.bindText(2, r.gameId.toString()); it.step()
                }
            }
            val shown = b.selections.page(draft).games.associateBy { it.gameId }
            assertEquals("a relinked pick stays selected and says so", LibrarySelectionIdentity.Relinked, shown.getValue(r.gameId).identity)
            assertEquals(5, shown.size)

            val capture = b.sealed(b.selected())
            val targets = b.targets(capture).associateBy { it.gameId }
            assertEquals(5, targets.size)
            assertFalse("the relinked pick is ineligible, not replaced", targets.getValue(r.gameId).eligibleAtCapture)
            val job = b.start(capture)
            b.userFavorite(d, true)
            b.userFavorite(c, true)
            b.userFavorite(c, false)

            val done = b.run(job, LibraryFavoriteAction.Resume)
            assertEquals(LibraryFavoriteState.Complete, done.state)
            assertEquals(counts(5, 2, already = 1, missing = 1, conflict = 1), done.counts)
            assertEquals(true, b.state(a.gameId).favorite)
            assertEquals(true, b.state(e.gameId).favorite)
            assertEquals("the user's later choice stands", false, b.state(c.gameId).favorite)
            assertEquals(true, b.state(d.gameId).favorite)
            assertFalse("the relinked game is never written", b.state(r.gameId).favorite == true)
        }
    }

    /**
     * INV-90, INV-91, INV-118: a run that stops after one admitted batch (its caller gone at the next batch's final
     * pre-BEGIN check) keeps exactly what applied; restoring it runs nothing; Cancel stops the remainder without undoing
     * any of it; a Resume from before the Cancel is refused; and a new explicit Resume runs only what is left.
     */
    @Test fun cancelStopsTheRemainderWithoutUndoingWhatAppliedAndResumeRunsOnlyTheRest() = runBlocking {
        withBulkLibrary(260) { b ->
            val total = 261L
            val job = b.start(b.sealed(b.allMatches()))
            assertEquals(total, job.expectedCount)
            val resume = LibraryFavoriteCommand(UUID.randomUUID(), job, LibraryFavoriteAction.Resume)
            val armed = AtomicBoolean(false)
            val begins = AtomicInteger()
            val stopped = AtomicBoolean(false)
            coroutineScope {
                val first = launch(Dispatchers.IO, CoroutineStart.LAZY) {
                    b.favorites.execute(resume) { armed.set(true) }
                }
                // Batches hold at most 200 targets, so 261 need a second; that batch's caller is gone before BEGIN.
                TransactionProbe.onStep = { step, _ ->
                    if (step == TransactionStep.BeforeBegin && armed.get() && begins.incrementAndGet() == 2) {
                        stopped.set(true); first.cancel()
                    }
                }
                try { first.start(); first.join() } finally { TransactionProbe.onStep = { _, _ -> } }
            }
            assertTrue("the run reached its second batch", stopped.get())

            val paused = b.inspect(job.jobId)
            val applied = paused.counts.processed
            assertTrue("one batch applied, not all: $paused", applied in 1 until total)
            assertEquals(LibraryFavoriteState.Paused, paused.state)
            assertEquals(counts(applied, applied), paused.counts)
            assertEquals("exactly what applied is Favorite", applied, b.favoriteCount())
            assertEquals("a restored record is inspection only", paused, b.inspect(job.jobId))
            assertEquals(applied, b.favoriteCount())

            val cancelled = b.run(paused, LibraryFavoriteAction.Cancel)
            assertEquals(LibraryFavoriteState.Cancelled, cancelled.state)
            assertNull(cancelled.executionId)
            assertEquals("Cancel undoes nothing", paused.counts, cancelled.counts)
            assertEquals(applied, b.favoriteCount())
            assertEquals("a Resume from before the Cancel is refused", LibraryFavoriteResult.Changed,
                b.favorites.execute(LibraryFavoriteCommand(UUID.randomUUID(), paused, LibraryFavoriteAction.Resume)))
            assertEquals(applied, b.favoriteCount())

            val done = b.run(cancelled, LibraryFavoriteAction.Resume)
            assertEquals(LibraryFavoriteState.Complete, done.state)
            assertEquals("only the remainder ran; nothing applied twice", counts(total, total), done.counts)
            assertEquals(total, b.favoriteCount())
        }
    }

    /**
     * INV-91, INV-95, INV-118: Undo reverts only this job's own additions: a prior Favorite stays, a game the user turned
     * off stays off and one the user removed and added again stays on, both counted as Undo conflicts; a stale second Undo
     * is refused, and the conflicted job's protected recovery cannot be retired.
     */
    @Test fun undoRevertsOnlyItsOwnAdditionsAndKeepsPriorFavoritesAndLaterChanges() = runBlocking {
        withBulkLibrary(11) { b ->
            val games = b.games()
            val ids = games.map { it.gameId }
            val (prior, off, again) = games.take(3)
            b.userFavorite(prior, true)
            val job = b.start(b.sealed(b.allMatches()))
            val done = b.run(job, LibraryFavoriteAction.Resume)
            assertEquals(counts(12, 11, already = 1), done.counts)
            b.userFavorite(off, false)
            b.userFavorite(again, false)
            b.userFavorite(again, true)

            val shown = b.inspect(job.jobId)
            val undone = b.run(shown, LibraryFavoriteAction.Undo)
            assertEquals(LibraryFavoriteState.UndoConflict, undone.state)
            assertEquals(counts(12, 11, already = 1, undoProcessed = 11, undone = 9, undoConflict = 2), undone.counts)
            assertEquals("a prior Favorite is never undone", true, b.state(prior.gameId).favorite)
            assertFalse("the user's Off stays off", b.state(off.gameId).favorite == true)
            assertEquals("the user's re-add stays", true, b.state(again.gameId).favorite)
            assertEquals("the job's own nine additions are reverted; only the re-add is on", 1,
                b.favorited(ids - setOf(prior.gameId)))

            assertEquals("a stale second Undo is refused", LibraryFavoriteResult.Changed,
                b.favorites.execute(LibraryFavoriteCommand(UUID.randomUUID(), shown, LibraryFavoriteAction.Undo)))
            assertEquals("protected recovery is never retired", LibraryFavoriteResult.RecoveryProtected,
                b.favorites.execute(LibraryFavoriteCommand(UUID.randomUUID(), b.inspect(job.jobId), LibraryFavoriteAction.Retire)))
            assertEquals(undone, b.inspect(job.jobId))
            assertEquals("the prior Favorite and the user's re-add", 2, b.favorited(ids))
        }
    }

    /**
     * INV-90, INV-95, INV-118: a clean Undo restores every original and consumes its reservation; a paused job cannot be
     * retired; an explicit Retire forgets only the finished job's history, answers its repeat from its record, keeps every
     * Favorite, and the original Start can never recreate it.
     */
    @Test fun aCleanUndoRestoresTheOriginalsAndOnlyAnExplicitRetireForgetsTheJob() = runBlocking {
        withBulkLibrary(11) { b ->
            val games = b.games()
            val ids = games.map { it.gameId }
            val prior = games[0]
            b.userFavorite(prior, true)
            val capture = b.sealed(b.allMatches())
            val start = LibraryFavoriteStart(UUID.randomUUID(), capture.generation, capture.epoch, capture)
            val paused = (b.favorites.start(start) as LibraryFavoriteResult.Recorded).snapshot
            assertEquals("a paused job is cancelled before it can be retired", LibraryFavoriteResult.Changed,
                b.favorites.execute(LibraryFavoriteCommand(UUID.randomUUID(), paused, LibraryFavoriteAction.Retire)))

            val done = b.run(paused, LibraryFavoriteAction.Resume)
            assertEquals(12, b.favorited(ids))
            val undone = b.run(done, LibraryFavoriteAction.Undo)
            assertEquals(LibraryFavoriteState.Undone, undone.state)
            assertEquals(counts(12, 11, already = 1, undoProcessed = 11, undone = 11), undone.counts)
            assertFalse("a completed Undo consumes its reservation", undone.undoAvailable)
            assertEquals("only the prior Favorite remains", 1, b.favorited(ids))
            assertEquals(true, b.state(prior.gameId).favorite)
            assertEquals("Undo is not offered twice", LibraryFavoriteResult.UndoUnavailable,
                b.favorites.execute(LibraryFavoriteCommand(UUID.randomUUID(), undone, LibraryFavoriteAction.Undo)))

            val retire = LibraryFavoriteCommand(UUID.randomUUID(), undone, LibraryFavoriteAction.Retire)
            assertEquals(LibraryFavoriteResult.NotRecorded, b.favorites.resolve(retire))
            val retired = LibraryFavoriteResult.Retired(paused.jobId)
            assertEquals(retired, b.favorites.execute(retire))
            assertEquals("an exact repeat answers from its record", retired, b.favorites.execute(retire))
            assertEquals(retired, b.favorites.resolve(retire))
            assertEquals(retired, b.favorites.inspect(paused.jobId))
            assertEquals("the original Start never recreates it", retired, b.favorites.start(start))
            assertEquals(LibraryFavoriteJobsRead.Ready(emptyList(), null), b.favorites.jobs())
            assertEquals("forgetting history changes no Favorite", 1, b.favorited(ids))
            assertEquals(true, b.state(prior.gameId).favorite)
        }
    }
}
