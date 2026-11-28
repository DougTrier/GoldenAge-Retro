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
import com.goldenageretro.persistence.GenreRevisionCondition.After
import com.goldenageretro.persistence.GenreRevisionCondition.At
import com.goldenageretro.persistence.GenreSearchCoverage.Coverage
import com.goldenageretro.persistence.LibraryGenreStatus.FAILED
import com.goldenageretro.persistence.LibraryGenreStatus.KEPT
import com.goldenageretro.persistence.LibraryGenreStatus.PENDING
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import org.junit.After as AfterEach
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The app-facing genre editor (baseline 134; INV-08/89–96/166/181/267/332): an ordinary edit shows Pending at once
 * and is submitted without any Save, to the store-owned queue rather than a screen job; only its actual reply or
 * exact receipt makes it Kept; failures, refusals and lost replies keep the latest desired choice visible and honest;
 * reset differs from explicit empty; closing a handle or a collector never cancels accepted work. Real stores,
 * queue, receipts and search over uniquely named disposable synthetic libraries.
 */
@RunWith(AndroidJUnit4::class)
class LibraryGenreEditorTest {
    @AfterEach fun resetProbe() = flowResetProbe()

    private val racingGames = "racing games"

    // Opening.

    @Test fun identityMatchesTheActualStoreAndCanonicalTarget() = withQueueGenreLibrary {
        val game = games[0]
        val snapshot = store.snapshot()
        val identity = queueGenreEditor(store, game).identity
        assertEquals(LibraryGenreIdentity(snapshot.generation, snapshot.epoch, game.id, game.link), identity)
        assertEquals(FLOW_NO_ROWS, flowRows(store, game.id))
    }

    @Test fun identityRemainsFrozenAcrossAnAcceptedWriteAndClose() = withQueueGenreLibrary {
        val editor = queueGenreEditor(store, games[0])
        val identity = editor.identity
        editor.edit(listOf("racing"))
        assertTrue(queueGenreSettle(editor) is UserGenreWrite.Durable)
        editor.close()
        assertSame(identity, editor.identity)
        assertEquals(listOf("racing"), flowRows(store, games[0].id)[1])
    }

    @Test fun twoTargetsShareTheStoreScopeButNeverTheirGameIdentity() = withQueueGenreLibrary {
        val first = queueGenreEditor(store, games[0]).identity
        val second = queueGenreEditor(store, games[1]).identity
        assertEquals(first.generation, second.generation)
        assertEquals(first.epoch, second.epoch)
        assertEquals(games[0].link, first.identityLinkRevision)
        assertEquals(games[1].link, second.identityLinkRevision)
        assertNotEquals(first.gameId, second.gameId)
        assertNotEquals(first, second)
    }

    @Test fun openingAnotherHandleRetainsTheSameExactIdentityAfterAWrite() = withQueueGenreLibrary {
        val first = queueGenreEditor(store, games[0])
        first.edit(emptyList())
        assertTrue(queueGenreSettle(first) is UserGenreWrite.Durable)
        val second = queueGenreEditor(store, games[0], editor = UUID.randomUUID())
        assertEquals(first.identity, second.identity)
        assertEquals(emptyList<String>(), second.state.value.durable)
        assertEquals(KEPT, second.state.value.status)
    }

    @Test fun anEditorOpensOnAnAbsentChoice() = withQueueGenreLibrary {
        val view = queueGenreEditor(store, games[0]).state.value
        assertEquals(listOf(null, null, false, 0L, KEPT, null), queueGenreLook(view))
    }

    @Test fun anEditorOpensOnTheCurrentChoice() = withQueueGenreLibrary {
        val game = games[0]
        val stored = queueGenreDurable(store.genreEdits(), queueGenreScope(store, game), queueGenreOp(1), At(0),
            listOf("racing", "action"))
        val view = queueGenreEditor(store, game).state.value
        assertEquals(listOf(listOf("action", "racing"), listOf("action", "racing"), true, stored.revision, KEPT, null),
            queueGenreLook(view))
    }

    @Test fun resetAndExplicitEmptyOpenDifferently() = withQueueGenreLibrary {
        val (empty, reset) = games
        val queue = store.genreEdits()
        val emptied = queueGenreDurable(queue, queueGenreScope(store, empty), queueGenreOp(1), At(0), emptyList())
        val resetted = queueGenreDurable(queue, queueGenreScope(store, reset), queueGenreOp(2), At(0), null)
        assertEquals(listOf(emptyList<String>(), emptyList<String>(), true, emptied.revision, KEPT, null),
            queueGenreLook(queueGenreEditor(store, empty).state.value))
        assertEquals(listOf(null, null, true, resetted.revision, KEPT, null),
            queueGenreLook(queueGenreEditor(store, reset).state.value))
    }

    // Ordinary edits.

    @Test fun anEditIsPendingAtOnceAndNotYetSaved() = withQueueGenreLibrary {
        val game = games[0]
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val editor = queueGenreEditor(store, game, queue = queueGenrePausedQueue(store, entered, release))
        // The gate is always opened, so a failing assertion can never leave the shared worker waiting at close.
        try {
            assertEquals(LibraryGenreEdit.Accepted, editor.edit(listOf("racing")))
            assertEquals(listOf(listOf("racing"), null, false, 0L, PENDING, null), queueGenreLook(editor.state.value))
            entered.await()
            assertEquals("pending is not saved", FLOW_NO_ROWS, flowRows(store, game.id))
            assertEquals(emptyList<String>(), flowMatches(flowReady(store), racingGames))
        } finally { release.complete(Unit) }
        queueGenreSettle(editor)
        assertEquals(KEPT, editor.state.value.status)
    }

    @Test fun aCommittedEditUpdatesTheViewAndSearch() = withQueueGenreLibrary {
        val game = games[0]
        val editor = queueGenreEditor(store, game)
        editor.edit(listOf("racing"))
        queueGenreSettle(editor)
        val stored = flowShaped<UserGenreRead.Choice>(UserGameGenres.forStore(store).read(game.id))
        assertEquals(listOf(listOf("racing"), listOf("racing"), true, stored.genreRevision, KEPT, null),
            queueGenreLook(editor.state.value))
        assertEquals(listOf("${game.id}"), flowMatches(flowReady(store), racingGames))
    }

    @Test fun anEditIsWrittenWithoutAnyCollector() = withQueueGenreLibrary {
        val game = games[0]
        val editor = queueGenreEditor(store, game)
        assertEquals(LibraryGenreEdit.Accepted, editor.edit(listOf("puzzle")))
        val write = queueGenreSettle(editor)
        assertTrue("$write", write is UserGenreWrite.Durable)
        assertEquals(listOf("puzzle"), flowRows(store, game.id)[1])
    }

    @Test fun cancellingObserversAndWaitersNeverCancelsTheWrite() = withQueueGenreLibrary {
        val game = games[0]
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val editor = queueGenreEditor(store, game, queue = queueGenrePausedQueue(store, entered, release))
        // The gate is always opened, so a failing assertion can never leave the shared worker waiting at close.
        try {
            editor.edit(listOf("racing"))
            supervisorScope {
                val collector = launch(Dispatchers.Default, CoroutineStart.UNDISPATCHED) { editor.state.collect {} }
                val waiter = launch(Dispatchers.Default, CoroutineStart.UNDISPATCHED) { editor.lastTicket?.await() }
                entered.await()
                collector.cancel(); waiter.cancel()
                collector.join(); waiter.join()
            }
        } finally { release.complete(Unit) }
        assertTrue(queueGenreSettle(editor) is UserGenreWrite.Durable)
        assertEquals(listOf("racing"), flowRows(store, game.id)[1])
        // An editing caller cancelled while its own collection is being frozen shows and queues nothing.
        val before = editor.state.value
        val accepted = editor.lastTicket
        val meta = flowMeta(store)
        queueGenreHolding(store) {
            val during = supervisorScope {
                val caller = async(Dispatchers.Default) {
                    val self = coroutineContext.job
                    editor.edit(QueueGenreCancelling(listOf("puzzle")) { self.cancel() })
                }
                runCatching { caller.await() }.exceptionOrNull()
            }
            assertTrue("$during", during is CancellationException)
            assertEquals(before, editor.state.value)
            assertSame(accepted, editor.lastTicket)
            assertEquals(0, store.edits().scheduler.load().foreground)
        }
        val (rows, after) = queueGenreAfterEverything(store, game.id)
        assertEquals(listOf("racing"), rows[1])
        assertEquals(1L, rows[2])
        assertEquals(meta, after)
    }

    @Test fun closingTheEditorKeepsItsAcceptedEditThroughReopening() = withQueueGenreLibrary {
        val game = games[0]
        val editor = queueGenreEditor(store, game)
        queueGenreHolding(store) {
            assertEquals(LibraryGenreEdit.Accepted, editor.edit(listOf("music")))
            editor.close()
        }
        val durable = flowShaped<UserGenreWrite.Durable>(queueGenreSettle(editor))
        queueGenreReopen(this) { reopened ->
            assertEquals(flowChoice(listOf("music"), durable.revision, game.link, queueGenreCommittedAt(editor)),
                UserGameGenres.forStore(reopened).read(game.id))
        }
    }

    @Test fun aClosedEditorRefusesNewEdits() = withQueueGenreLibrary {
        val game = games[0]
        val editor = queueGenreEditor(store, game)
        val before = editor.state.value
        editor.close()
        assertEquals(LibraryGenreEdit.Refused(LibraryGenreFailure.CLOSED), editor.edit(listOf("racing")))
        assertEquals(before, editor.state.value)
        assertNull(editor.lastTicket)
        assertEquals(FLOW_NO_ROWS, flowRows(store, game.id))
    }

    @Test fun twoRapidEditsKeepTheLatestDesiredAndTheRightBase() = withQueueGenreLibrary {
        val game = games[0]
        val editor = queueGenreEditor(store, game)
        queueGenreHolding(store) {
            editor.edit(listOf("racing"))
            editor.edit(listOf("puzzle"))
            assertEquals(listOf(listOf("puzzle"), null, false, 0L, PENDING, null), queueGenreLook(editor.state.value))
        }
        val last = flowShaped<UserGenreWrite.Durable>(queueGenreSettle(editor))
        assertEquals(listOf(listOf("puzzle"), listOf("puzzle"), true, last.revision, KEPT, null),
            queueGenreLook(editor.state.value))
        assertEquals("both edits committed, each with its own receipt", 2L, flowRows(store, game.id)[2])
    }

    @Test fun threeRapidEditsRunInOrderAndSearchFindsTheLast() = withQueueGenreLibrary {
        val game = games[0]
        val editor = queueGenreEditor(store, game)
        queueGenreHolding(store) {
            for (ids in listOf(listOf("racing"), listOf("puzzle"), listOf("music"))) editor.edit(ids)
        }
        val last = flowShaped<UserGenreWrite.Durable>(queueGenreSettle(editor))
        assertEquals(flowChoice(listOf("music"), last.revision, game.link, queueGenreCommittedAt(editor)),
            UserGameGenres.forStore(store).read(game.id))
        assertEquals(3L, flowRows(store, game.id)[2])
        val read = flowReady(store)
        assertEquals(listOf("${game.id}"), flowMatches(read, "music games"))
        assertEquals(emptyList<String>(), flowMatches(read, racingGames))
    }

    @Test fun anEarlierEditsReplyNeverErasesTheLatestIntent() = withQueueGenreLibrary {
        val game = games[0]
        val editor = queueGenreEditor(store, game)
        val between = AtomicReference<LibraryGenreView>()
        val begins = AtomicInteger()
        queueGenreHolding(store) {
            editor.edit(listOf("racing"))
            editor.edit(listOf("puzzle"))
            TransactionProbe.onStep = { step, _ ->
                if (step == TransactionStep.BeforeBegin && begins.incrementAndGet() == 2) {
                    between.set(editor.state.value)
                }
            }
        }
        queueGenreSettle(editor)
        flowResetProbe()
        val view = checkNotNull(between.get())
        assertEquals(listOf("puzzle"), view.desired)
        assertEquals(PENDING, view.status)
        assertEquals("the first edit is now the durable base", listOf("racing"), view.durable)
        assertTrue(view.durableRevision > 0)
    }

    @Test fun aFailedWriteKeepsTheLatestDesiredChoice() = withQueueGenreLibrary {
        val game = games[0]
        val editor = queueGenreEditor(store, game)
        queueGenreDurable(store.genreEdits(), queueGenreScope(store, game), queueGenreOp(1), At(0), listOf("racing"))
        editor.edit(listOf("puzzle"))
        assertTrue(queueGenreSettle(editor) is UserGenreWrite.Conflict)
        assertEquals(listOf(listOf("puzzle"), null, false, 0L, FAILED, LibraryGenreFailure.CONFLICT),
            queueGenreLook(editor.state.value))
        assertEquals(listOf("racing"), flowRows(store, game.id)[1])
    }

    @Test fun aLostReplyStaysUnknownUntilItsExactReceipt() = withQueueGenreLibrary {
        val game = games[0]
        val editor = queueGenreEditor(store, game)
        flowFailAt(TransactionStep.AfterCommitBeforeReply, FLOW_LOST_REPLY)
        editor.edit(listOf("racing"))
        queueGenreLostReply(editor)
        flowResetProbe()
        assertEquals(listOf(FAILED, LibraryGenreFailure.UNKNOWN), queueGenreLook(editor.state.value).takeLast(2))
        assertEquals(LibraryGenreEdit.Accepted, editor.reconcile())
        val stored = flowShaped<UserGenreRead.Choice>(UserGameGenres.forStore(store).read(game.id))
        assertEquals(listOf(listOf("racing"), listOf("racing"), true, stored.genreRevision, KEPT, null),
            queueGenreLook(editor.state.value))
    }

    @Test fun anEqualStoredValueDoesNotRepairAnUnknownReply() = withQueueGenreLibrary {
        val game = games[0]
        val editor = queueGenreEditor(store, game)
        flowFailAt(TransactionStep.AfterCommitBeforeReply, FLOW_LOST_REPLY)
        editor.edit(listOf("racing"))
        queueGenreLostReply(editor)
        flowResetProbe()
        assertNull(editor.refresh())
        val view = editor.state.value
        assertEquals(listOf("racing"), view.durable)
        assertEquals("the read alone is not a receipt", listOf(FAILED, LibraryGenreFailure.UNKNOWN),
            queueGenreLook(view).takeLast(2))
        assertEquals(LibraryGenreEdit.Accepted, editor.reconcile())
        assertEquals(KEPT, editor.state.value.status)
    }

    @Test fun anExactRetryReplaysTheCurrentReceipt() = withQueueGenreLibrary {
        val game = games[0]
        val editor = queueGenreEditor(store, game)
        flowFailAt(TransactionStep.AfterCommitBeforeReply, FLOW_LOST_REPLY)
        editor.edit(listOf("racing"))
        queueGenreLostReply(editor)
        flowResetProbe()
        val meta = flowMeta(store)
        assertEquals(LibraryGenreEdit.Accepted, editor.retry())
        val replay = flowShaped<UserGenreWrite.Durable>(queueGenreSettle(editor))
        assertEquals("nothing new written", meta, flowMeta(store))
        assertEquals(listOf(listOf("racing"), listOf("racing"), true, replay.revision, KEPT, null),
            queueGenreLook(editor.state.value))
    }

    @Test fun anotherOperationContentOrTimeCannotRepairIt() = withQueueGenreLibrary {
        val game = games[0]
        val editor = queueGenreEditor(store, game)
        flowFailAt(TransactionStep.AfterCommitBeforeReply, FLOW_LOST_REPLY)
        editor.edit(listOf("racing"))
        queueGenreLostReply(editor)
        flowResetProbe()
        val request = checkNotNull(editor.currentRequest)
        val receipt = flowShaped<UserGenreWrite.Durable>(UserGameGenres.forStore(store).receipt(request))
        val before = editor.state.value
        for (wrong in listOf(request.copy(operationId = UUID.randomUUID()), request.copy(genreIds = listOf("puzzle")),
            request.copy(committedAtMillis = request.committedAtMillis + 1))) {
            editor.acknowledge(wrong, receipt)
            assertEquals(before, editor.state.value)
        }
        editor.acknowledge(request, receipt)
        assertEquals(KEPT, editor.state.value.status)
    }

    @Test fun aBusyWorkerShowsTheDesiredChoiceAsNotSaved() = withQueueGenreLibrary {
        val (game, filler) = games
        val editor = queueGenreEditor(store, game)
        val fillerScope = queueGenreScope(store, filler)
        val queue = store.genreEdits()
        val fill = queueGenreHolding(store) {
            var previous: UserGenreTicket? = null
            val fill = (1..128).map { n ->
                queueGenreAccepted(queue.submit(fillerScope.plan(queueGenreOp(n), previous?.let { After(it) } ?: At(0),
                    listOf("racing")))).also { previous = it }
            }
            assertEquals(LibraryGenreEdit.Refused(LibraryGenreFailure.BUSY), editor.edit(listOf("puzzle")))
            assertEquals(listOf(listOf("puzzle"), null, false, 0L, FAILED, LibraryGenreFailure.BUSY),
                queueGenreLook(editor.state.value))
            fill
        }
        fill.forEach { queueGenreWrite(it) }
        assertEquals("not saved", FLOW_NO_ROWS, flowRows(store, game.id))
        assertEquals(LibraryGenreEdit.Accepted, editor.retry())
        assertTrue(queueGenreSettle(editor) is UserGenreWrite.Durable)
        assertEquals(KEPT, editor.state.value.status)
        // An accepted edit A still running when a newer edit B is refused Busy: A's actual commit becomes the
        // durable base, while B stays the desired, unsaved, failed choice until a new edit is made on that base.
        val kept = editor.state.value.durableRevision
        val fillerBase = flowShaped<UserGenreRead.Choice>(queue.read(filler.id)).genreRevision
        lateinit var first: UserGenreTicket
        val more = queueGenreHolding(store) {
            assertEquals(LibraryGenreEdit.Accepted, editor.edit(listOf("action")))
            first = checkNotNull(editor.lastTicket)
            var previous: UserGenreTicket? = null
            val more = (1..127).map { n ->
                queueGenreAccepted(queue.submit(fillerScope.plan(queueGenreOp(200 + n),
                    previous?.let { After(it) } ?: At(fillerBase), listOf("puzzle")))).also { previous = it }
            }
            assertEquals(128, queue.scheduler.load().foreground)
            assertEquals(LibraryGenreEdit.Refused(LibraryGenreFailure.BUSY), editor.edit(listOf("music")))
            assertEquals(listOf(listOf("music"), listOf("puzzle"), true, kept, FAILED, LibraryGenreFailure.BUSY),
                queueGenreLook(editor.state.value))
            more
        }
        val committed = flowShaped<UserGenreWrite.Durable>(queueGenreWrite(first))
        more.forEach { queueGenreWrite(it) }
        assertEquals(listOf(listOf("music"), listOf("action"), true, committed.revision, FAILED,
            LibraryGenreFailure.BUSY), queueGenreLook(editor.state.value))
        assertEquals(listOf("action"), flowRows(store, game.id)[1])
        assertNull("the refused edit was never written", queue.receipt(checkNotNull(editor.currentRequest)))
        assertEquals(listOf("${game.id}"), flowMatches(flowReady(store), "action games"))
        assertEquals(LibraryGenreEdit.Accepted, editor.edit(listOf("music")))
        val last = flowShaped<UserGenreWrite.Durable>(queueGenreSettle(editor))
        assertEquals(listOf(listOf("music"), listOf("music"), true, last.revision, KEPT, null),
            queueGenreLook(editor.state.value))
    }

    @Test fun anExternalNewerChoiceConflictsInsteadOfBeingOverwritten() = withQueueGenreLibrary {
        val game = games[0]
        val mine = queueGenreEditor(store, game)
        val theirs = queueGenreEditor(store, game, editor = UUID.randomUUID())
        theirs.edit(listOf("racing"))
        queueGenreSettle(theirs)
        mine.edit(listOf("puzzle"))
        assertTrue(queueGenreSettle(mine) is UserGenreWrite.Conflict)
        assertEquals(LibraryGenreFailure.CONFLICT, mine.state.value.failure)
        assertEquals(listOf("racing"), flowRows(store, game.id)[1])
    }

    @Test fun refreshingTheDurableBaseKeepsTheFailedIntent() = withQueueGenreLibrary {
        val game = games[0]
        val mine = queueGenreEditor(store, game)
        val theirs = queueGenreEditor(store, game, editor = UUID.randomUUID())
        theirs.edit(listOf("racing"))
        queueGenreSettle(theirs)
        mine.edit(listOf("puzzle"))
        queueGenreSettle(mine)
        assertNull(mine.refresh())
        assertEquals(listOf(listOf("puzzle"), listOf("racing"), true, theirs.state.value.durableRevision, FAILED,
            LibraryGenreFailure.CONFLICT), queueGenreLook(mine.state.value))
    }

    @Test fun aNewEditOnTheRefreshedBasePersists() = withQueueGenreLibrary {
        val game = games[0]
        val mine = queueGenreEditor(store, game)
        val theirs = queueGenreEditor(store, game, editor = UUID.randomUUID())
        theirs.edit(listOf("racing"))
        queueGenreSettle(theirs)
        mine.edit(listOf("puzzle"))
        queueGenreSettle(mine)
        mine.refresh()
        assertEquals(LibraryGenreEdit.Accepted, mine.edit(listOf("puzzle", "racing")))
        val durable = flowShaped<UserGenreWrite.Durable>(queueGenreSettle(mine))
        assertEquals(listOf(listOf("puzzle", "racing"), listOf("puzzle", "racing"), true, durable.revision, KEPT, null),
            queueGenreLook(mine.state.value))
        assertTrue(durable.revision > theirs.state.value.durableRevision)
    }

    @Test fun anotherLinkUnknownGameOrCatalogIsRefusedAtOpen() = withQueueGenreLibrary {
        val (game, other) = games
        assertEquals(LibraryGenreOpen.Unavailable(LibraryGenreUnavailable.IDENTITY_CHANGED),
            LibraryGenreEditor.forTesting(store, game.id, game.link + 1, QUEUE_GENRE_EDITOR))
        assertEquals(LibraryGenreOpen.Unavailable(LibraryGenreUnavailable.IDENTITY_CHANGED),
            LibraryGenreEditor.forTesting(store, UUID.randomUUID(), 1, QUEUE_GENRE_EDITOR))
        flowStoreRaw(store, other.id, "1,2,${other.link},3,5000", listOf("racing"))
        assertEquals(LibraryGenreOpen.Unavailable(LibraryGenreUnavailable.UNREADABLE),
            LibraryGenreEditor.forTesting(store, other.id, other.link, QUEUE_GENRE_EDITOR))
        assertEquals("the public open turns a store needing recovery into a typed answer",
            LibraryGenreOpen.Unavailable(LibraryGenreUnavailable.RECOVERY_REQUIRED), queueGenrePrivateOpen())
    }

    @Test fun aCorruptStoredRowIsUnavailableAndKept() = withQueueGenreLibrary {
        val game = games[0]
        flowStoreRaw(store, game.id, "2,1,${game.link},3,5000", emptyList())
        val before = flowRaw(store, game.id)
        assertEquals(LibraryGenreOpen.Unavailable(LibraryGenreUnavailable.UNREADABLE),
            LibraryGenreEditor.forTesting(store, game.id, game.link, QUEUE_GENRE_EDITOR))
        assertEquals(before, flowRaw(store, game.id))
    }

    @Test fun aMalformedMemberMakesRefreshUnavailableAndKeepsBoth() = withQueueGenreLibrary {
        val game = games[0]
        val editor = queueGenreEditor(store, game)
        val view = editor.state.value
        flowStoreRaw(store, game.id, "1,1,${game.link},3,5000", listOf(FLOW_RACING_BLOB))
        val before = flowRaw(store, game.id)
        assertEquals(LibraryGenreUnavailable.UNREADABLE, editor.refresh())
        assertEquals(view, editor.state.value)
        assertEquals(LibraryGenreOpen.Unavailable(LibraryGenreUnavailable.UNREADABLE),
            LibraryGenreEditor.forTesting(store, game.id, game.link, QUEUE_GENRE_EDITOR))
        assertEquals(before, flowRaw(store, game.id))
    }

    @Test fun inputIsFrozenAndEveryShownListIsImmutable() = withQueueGenreLibrary {
        val game = games[0]
        val editor = queueGenreEditor(store, game)
        val ids = mutableListOf("racing", "action")
        editor.edit(ids)
        ids.clear(); ids += "music"
        assertEquals(listOf("action", "racing"), editor.state.value.desired)
        queueGenreSettle(editor)
        val view = editor.state.value
        for (change in listOf<() -> Unit>({ (view.desired as MutableList<String>).add("music") },
            { (view.durable as MutableList<String>).clear() })) {
            assertTrue(runCatching(change).exceptionOrNull() is UnsupportedOperationException)
        }
        assertEquals(listOf("action", "racing"), flowRows(store, game.id)[1])
    }

    @Test fun aHostileCollectionIsRefusedWithinBounds() = withQueueGenreLibrary {
        val game = games[0]
        val editor = queueGenreEditor(store, game)
        val before = editor.state.value
        val all = GenreWords.IDS.sorted()
        val lying = FlowLying(reported = 1, offered = all + List(500) { "racing" })
        assertEquals(LibraryGenreEdit.Refused(LibraryGenreFailure.INVALID), editor.edit(lying))
        assertTrue("${lying.visits}", lying.visits <= all.size + 1)
        assertEquals(before, editor.state.value)
        assertNull(editor.lastTicket)
        assertEquals(FLOW_NO_ROWS, flowRows(store, game.id))
    }

    @Test fun anExplicitEmptyChoiceIsStoredAndStillCountsAsMissingForSearch() = withQueueGenreLibrary {
        val game = games[0]
        val editor = queueGenreEditor(store, game)
        editor.edit(emptyList())
        queueGenreSettle(editor)
        assertEquals(1L, flowShaped<List<*>>(flowRows(store, game.id)[0])[0])
        assertEquals(listOf(emptyList<String>(), emptyList<String>()), queueGenreLook(editor.state.value).take(2))
        val read = flowReady(store)
        assertEquals(emptySet<String>(), flowGenresOf(read, game))
        val query = SearchInterpreter.parse(racingGames, read.games.map { it.title })
        assertEquals("no game has a genre of its own", Coverage.Counted(eligible = games.size, missing = games.size),
            GenreSearchCoverage.of(query, read.games))
    }

    @Test fun aResetIsAPositiveTombstoneAfterReopening() = withQueueGenreLibrary {
        val game = games[0]
        val editor = queueGenreEditor(store, game)
        editor.edit(listOf("racing"))
        queueGenreSettle(editor)
        editor.edit(null)
        val reset = flowShaped<UserGenreWrite.Durable>(queueGenreSettle(editor))
        assertEquals(listOf(null, null, true, reset.revision, KEPT, null), queueGenreLook(editor.state.value))
        queueGenreReopen(this) { reopened ->
            val again = flowShaped<LibraryGenreOpen.Opened>(LibraryGenreEditor.forTesting(reopened, game.id, game.link,
                QUEUE_GENRE_EDITOR)).editor
            assertEquals(listOf(null, null, true, reset.revision, KEPT, null), queueGenreLook(again.state.value))
            again.close()
        }
    }

    @Test fun twoGamesKeepIndependentState() = withQueueGenreLibrary {
        val (first, second) = games
        val a = queueGenreEditor(store, first)
        val b = queueGenreEditor(store, second)
        a.edit(listOf("racing"))
        b.edit(listOf("puzzle"))
        queueGenreSettle(a)
        queueGenreSettle(b)
        assertEquals(listOf("racing"), a.state.value.durable)
        assertEquals(listOf("puzzle"), b.state.value.durable)
        assertEquals(listOf("racing"), flowRows(store, first.id)[1])
        assertEquals(listOf("puzzle"), flowRows(store, second.id)[1])
        assertNotEquals(a.state.value.durableRevision, b.state.value.durableRevision)
    }

    @Test fun nothingIsInferredFromTitlesOrProviders() = withQueueGenreLibrary {
        val read = flowReady(store)
        for (game in games) {
            val view = queueGenreEditor(store, game).state.value
            assertEquals(listOf(null, null, false, 0L, KEPT, null), queueGenreLook(view))
            assertEquals(emptySet<String>(), flowGenresOf(read, game))
        }
        assertEquals(emptyList<String>(), flowMatches(read, racingGames))
    }

    @Test fun recoveryRetiresTheOldScopeWithoutReplayingAnything() = withQueueGenreLibrary {
        val game = games[0]
        val old = queueGenreEditor(store, game)
        store.inspectRecovery()
        store.cancelRecoveryInspection()
        assertEquals(LibraryGenreEdit.Refused(LibraryGenreFailure.CLOSED), old.edit(listOf("racing")))
        assertEquals(LibraryGenreFailure.CLOSED, old.state.value.failure)
        assertEquals(FLOW_NO_ROWS, flowRows(store, game.id))
        val fresh = queueGenreEditor(store, game)
        fresh.edit(listOf("puzzle"))
        assertTrue(queueGenreSettle(fresh) is UserGenreWrite.Durable)
        assertEquals(listOf("puzzle"), flowRows(store, game.id)[1])
    }

    @Test fun anEditAcceptedBeforeCloseIsWhatANewHandleOpens() = withQueueGenreLibrary {
        val game = games[0]
        val editor = queueGenreEditor(store, game)
        queueGenreHolding(store) {
            editor.edit(listOf("shooter"))
            editor.close()
        }
        val durable = flowShaped<UserGenreWrite.Durable>(queueGenreSettle(editor))
        val fresh = queueGenreEditor(store, game)
        assertEquals(listOf(listOf("shooter"), listOf("shooter"), true, durable.revision, KEPT, null),
            queueGenreLook(fresh.state.value))
    }
}
