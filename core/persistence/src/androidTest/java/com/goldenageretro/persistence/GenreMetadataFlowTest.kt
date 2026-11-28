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
import com.goldenageretro.persistence.GenreProvenance.Provenance
import com.goldenageretro.persistence.GenreProvenance.Resolution
import com.goldenageretro.persistence.GenreProvenance.SourceAuthorization
import com.goldenageretro.persistence.GenreProvenance.UserGenres
import com.goldenageretro.persistence.GenreSearchCoverage.Coverage
import com.goldenageretro.persistence.ScreenScraperGenreAdmission.Admission
import com.goldenageretro.persistence.ScreenScraperGenreAdmission.Stamp
import com.goldenageretro.persistence.ScreenScraperGenreMap.Observation
import com.goldenageretro.persistence.UserGenreProjection.Unavailable
import com.goldenageretro.persistence.UserGenreStatus.Failed
import com.goldenageretro.persistence.UserGenreStatus.Kept
import com.goldenageretro.persistence.UserGenreStatus.Pending
import kotlinx.coroutines.CancellationException
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The user's genre choice end to end on a device (baseline 132; INV-89–96/166/181/267/332): an edit is shown pending
 * through the baseline 131 projection, written through baseline 124's one writer, acknowledged only by its actual
 * reply or exact retained receipt, read back after reopening, and found by baseline 125's search and the shared
 * matcher. Pending and failed intent stays apart from what is stored and searched. Explicit fixture orchestration of
 * existing APIs only — not an installed editor or queue. Uniquely named disposable synthetic libraries only.
 */
@RunWith(AndroidJUnit4::class)
class GenreMetadataFlowTest {
    @After fun resetProbe() = flowResetProbe()

    private val racingGames = "racing games"

    // Values: pending, durable and searched.

    @Test fun anAbsentChoiceOpensWithStoreAndSearchAgreeingThereAreNoGenres() = withFlowLibrary {
        val game = games[0]
        val state = flowOpen(store, game)
        assertEquals(listOf(null, null, Kept), flowView(state))
        assertEquals(0L, state.durableRevision)
        assertEquals(UserGenreRead.Absent, genres.read(game.id))
        assertEquals(FLOW_NO_ROWS, flowRows(store, game.id))
        val read = flowReady(store)
        assertEquals(emptySet<String>(), flowGenresOf(read, game))
        assertEquals(emptyList<String>(), flowMatches(read, racingGames))
    }

    @Test fun anEditIsPendingBeforeAnyWriteAndSearchStaysAsItWas() = withFlowLibrary {
        val game = games[0]
        val revision = flowMeta(store).revision
        val pending = flowPending(flowOpen(store, game), flowRequest(store, game, FLOW_OP1, 0, listOf("racing")))
        assertEquals(listOf(listOf("racing"), null, Pending(FLOW_OP1)), flowView(pending))
        assertEquals("pending is not saved", UserGenreRead.Absent, genres.read(game.id))
        assertEquals(FLOW_NO_ROWS, flowRows(store, game.id))
        assertEquals(revision, flowMeta(store).revision)
        assertEquals(emptyList<String>(), flowMatches(flowReady(store), racingGames))
    }

    @Test fun anActualCommitAndItsExactReplyKeepTheChoiceAndSearchFindsIt() = withFlowLibrary {
        val game = games[0]
        val request = flowRequest(store, game, FLOW_OP1, 0, listOf("racing"))
        val pending = flowPending(flowOpen(store, game), request)
        val durable = flowDurable(store, request)
        assertEquals(flowChoice(listOf("racing"), durable.revision, game.link), genres.read(game.id))
        assertEquals(durable, genres.receipt(request))
        val kept = pending.complete(request, durable)
        assertEquals(listOf(listOf("racing"), flowChoice(listOf("racing"), durable.revision, game.link), Kept),
            flowView(kept))
        assertEquals(listOf("${game.id}"), flowMatches(flowReady(store), racingGames))
    }

    @Test fun severalGenresAreKeptSortedAndSurviveReopening() = withFlowLibrary {
        val game = games[0]
        val request = flowRequest(store, game, FLOW_OP1, 0, listOf("shooter", "action", "puzzle"))
        val pending = flowPending(flowOpen(store, game), request)
        assertEquals(listOf("action", "puzzle", "shooter"), pending.desired)
        val kept = pending.complete(request, flowDurable(store, request))
        val expected = flowChoice(listOf("action", "puzzle", "shooter"), kept.durableRevision, game.link)
        assertEquals(listOf(listOf("action", "puzzle", "shooter"), expected, Kept), flowView(kept))
        flowReopen(this) { reopened ->
            assertEquals(expected, UserGameGenres.forTesting(reopened).read(game.id))
            assertEquals(flowView(kept), flowView(flowOpen(reopened, game)))
            assertEquals(listOf("${game.id}"), flowMatches(flowReady(reopened), "puzzle games"))
        }
    }

    @Test fun anExplicitEmptyChoiceIsStoredPresentAndShownEmpty() = withFlowLibrary {
        val game = games[0]
        val request = flowRequest(store, game, FLOW_OP1, 0, emptyList())
        val kept = flowPending(flowOpen(store, game), request).complete(request, flowDurable(store, request))
        assertEquals(listOf(emptyList<String>(), flowChoice(emptyList(), kept.durableRevision, game.link), Kept),
            flowView(kept))
        val rows = flowRows(store, game.id)
        assertEquals("present", 1L, flowShaped<List<*>>(rows[0])[0])
        assertEquals(emptyList<String>(), rows[1])
        val read = flowReady(store)
        assertEquals(emptySet<String>(), flowGenresOf(read, game))
        assertEquals(emptyList<String>(), flowMatches(read, racingGames))
    }

    @Test fun aResetKeepsAPositiveTombstoneThroughReopening() = withFlowLibrary {
        val game = games[0]
        val first = flowKeep(store, flowOpen(store, game), flowRequest(store, game, FLOW_OP1, 0, listOf("racing")))
        val reset = flowRequest(store, game, FLOW_OP2, first.durableRevision, null)
        val kept = flowKeep(store, first, reset)
        assertTrue(kept.durableRevision > first.durableRevision)
        val tombstone = flowChoice(null, kept.durableRevision, game.link)
        assertEquals(listOf(null, tombstone, Kept), flowView(kept))
        assertEquals("absent from presence", 0L, flowShaped<List<*>>(flowRows(store, game.id)[0])[0])
        flowReopen(this) { reopened ->
            assertEquals(tombstone, UserGameGenres.forTesting(reopened).read(game.id))
            assertEquals(listOf(null, tombstone, Kept), flowView(flowOpen(reopened, game)))
        }
    }

    @Test fun emptyThenResetDifferInDigestAndRows() = withFlowLibrary {
        val game = games[0]
        val empty = flowRequest(store, game, FLOW_OP1, 0, emptyList())
        assertNotEquals(flowDigest(empty), flowDigest(empty.copy(genreIds = null)))
        val first = flowKeep(store, flowOpen(store, game), empty)
        val emptyRows = flowRows(store, game.id)
        val reset = flowKeep(store, first, flowRequest(store, game, FLOW_OP2, first.durableRevision, null))
        assertNotEquals(emptyRows, flowRows(store, game.id))
        assertEquals(emptyList<String>(), first.desired)
        assertNull(reset.desired)
        assertEquals(flowChoice(null, reset.durableRevision, game.link), genres.read(game.id))
    }

    @Test fun resetThenEmptyDiffer() = withFlowLibrary {
        val game = games[0]
        val first = flowKeep(store, flowOpen(store, game), flowRequest(store, game, FLOW_OP1, 0, null))
        assertEquals(flowChoice(null, first.durableRevision, game.link), genres.read(game.id))
        val empty = flowKeep(store, first, flowRequest(store, game, FLOW_OP2, first.durableRevision, emptyList()))
        assertEquals(flowChoice(emptyList(), empty.durableRevision, game.link), genres.read(game.id))
        assertNotEquals(flowView(first), flowView(empty))
        assertEquals(1L, flowShaped<List<*>>(flowRows(store, game.id)[0])[0])
    }

    @Test fun changingTheCallersListAfterPendingChangesNothing() = withFlowLibrary {
        val game = games[0]
        val ids = mutableListOf("racing", "puzzle")
        val request = flowRequest(store, game, FLOW_OP1, 0, ids)
        val pending = flowPending(flowOpen(store, game), request)
        ids.clear()
        ids += "music"
        assertEquals(listOf("puzzle", "racing"), pending.desired)
        val frozen = request.copy(genreIds = pending.desired)
        val durable = flowDurable(store, frozen)
        assertSame("the changed list is another command", pending, pending.complete(request, durable))
        val kept = pending.complete(frozen, durable)
        assertEquals(Kept, kept.status)
        assertEquals(flowChoice(listOf("puzzle", "racing"), durable.revision, game.link), genres.read(game.id))
    }

    @Test fun shownListsCannotBeChangedAndChangingAReadListReachesNothing() = withFlowLibrary {
        val game = games[0]
        flowKeep(store, flowOpen(store, game), flowRequest(store, game, FLOW_OP1, 0, listOf("racing", "action")))
        val state = flowOpen(store, game)
        for (change in listOf<() -> Unit>({ (state.desired as MutableList<String>).add("music") },
            { (state.durable?.genreIds as MutableList<String>).clear() })) {
            assertTrue(runCatching(change).exceptionOrNull() is UnsupportedOperationException)
        }
        val read = flowShaped<UserGenreRead.Choice>(genres.read(game.id))
        assertTrue("the stored read is an immutable snapshot", runCatching {
            (read.genreIds as MutableList<String>).add("music")
        }.exceptionOrNull() is UnsupportedOperationException)
        assertEquals(listOf("action", "racing"), state.desired)
        assertEquals(listOf("action", "racing"), flowShaped<UserGenreRead.Choice>(genres.read(game.id)).genreIds)
    }

    @Test fun replayingTheSameOperationWritesNothingNew() = withFlowLibrary {
        val game = games[0]
        val request = flowRequest(store, game, FLOW_OP1, 0, listOf("racing"))
        val pending = flowPending(flowOpen(store, game), request)
        val durable = flowDurable(store, request)
        val kept = pending.complete(request, durable)
        val meta = flowMeta(store)
        val rows = flowRows(store, game.id)
        val replay = flowDurable(store, request)
        assertEquals(durable, replay)
        assertEquals("no new revision or receipt", meta, flowMeta(store))
        assertEquals(rows, flowRows(store, game.id))
        assertSame(kept, kept.complete(request, replay))
    }

    @Test fun aNewOperationWithTheSameValueAdvancesItsOwnReceipt() = withFlowLibrary {
        val game = games[0]
        val first = flowRequest(store, game, FLOW_OP1, 0, listOf("racing"))
        val kept = flowKeep(store, flowOpen(store, game), first)
        val again = flowRequest(store, game, FLOW_OP2, kept.durableRevision, listOf("racing"))
        val pending = flowPending(kept, again)
        val sameValue = flowShaped<UserGenreProjection.Ready>(pending.observe(genres.read(game.id))).state
        assertEquals("an equal stored value is not an acknowledgment", Pending(FLOW_OP2), sameValue.status)
        val durable = flowDurable(store, again)
        assertTrue(durable.revision > kept.durableRevision)
        assertEquals(listOf(listOf("racing"), flowChoice(listOf("racing"), durable.revision, game.link), Kept),
            flowView(sameValue.complete(again, durable)))
        assertEquals(durable, genres.receipt(again))
        assertEquals(UserGenreWrite.Durable(kept.durableRevision), genres.receipt(first))
    }

    // Replies bound to the exact current command.

    @Test fun aReplacedCommandsActualCommitLeavesTheNewerIntentPending() = withFlowLibrary {
        val game = games[0]
        val older = flowRequest(store, game, FLOW_OP1, 0, listOf("action"))
        val newer = flowRequest(store, game, FLOW_OP2, 0, listOf("puzzle"))
        val pending = flowPending(flowPending(flowOpen(store, game), older), newer)
        val committed = flowDurable(store, older)
        assertSame(pending, pending.complete(older, committed))
        assertEquals(listOf(listOf("puzzle"), null, Pending(FLOW_OP2)), flowView(pending))
    }

    @Test fun aReplacedCommandsActualFailureIsIgnored() = withFlowLibrary {
        val game = games[0]
        val older = flowRequest(store, game, FLOW_OP1, 0, listOf("action"))
        val pending = flowPending(flowPending(flowOpen(store, game), older),
            flowRequest(store, game, FLOW_OP2, 0, listOf("puzzle")))
        val refused = genres.set(older.copy(generation = FLOW_OTHER_GENERATION))
        assertEquals(UserGenreWrite.WrongGeneration, refused)
        assertSame(pending, pending.complete(older, refused))
        assertSame(pending, pending.complete(older, null))
        assertEquals(UserGenreRead.Absent, genres.read(game.id))
    }

    @Test fun anOlderActualCommitIsSearchedWhileTheNewerEditStaysPending() = withFlowLibrary {
        val game = games[0]
        val older = flowRequest(store, game, FLOW_OP1, 0, listOf("action"))
        val pending = flowPending(flowPending(flowOpen(store, game), older),
            flowRequest(store, game, FLOW_OP2, 0, listOf("puzzle")))
        val committed = flowDurable(store, older)
        val read = flowReady(store)
        assertEquals(listOf("${game.id}"), flowMatches(read, "action games"))
        assertEquals(emptyList<String>(), flowMatches(read, "puzzle games"))
        val observed = flowShaped<UserGenreProjection.Ready>(pending.observe(genres.read(game.id))).state
        assertEquals(listOf(listOf("puzzle"), flowChoice(listOf("action"), committed.revision, game.link),
            Pending(FLOW_OP2)), flowView(observed))
    }

    @Test fun aNewRequestOnTheObservedBaseCommitsTheLatestIntent() = withFlowLibrary {
        val game = games[0]
        val older = flowRequest(store, game, FLOW_OP1, 0, listOf("action"))
        val stale = flowRequest(store, game, FLOW_OP2, 0, listOf("puzzle"))
        val pending = flowPending(flowPending(flowOpen(store, game), older), stale)
        val committed = flowDurable(store, older)
        val conflict = flowShaped<UserGenreWrite.Conflict>(genres.set(stale))
        assertEquals(committed.revision, conflict.actualGenreRevision)
        val failed = pending.complete(stale, conflict)
        assertEquals(Failed(FLOW_OP2, UserGenreFailure.Conflict), failed.status)
        val rebased = flowShaped<UserGenreProjection.Ready>(failed.observe(genres.read(game.id))).state
        assertEquals(committed.revision, rebased.durableRevision)
        val latest = flowRequest(store, game, FLOW_OP3, committed.revision, listOf("puzzle"))
        val kept = flowKeep(store, rebased, latest)
        assertEquals(listOf(listOf("puzzle"), flowChoice(listOf("puzzle"), kept.durableRevision, game.link), Kept),
            flowView(kept))
        val read = flowReady(store)
        assertEquals(listOf("${game.id}"), flowMatches(read, "puzzle games"))
        assertEquals(emptyList<String>(), flowMatches(read, "action games"))
    }

    @Test fun anActualConflictFailsKeepingTheLatestIntentAndSearchShowsTheStoredChoice() = withFlowLibrary {
        val game = games[0]
        val state = flowOpen(store, game)
        val other = flowDurable(store, flowRequest(store, game, FLOW_OTHER_OP, 0, listOf("racing")))
        val mine = flowRequest(store, game, FLOW_OP1, 0, listOf("puzzle"))
        val outcome = flowShaped<UserGenreWrite.Conflict>(genres.set(mine))
        assertEquals(UserGenreWrite.Conflict(other.revision), outcome)
        val failed = flowPending(state, mine).complete(mine, outcome)
        assertEquals(listOf(listOf("puzzle"), null, Failed(FLOW_OP1, UserGenreFailure.Conflict)), flowView(failed))
        val read = flowReady(store)
        assertEquals(listOf("${game.id}"), flowMatches(read, racingGames))
        assertEquals(emptyList<String>(), flowMatches(read, "puzzle games"))
    }

    @Test fun theSameOperationWithOtherContentCannotRepairIt() = withFlowLibrary {
        val game = games[0]
        val request = flowRequest(store, game, FLOW_OP1, 0, listOf("racing"))
        val pending = flowPending(flowOpen(store, game), request)
        val durable = flowDurable(store, request)
        assertSame(pending, pending.complete(request.copy(genreIds = listOf("puzzle")), durable))
        assertSame(pending, pending.complete(request.copy(genreIds = null), durable))
        assertEquals(Kept, pending.complete(request, durable).status)
    }

    @Test fun theSameOperationAtAnotherTimeCannotRepairIt() = withFlowLibrary {
        val game = games[0]
        val request = flowRequest(store, game, FLOW_OP1, 0, listOf("racing"))
        val pending = flowPending(flowOpen(store, game), request)
        val durable = flowDurable(store, request)
        assertSame(pending, pending.complete(request.copy(committedAtMillis = FLOW_AT + 1), durable))
        assertEquals(Kept, pending.complete(request, durable).status)
    }

    @Test fun anotherGenerationsRequestIsRefusedAndWritesNothing() = withFlowLibrary {
        val game = games[0]
        val state = flowOpen(store, game)
        val wrong = flowRequest(store, game, FLOW_OP1, 0, listOf("racing")).copy(generation = FLOW_OTHER_GENERATION)
        val meta = flowMeta(store)
        assertEquals(Unavailable(state, UserGenreRefusal.WrongScope), state.pending(wrong))
        assertEquals(UserGenreWrite.WrongGeneration, genres.set(wrong))
        assertEquals(FLOW_NO_ROWS, flowRows(store, game.id))
        assertEquals(meta.revision, flowMeta(store).revision)
    }

    @Test fun anotherLinksRequestIsRefusedAndWritesNothing() = withFlowLibrary {
        val game = games[0]
        val state = flowOpen(store, game)
        val wrong = flowRequest(store, game, FLOW_OP1, 0, listOf("racing"), link = game.link + 1)
        val meta = flowMeta(store)
        assertEquals(Unavailable(state, UserGenreRefusal.WrongScope), state.pending(wrong))
        assertEquals(UserGenreWrite.IdentityChanged, genres.set(wrong))
        assertEquals(FLOW_NO_ROWS, flowRows(store, game.id))
        assertEquals(meta.revision, flowMeta(store).revision)
    }

    @Test fun aLostReplyAfterCommitIsUnknownUntilTheExactReceiptRepairsIt() = withFlowLibrary {
        val game = games[0]
        val request = flowRequest(store, game, FLOW_OP1, 0, listOf("racing"))
        val pending = flowPending(flowOpen(store, game), request)
        assertEquals(FLOW_LOST_REPLY, flowLostReply(store, request))
        val unknown = pending.complete(request, null)
        assertEquals(Failed(FLOW_OP1, UserGenreFailure.Unknown), unknown.status)
        val observed = flowShaped<UserGenreProjection.Ready>(unknown.observe(genres.read(game.id))).state
        assertEquals("the stored value alone is not a receipt", Failed(FLOW_OP1, UserGenreFailure.Unknown),
            observed.status)
        val receipt = flowShaped<UserGenreWrite.Durable>(genres.receipt(request))
        val repaired = observed.complete(request, receipt)
        assertEquals(listOf(listOf("racing"), flowChoice(listOf("racing"), receipt.revision, game.link), Kept),
            flowView(repaired))
        assertEquals(listOf("${game.id}"), flowMatches(flowReady(store), racingGames))
    }

    @Test fun anOldRetainedReceiptAfterALaterEditNeverRewritesIt() = withFlowLibrary {
        val game = games[0]
        val first = flowRequest(store, game, FLOW_OP1, 0, listOf("racing"))
        val kept = flowKeep(store, flowOpen(store, game), first)
        val later = flowKeep(store, kept, flowRequest(store, game, FLOW_OP2, kept.durableRevision, listOf("puzzle")))
        val replay = flowDurable(store, first)
        assertEquals(UserGenreWrite.Durable(kept.durableRevision), replay)
        assertSame(later, later.complete(first, replay))
        assertEquals(flowChoice(listOf("puzzle"), later.durableRevision, game.link), genres.read(game.id))
        assertEquals(emptyList<String>(), flowMatches(flowReady(store), racingGames))
    }

    @Test fun aRepairedCompletionRepeatedChangesNothing() = withFlowLibrary {
        val game = games[0]
        val request = flowRequest(store, game, FLOW_OP1, 0, listOf("racing"))
        val pending = flowPending(flowOpen(store, game), request)
        flowLostReply(store, request)
        val receipt = flowShaped<UserGenreWrite.Durable>(genres.receipt(request))
        val repaired = pending.complete(request, null).complete(request, receipt)
        val meta = flowMeta(store)
        assertSame(repaired, repaired.complete(request, receipt))
        assertSame(repaired, repaired.complete(request, flowShaped<UserGenreWrite.Durable>(genres.receipt(request))))
        assertEquals(meta, flowMeta(store))
    }

    // Faults and refusals keep intent.

    @Test fun aCallerCancelledBeforeBeginWritesNothing() = withFlowLibrary {
        val game = games[0]
        val request = flowRequest(store, game, FLOW_OP1, 0, listOf("racing"))
        val pending = flowPending(flowOpen(store, game), request)
        val meta = flowMeta(store)
        val caller = flowCancelledAt(store, request, TransactionStep.BeforeBegin)
        assertTrue("${caller.thrown}", caller.thrown is CancellationException)
        assertNull(caller.delivered)
        assertFlowNothingWritten(store, game, request, meta)
        assertEquals(listOf(listOf("racing"), null, Pending(FLOW_OP1)), flowView(pending))
        assertEquals(emptyList<String>(), flowMatches(flowReady(store), racingGames))
    }

    @Test fun aFaultBeforeCommitRollsBackAndTheIntentFails() = withFlowLibrary {
        val game = games[0]
        val request = flowRequest(store, game, FLOW_OP1, 0, listOf("racing"))
        val pending = flowPending(flowOpen(store, game), request)
        val meta = flowMeta(store)
        flowFailAt(TransactionStep.BeforeCommit, "flow fault before commit")
        val failure = runCatching { genres.set(request) }.exceptionOrNull()
        flowResetProbe()
        assertEquals("flow fault before commit", failure?.message)
        val failed = pending.complete(request, null)
        assertFlowNothingWritten(store, game, request, meta)
        assertEquals(listOf(listOf("racing"), null, Failed(FLOW_OP1, UserGenreFailure.Unknown)), flowView(failed))
    }

    @Test fun anActualSqlFaultRollsBackWithoutADurableReply() = withFlowLibrary {
        val game = games[0]
        val request = flowRequest(store, game, FLOW_OP1, 0, listOf("racing", "puzzle"))
        val pending = flowPending(flowOpen(store, game), request)
        val meta = flowMeta(store)
        val failure = flowWithAbortingMembers(store) { runCatching { genres.set(request) }.exceptionOrNull() }
        val chain = generateSequence(failure) { it.cause }.toList()
        assertTrue("$chain", chain.any {
            it is androidx.sqlite.SQLiteException && it.message.orEmpty().contains(FLOW_MEMBER_ABORT)
        })
        assertFlowNothingWritten(store, game, request, meta)
        assertEquals(Failed(FLOW_OP1, UserGenreFailure.Unknown), pending.complete(request, null).status)
    }

    @Test fun aLostReplyAfterCommitSurvivesReopeningAndItsReceipt() = withFlowLibrary {
        val game = games[0]
        val request = flowRequest(store, game, FLOW_OP1, 0, listOf("music"))
        val unknown = flowPending(flowOpen(store, game), request).also { flowLostReply(store, request) }
            .complete(request, null)
        flowReopen(this) { reopened ->
            val reopenedGenres = UserGameGenres.forTesting(reopened)
            val receipt = flowShaped<UserGenreWrite.Durable>(reopenedGenres.receipt(request))
            assertEquals(flowChoice(listOf("music"), receipt.revision, game.link), reopenedGenres.read(game.id))
            assertEquals(listOf(listOf("music"), flowChoice(listOf("music"), receipt.revision, game.link), Kept),
                flowView(unknown.complete(request, receipt)))
            assertEquals(listOf("${game.id}"), flowMatches(flowReady(reopened), "music games"))
        }
    }

    @Test fun anActualIdentityRefusalKeepsTheIntent() = withFlowLibrary {
        val game = games[0]
        val stale = flowOpen(store, game, link = game.link + 1)
        val request = flowRequest(store, game, FLOW_OP1, 0, listOf("racing"), link = game.link + 1)
        val outcome = genres.set(request)
        assertEquals(UserGenreWrite.IdentityChanged, outcome)
        val failed = flowPending(stale, request).complete(request, outcome)
        assertEquals(listOf(listOf("racing"), null, Failed(FLOW_OP1, UserGenreFailure.IdentityChanged)),
            flowView(failed))
        assertEquals(FLOW_NO_ROWS, flowRows(store, game.id))
    }

    @Test fun anotherCatalogsRequestIsRefusedAndLeavesTheStoreAlone() = withFlowLibrary {
        val game = games[0]
        val state = flowOpen(store, game)
        val wrong =
            flowRequest(store, game, FLOW_OP1, 0, listOf("racing")).copy(catalogVersion = GenreWords.VERSION + 1)
        val meta = flowMeta(store)
        assertEquals(Unavailable(state, UserGenreRefusal.InvalidRequest), state.pending(wrong))
        assertEquals(UserGenreWrite.InvalidCommand, genres.set(wrong))
        assertEquals(FLOW_NO_ROWS, flowRows(store, game.id))
        assertEquals(meta, flowMeta(store))
    }

    @Test fun aMalformedStoredChoiceIsUnavailableAndTheIntentIsKept() = withFlowLibrary {
        val game = games[0]
        val request = flowRequest(store, game, FLOW_OP1, 0, listOf("racing"))
        val pending = flowPending(flowOpen(store, game), request)
        flowStoreRaw(store, game.id, "2,1,${game.link},3,5000", emptyList())
        val before = flowRaw(store, game.id)
        val read = genres.read(game.id)
        assertEquals(UserGenreRead.Unreadable, read)
        assertEquals(Unavailable(pending, UserGenreRefusal.Unreadable), pending.observe(read))
        assertEquals(Unavailable(null, UserGenreRefusal.Unreadable), flowOpenResult(store, game))
        assertEquals(SearchLibraryRead.Unavailable, flowSearch(store))
        assertFalse(runCatching { genres.set(request) }.getOrNull() is UserGenreWrite.Durable)
        assertEquals("kept exactly", before, flowRaw(store, game.id))
        assertEquals(listOf(listOf("racing"), null, Pending(FLOW_OP1)), flowView(pending))
    }

    @Test fun aBlobMemberNeverBecomesACanonicalGenre() = withFlowLibrary {
        val game = games[0]
        flowStoreRaw(store, game.id, "1,1,${game.link},3,5000", listOf(FLOW_RACING_BLOB))
        val before = flowRaw(store, game.id)
        assertEquals(listOf("1,1,${game.link},3,5000", "X'726163696E67'"), before)
        assertEquals(UserGenreRead.Unreadable, genres.read(game.id))
        assertEquals(Unavailable(null, UserGenreRefusal.Unreadable), flowOpenResult(store, game))
        assertEquals(SearchLibraryRead.Unavailable, flowSearch(store))
        assertEquals(before, flowRaw(store, game.id))
    }

    @Test fun anUnderstatedOversizedCommandIsRefusedWithinBoundsAndWritesNothing() = withFlowLibrary {
        val game = games[0]
        val state = flowOpen(store, game)
        val meta = flowMeta(store)
        val all = GenreWords.IDS.sorted()
        val shown = FlowLying(reported = 1, offered = all + List(500) { "racing" })
        assertEquals(Unavailable(state, UserGenreRefusal.InvalidRequest),
            state.pending(flowRequest(store, game, FLOW_OP1, 0, shown)))
        assertTrue("${shown.visits}", shown.visits <= all.size + 1)
        val written = FlowLying(reported = 1, offered = all + List(500) { "racing" })
        assertEquals(UserGenreWrite.InvalidCommand, genres.set(flowRequest(store, game, FLOW_OP1, 0, written)))
        assertTrue("${written.visits}", written.visits <= all.size + 1)
        assertEquals(FLOW_NO_ROWS, flowRows(store, game.id))
        assertEquals(meta, flowMeta(store))
    }

    @Test fun aMalformedGenreIdIsNeverInferred() = withFlowLibrary {
        val game = games[0]
        val state = flowOpen(store, game)
        for (bad in listOf("Racing", "racing games", "car", "driving", "")) {
            val request = flowRequest(store, game, FLOW_OP1, 0, listOf(bad))
            assertEquals(bad, Unavailable(state, UserGenreRefusal.InvalidRequest), state.pending(request))
            assertEquals(bad, UserGenreWrite.InvalidCommand, genres.set(request))
        }
        assertEquals(FLOW_NO_ROWS, flowRows(store, game.id))
        assertEquals(emptySet<String>(), flowGenresOf(flowReady(store), game))
    }

    @Test fun anAdmittedProviderObservationNeverOutranksTheUsersExplicitChoice() = withFlowLibrary {
        val game = games[0]
        val kept = flowKeep(store, flowOpen(store, game), flowRequest(store, game, FLOW_OP1, 0, emptyList()))
        val rows = flowRows(store, game.id)
        val admitted = flowShaped<Admission.Accepted>(ScreenScraperGenreAdmission.admit("${game.id}",
            Stamp("${game.id}", 1, 1, 1_000), Observation.Complete(1, 1, setOf(28), setOf("racing"), emptySet()),
            SourceAuthorization("screenscraper", 1)))
        val choice = flowShaped<UserGenreRead.Choice>(genres.read(game.id))
        val user = UserGenres("${game.id}", GenreWords.VERSION, checkNotNull(choice.genreIds), choice.genreRevision,
            choice.committedAtMillis)
        assertEquals(Resolution.Resolved("${game.id}", emptySet(), Provenance.User(kept.durableRevision, FLOW_AT)),
            GenreProvenance.resolve("${game.id}", user, listOf(admitted.source),
                listOf(SourceAuthorization("screenscraper", 1))))
        assertEquals("admission writes nothing", rows, flowRows(store, game.id))
    }

    @Test fun unmappedDisabledOrStaleObservationsCannotClearTheUsersChoice() = withFlowLibrary {
        val game = games[0]
        val kept = flowKeep(store, flowOpen(store, game), flowRequest(store, game, FLOW_OP1, 0, listOf("racing")))
        val rows = flowRows(store, game.id)
        val stamp = Stamp("${game.id}", 1, 1, 1_000)
        val current = SourceAuthorization("screenscraper", 1)
        val unmapped = Observation.Complete(1, 1, setOf(39), emptySet(), setOf(39))
        val empty = Observation.Complete(1, 1, emptySet(), emptySet(), emptySet())
        assertEquals(Admission.Unavailable(ScreenScraperGenreAdmission.Refusal.Unmapped),
            ScreenScraperGenreAdmission.admit("${game.id}", stamp, unmapped, current))
        assertEquals(Admission.Ignored(ScreenScraperGenreAdmission.Ignore.Disabled),
            ScreenScraperGenreAdmission.admit("${game.id}", stamp, empty, null))
        assertEquals(Admission.Ignored(ScreenScraperGenreAdmission.Ignore.StaleEpoch),
            ScreenScraperGenreAdmission.admit("${game.id}", stamp, empty, SourceAuthorization("screenscraper", 2)))
        assertEquals(rows, flowRows(store, game.id))
        assertEquals(flowChoice(listOf("racing"), kept.durableRevision, game.link), genres.read(game.id))
        assertEquals(listOf("${game.id}"), flowMatches(flowReady(store), racingGames))
    }

    // What search finds.

    @Test fun anUpdatedChoiceReachesTheNextSearchWithoutARescan() = withFlowLibrary {
        val game = games[0]
        val first = flowKeep(store, flowOpen(store, game), flowRequest(store, game, FLOW_OP1, 0, listOf("racing")))
        assertEquals(listOf("${game.id}"), flowMatches(flowReady(store), racingGames))
        flowKeep(store, first, flowRequest(store, game, FLOW_OP2, first.durableRevision, listOf("puzzle")))
        val read = flowReady(store)
        assertEquals(setOf("puzzle"), flowGenresOf(read, game))
        assertEquals(emptyList<String>(), flowMatches(read, racingGames))
        assertEquals(listOf("${game.id}"), flowMatches(read, "puzzle games"))
    }

    @Test fun theParentSportsFindsADurableWrestlingChoice() = withFlowLibrary {
        val game = games[0]
        flowKeep(store, flowOpen(store, game), flowRequest(store, game, FLOW_OP1, 0, listOf("wrestling")))
        val read = flowReady(store)
        assertEquals(listOf("${game.id}"), flowMatches(read, "sports games"))
        assertEquals(listOf("${game.id}"), flowMatches(read, "wrestling games"))
    }

    @Test fun siblingGenresStayDistinct() = withFlowLibrary {
        val (first, second) = games
        flowKeep(store, flowOpen(store, first), flowRequest(store, first, FLOW_OP1, 0, listOf("wrestling")))
        flowKeep(store, flowOpen(store, second), flowRequest(store, second, FLOW_OP2, 0, listOf("boxing")))
        val read = flowReady(store)
        assertEquals(listOf("${first.id}"), flowMatches(read, "wrestling games"))
        assertEquals(listOf("${second.id}"), flowMatches(read, "boxing games"))
        assertEquals(setOf("${first.id}", "${second.id}"), flowMatches(read, "sports games").toSet())
    }

    @Test fun clearingTheChoiceRemovesItsMatchAndKeepsTheTombstone() = withFlowLibrary {
        val game = games[0]
        val first = flowKeep(store, flowOpen(store, game), flowRequest(store, game, FLOW_OP1, 0, listOf("racing")))
        val reset = flowKeep(store, first, flowRequest(store, game, FLOW_OP2, first.durableRevision, null))
        assertEquals(flowChoice(null, reset.durableRevision, game.link), genres.read(game.id))
        val read = flowReady(store)
        assertEquals(emptySet<String>(), flowGenresOf(read, game))
        assertEquals(emptyList<String>(), flowMatches(read, racingGames))
    }

    @Test fun oneEditLeavesAnotherGamesChoiceAlone() = withFlowLibrary {
        val (first, second) = games
        val a = flowKeep(store, flowOpen(store, first), flowRequest(store, first, FLOW_OP1, 0, listOf("racing")))
        flowKeep(store, flowOpen(store, second), flowRequest(store, second, FLOW_OP2, 0, listOf("puzzle")))
        val secondRows = flowRows(store, second.id)
        val secondRead = genres.read(second.id)
        flowKeep(store, a, flowRequest(store, first, FLOW_OP3, a.durableRevision, listOf("music")))
        assertEquals(secondRows, flowRows(store, second.id))
        assertEquals(secondRead, genres.read(second.id))
        val read = flowReady(store)
        assertEquals(listOf("${second.id}"), flowMatches(read, "puzzle games"))
        assertEquals(listOf("${first.id}"), flowMatches(read, "music games"))
    }

    @Test fun aHiddenGameKeepsItsChoiceAndStaysOutOfSearch() = withFlowLibrary {
        val game = games[0]
        val kept = flowKeep(store, flowOpen(store, game), flowRequest(store, game, FLOW_OP1, 0, listOf("racing")))
        flowHide(store, game)
        assertEquals(flowChoice(listOf("racing"), kept.durableRevision, game.link), genres.read(game.id))
        val read = flowReady(store)
        val hidden = read.games.single { it.gameId == "${game.id}" }
        assertTrue(hidden.hidden)
        assertEquals(setOf("racing"), hidden.genreIds)
        assertEquals("the hidden-games rule is unchanged", emptyList<String>(), flowMatches(read, racingGames))
    }

    @Test fun aRemovedFoldersGamesLeaveSearchWithTheirChoices() = withFlowLibrary(roots = 2) {
        val removedRoot = flowRootId(store, "root-1")
        val inRemoved = flowRootGames(store, removedRoot)
        val gone = games.first { "${it.id}" in inRemoved }
        val staying = games.first { "${it.id}" !in inRemoved }
        flowKeep(store, flowOpen(store, gone), flowRequest(store, gone, FLOW_OP1, 0, listOf("racing")))
        flowKeep(store, flowOpen(store, staying), flowRequest(store, staying, FLOW_OP2, 0, listOf("puzzle")))
        assertNotNull(LibraryFolderScopes(store, FlowNoSubfolders).remove(removedRoot))
        val read = flowReady(store)
        assertTrue(read.games.none { it.gameId in inRemoved })
        assertEquals(emptyList<String>(), flowMatches(read, racingGames))
        assertEquals(listOf("${staying.id}"), flowMatches(read, "puzzle games"))
    }

    @Test fun aChoiceForAnotherLinkIsRefusedAndNeverAttaches() = withFlowLibrary {
        val game = games[0]
        flowStoreRaw(store, game.id, "1,1,${game.link + 1},3,5000", listOf("racing"))
        assertEquals(UserGenreRead.IdentityChanged, genres.read(game.id))
        assertEquals(Unavailable(null, UserGenreRefusal.IdentityChanged), flowOpenResult(store, game))
        val read = flowReady(store)
        assertEquals(emptySet<String>(), flowGenresOf(read, game))
        assertEquals(emptyList<String>(), flowMatches(read, racingGames))
    }

    @Test fun aSearchReadInterruptedByAnActualWriteIsUnavailable() = withFlowLibrary(extra = 0) {
        val (interrupted, kept) = flowSearchKeepingAtFinal(store, games.single(), listOf("racing"))
        assertEquals("never a read mixing two revisions", SearchLibraryRead.Unavailable, interrupted)
        assertEquals(Kept, kept?.status)
    }

    @Test fun theNextSearchAfterThatWriteIsCoherent() = withFlowLibrary(extra = 0) {
        val game = games.single()
        val (interrupted, kept) = flowSearchKeepingAtFinal(store, game, listOf("racing"))
        assertEquals(SearchLibraryRead.Unavailable, interrupted)
        assertEquals(Kept, kept?.status)
        val read = flowReady(store)
        assertEquals(listOf("${game.id}"), read.games.map { it.gameId })
        assertEquals(setOf("racing"), flowGenresOf(read, game))
        assertEquals(flowReady(store).games, read.games)
    }

    @Test fun aPagedLibraryCarriesTheTargetsGenreExactlyOnce() = withFlowLibrary(extra = 60) {
        assertTrue("more than one page", games.size > LibraryBrowseReader.PAGE_SIZE)
        val target = games.last()
        flowKeep(store, flowOpen(store, target), flowRequest(store, target, FLOW_OP1, 0, listOf("racing")))
        val read = flowReady(store)
        assertEquals(games.size, read.games.size)
        assertEquals(1, read.games.count { it.gameId == "${target.id}" })
        assertEquals(1, read.games.count { it.genreIds.isNotEmpty() })
        assertEquals(listOf("${target.id}"), flowMatches(read, racingGames))
    }

    @Test fun afterReopeningExactReceiptsAndCoverageClassifyEveryGame() = withFlowLibrary(extra = 3) {
        val (racing, empty, reset) = games
        val requests = listOf(flowRequest(store, racing, FLOW_OP1, 0, listOf("racing")),
            flowRequest(store, empty, FLOW_OP2, 0, emptyList()), flowRequest(store, reset, FLOW_OP3, 0, null))
        val kept = listOf(racing, empty, reset).zip(requests).map { (game, request) ->
            flowKeep(store, flowOpen(store, game), request)
        }
        flowReopen(this) { reopened ->
            val reopenedGenres = UserGameGenres.forTesting(reopened)
            for ((state, request) in kept.zip(requests)) {
                assertEquals(UserGenreWrite.Durable(state.durableRevision), reopenedGenres.receipt(request))
            }
            val read = flowReady(reopened)
            val query = SearchInterpreter.parse(racingGames, read.games.map { it.title })
            assertEquals("only one game has a genre of its own",
                Coverage.Counted(eligible = games.size, missing = games.size - 1),
                GenreSearchCoverage.of(query, read.games))
            assertEquals(listOf("${racing.id}"), SearchMatcher.all(query, read.games).map { it.game.gameId })
            assertEquals(setOf("racing"), flowGenresOf(read, racing))
            assertEquals(emptySet<String>(), flowGenresOf(read, empty))
            assertEquals(emptySet<String>(), flowGenresOf(read, reset))
        }
    }
}
