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
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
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
 * The store-owned genre edit queue (baseline 134; INV-08/09/89–96/166/332): each accepted edit is frozen before
 * admission, runs once on the store's one shared foreground worker within its 128-item bound, and is finished only by
 * its actual commit, refusal or error. Waiters and callers can stop waiting without cancelling accepted work; a
 * predecessor's actual revision is used only when it really committed, and nothing is guessed from a stored value.
 * Uniquely named disposable synthetic libraries only.
 */
@RunWith(AndroidJUnit4::class)
class UserGenreQueueTest {
    @AfterEach fun resetProbe() = flowResetProbe()

    @Test fun theQueueRunsOnTheStoresOneSharedScheduler() = withQueueGenreLibrary {
        val queue = store.genreEdits()
        assertSame(store.edits().scheduler, queue.scheduler)
        assertSame("cached on the store", queue, store.genreEdits())
        assertEquals(0, queue.activeCount())
    }

    @Test fun anAcceptedEditIsPendingBeforeItsTransactionBegins() = withQueueGenreLibrary {
        val game = games[0]
        val scope = queueGenreScope(store, game)
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val queue = queueGenrePausedQueue(store, entered, release)
        // The gate is always opened, so a failing assertion can never leave the shared worker waiting at close.
        val ticket = try {
            queueGenreAccepted(queue.submit(scope.plan(queueGenreOp(1), At(0), listOf("racing")))).also { ticket ->
                entered.await()
                assertEquals(UserGenreTicketState.Pending, ticket.current.value)
                assertNull(ticket.outcome)
                assertEquals(FLOW_NO_ROWS, flowRows(store, game.id))
                assertEquals(1, queue.activeCount())
            }
        } finally { release.complete(Unit) }
        assertTrue(queueGenreWrite(ticket) is UserGenreWrite.Durable)
        assertEquals(0, queue.activeCount())
    }

    @Test fun anAcceptedEditWritesActualRows() = withQueueGenreLibrary {
        val game = games[0]
        val scope = queueGenreScope(store, game)
        val ticket = queueGenreAccepted(store.genreEdits()
            .submit(scope.plan(queueGenreOp(1), At(0), listOf("racing"))))
        val durable = flowShaped<UserGenreWrite.Durable>(queueGenreWrite(ticket))
        val rows = flowRows(store, game.id)
        assertEquals(listOf(1L, 1L, game.link, durable.revision, QUEUE_GENRE_AT), rows[0])
        assertEquals(listOf("racing"), rows[1])
        assertEquals(1L, rows[2])
    }

    @Test fun aResetIsStoredAsAPositiveTombstone() = withQueueGenreLibrary {
        val game = games[0]
        val scope = queueGenreScope(store, game)
        val queue = store.genreEdits()
        val first = queueGenreDurable(queue, scope, queueGenreOp(1), At(0), listOf("racing"))
        val reset = queueGenreDurable(queue, scope, queueGenreOp(2), At(first.revision), null)
        assertTrue(reset.revision > first.revision)
        assertEquals(flowChoice(null, reset.revision, game.link, QUEUE_GENRE_AT),
            UserGameGenres.forStore(store).read(game.id))
        assertEquals(0L, flowShaped<List<*>>(flowRows(store, game.id)[0])[0])
    }

    @Test fun anExplicitEmptyChoiceIsStoredPresent() = withQueueGenreLibrary {
        val game = games[0]
        val scope = queueGenreScope(store, game)
        val durable = queueGenreDurable(store.genreEdits(), scope, queueGenreOp(1), At(0), emptyList())
        assertEquals(flowChoice(emptyList(), durable.revision, game.link, QUEUE_GENRE_AT),
            UserGameGenres.forStore(store).read(game.id))
        assertEquals(1L, flowShaped<List<*>>(flowRows(store, game.id)[0])[0])
    }

    @Test fun severalGenresAreStoredSorted() = withQueueGenreLibrary {
        val game = games[0]
        val scope = queueGenreScope(store, game)
        val durable = queueGenreDurable(store.genreEdits(), scope, queueGenreOp(1), At(0),
            listOf("shooter", "action", "puzzle"))
        assertEquals(flowChoice(listOf("action", "puzzle", "shooter"), durable.revision, game.link, QUEUE_GENRE_AT),
            UserGameGenres.forStore(store).read(game.id))
    }

    @Test fun anExactRetryReplaysItsReceiptWithoutWritingAgain() = withQueueGenreLibrary {
        val game = games[0]
        val scope = queueGenreScope(store, game)
        val queue = store.genreEdits()
        val first = queueGenreAccepted(queue.submit(scope.plan(queueGenreOp(1), At(0), listOf("racing"))))
        val durable = queueGenreWrite(first)
        val request = checkNotNull(first.outcome?.request)
        val meta = flowMeta(store)
        val rows = flowRows(store, game.id)
        val retried = queueGenreAccepted(queue.retry(request, QUEUE_GENRE_EDITOR))
        assertEquals(durable, queueGenreWrite(retried))
        assertEquals("no new revision or receipt", meta, flowMeta(store))
        assertEquals(rows, flowRows(store, game.id))
        assertEquals(request, retried.outcome?.request)
    }

    @Test fun aNewOperationWithTheSameValueGetsItsOwnReceipt() = withQueueGenreLibrary {
        val game = games[0]
        val scope = queueGenreScope(store, game)
        val queue = store.genreEdits()
        val first = queueGenreDurable(queue, scope, queueGenreOp(1), At(0), listOf("racing"))
        val second = queueGenreAccepted(queue.submit(scope.plan(queueGenreOp(2), At(first.revision),
            listOf("racing"))))
        val durable = flowShaped<UserGenreWrite.Durable>(queueGenreWrite(second))
        assertTrue(durable.revision > first.revision)
        assertEquals(durable, UserGameGenres.forStore(store).receipt(checkNotNull(second.outcome?.request)))
        assertEquals(2L, flowRows(store, game.id)[2])
    }

    @Test fun aStaleExpectedRevisionConflicts() = withQueueGenreLibrary {
        val game = games[0]
        val scope = queueGenreScope(store, game)
        val queue = store.genreEdits()
        val first = queueGenreDurable(queue, scope, queueGenreOp(1), At(0), listOf("racing"))
        val rows = flowRows(store, game.id)
        val stale = queueGenreAccepted(queue.submit(scope.plan(queueGenreOp(2), At(0), listOf("puzzle"))))
        assertEquals(UserGenreWrite.Conflict(first.revision), queueGenreWrite(stale))
        assertEquals(rows, flowRows(store, game.id))
    }

    @Test fun twoWritersFromOneRevisionHaveOneWinner() = withQueueGenreLibrary {
        val game = games[0]
        val scope = queueGenreScope(store, game)
        val queue = store.genreEdits()
        val (left, right) = queueGenreHolding(store) {
            listOf(queueGenreOp(1) to "racing", queueGenreOp(2) to "puzzle").map { (op, id) ->
                queueGenreAccepted(queue.submit(scope.plan(op, At(0), listOf(id))))
            }
        }
        val winner = flowShaped<UserGenreWrite.Durable>(queueGenreWrite(left))
        assertEquals("FIFO: the first accepted wins", UserGenreWrite.Conflict(winner.revision), queueGenreWrite(right))
        assertEquals(flowChoice(listOf("racing"), winner.revision, game.link, QUEUE_GENRE_AT),
            UserGameGenres.forStore(store).read(game.id))
    }

    @Test fun anAfterDependencyUsesItsPredecessorsActualRevision() = withQueueGenreLibrary {
        val game = games[0]
        val scope = queueGenreScope(store, game)
        val queue = store.genreEdits()
        val (first, second) = queueGenreHolding(store) {
            val first = queueGenreAccepted(queue.submit(scope.plan(queueGenreOp(1), At(0),
                listOf("racing"))))
            first to queueGenreAccepted(queue.submit(scope.plan(queueGenreOp(2), After(first),
                listOf("puzzle"))))
        }
        val firstDurable = flowShaped<UserGenreWrite.Durable>(queueGenreWrite(first))
        val secondDurable = flowShaped<UserGenreWrite.Durable>(queueGenreWrite(second))
        assertEquals(firstDurable.revision, second.outcome?.request?.expectedGenreRevision)
        assertTrue(secondDurable.revision > firstDurable.revision)
        assertEquals(flowChoice(listOf("puzzle"), secondDurable.revision, game.link, QUEUE_GENRE_AT),
            UserGameGenres.forStore(store).read(game.id))
    }

    @Test fun aDependencyOnAnotherQueuesTicketIsRefused() = withQueueGenreLibrary {
        val game = games[0]
        val scope = queueGenreScope(store, game)
        val other = queueGenrePausedQueue(store, CompletableDeferred(Unit), CompletableDeferred(Unit))
        val foreign = queueGenreAccepted(other.submit(scope.plan(queueGenreOp(1), At(0), listOf("racing"))))
        queueGenreWrite(foreign)
        val rows = flowRows(store, game.id)
        assertEquals(UserGenreAdmission.Rejected(UserGenreQueueRefusal.Dependency), store.genreEdits()
            .submit(scope.plan(queueGenreOp(2), After(foreign), listOf("puzzle"))))
        assertEquals(rows, flowRows(store, game.id))
    }

    @Test fun aDependencyOnAnotherGamesTicketIsRefused() = withQueueGenreLibrary {
        val (first, second) = games
        val queue = store.genreEdits()
        val ticket = queueGenreAccepted(queue.submit(queueGenrePlan(store, first, queueGenreOp(1), At(0),
            listOf("racing"))))
        queueGenreWrite(ticket)
        assertEquals(UserGenreAdmission.Rejected(UserGenreQueueRefusal.Dependency),
            queue.submit(queueGenrePlan(store, second, queueGenreOp(2), After(ticket), listOf("puzzle"))))
        assertEquals(FLOW_NO_ROWS, flowRows(store, second.id))
    }

    @Test fun aDependencyAcrossIdentityLinksIsRefused() = withQueueGenreLibrary {
        val game = games[0]
        val scope = queueGenreScope(store, game)
        val queue = store.genreEdits()
        val ticket = queueGenreAccepted(queue.submit(scope.plan(queueGenreOp(1), At(0), listOf("racing"))))
        queueGenreWrite(ticket)
        assertEquals(UserGenreAdmission.Rejected(UserGenreQueueRefusal.Dependency),
            queue.submit(scope.plan(queueGenreOp(2), After(ticket), listOf("puzzle"), link = game.link + 1)))
        assertEquals(UserGenreAdmission.Rejected(UserGenreQueueRefusal.Dependency), queue.submit(
            scope.plan(queueGenreOp(3), After(ticket), listOf("puzzle"), editor = UUID.randomUUID())))
    }

    @Test fun aDependencyAcrossGenerationsOrEpochsIsRefused() = withQueueGenreLibrary {
        val game = games[0]
        val scope = queueGenreScope(store, game)
        val queue = store.genreEdits()
        val ticket = queueGenreAccepted(queue.submit(scope.plan(queueGenreOp(1), At(0), listOf("racing"))))
        queueGenreWrite(ticket)
        val plan = scope.plan(queueGenreOp(2), After(ticket), listOf("puzzle"))
        assertEquals(UserGenreAdmission.Rejected(UserGenreQueueRefusal.Dependency),
            queue.submit(plan.copy(generation = FLOW_OTHER_GENERATION)))
        assertEquals(UserGenreAdmission.Rejected(UserGenreQueueRefusal.Dependency),
            queue.submit(plan.copy(epoch = plan.epoch + 1)))
        assertEquals(1, flowShaped<List<*>>(flowRows(store, game.id)[1]).size)
    }

    @Test fun aConflictedPredecessorIsNeverGuessed() = withQueueGenreLibrary {
        val game = games[0]
        val scope = queueGenreScope(store, game)
        val queue = store.genreEdits()
        val base = queueGenreDurable(queue, scope, queueGenreOp(1), At(0), listOf("racing"))
        val (stale, dependent) = queueGenreHolding(store) {
            val stale = queueGenreAccepted(queue.submit(scope.plan(queueGenreOp(2), At(0),
                listOf("puzzle"))))
            stale to queueGenreAccepted(queue.submit(scope.plan(queueGenreOp(3), After(stale),
                listOf("music"))))
        }
        assertEquals(UserGenreWrite.Conflict(base.revision), queueGenreWrite(stale))
        assertEquals(UserGenreQueueResult.PredecessorFailed(queueGenreOp(2)), dependent.await().result)
        assertNull("nothing was asked of the store", dependent.outcome?.request)
        assertEquals(flowChoice(listOf("racing"), base.revision, game.link, QUEUE_GENRE_AT),
            UserGameGenres.forStore(store).read(game.id))
    }

    @Test fun anUnknownPredecessorIsNeverGuessedEvenIfItCommitted() = withQueueGenreLibrary {
        val game = games[0]
        val scope = queueGenreScope(store, game)
        val queue = store.genreEdits()
        flowFailAt(TransactionStep.AfterCommitBeforeReply, FLOW_LOST_REPLY)
        val (lost, dependent) = queueGenreHolding(store) {
            val lost = queueGenreAccepted(queue.submit(scope.plan(queueGenreOp(1), At(0),
                listOf("racing"))))
            lost to queueGenreAccepted(queue.submit(scope.plan(queueGenreOp(2), After(lost),
                listOf("puzzle"))))
        }
        assertEquals(UserGenreQueueResult.Unknown, lost.await().result)
        assertEquals(UserGenreQueueResult.PredecessorFailed(queueGenreOp(1)), dependent.await().result)
        flowResetProbe()
        val receipt = flowShaped<UserGenreWrite.Durable>(UserGameGenres.forStore(store)
            .receipt(checkNotNull(lost.outcome?.request)))
        assertEquals("only the lost write is stored", flowChoice(listOf("racing"), receipt.revision, game.link,
            QUEUE_GENRE_AT), UserGameGenres.forStore(store).read(game.id))
    }

    @Test fun aFailureBeforeCommitRollsBackAsUnknown() = withQueueGenreLibrary {
        val game = games[0]
        val scope = queueGenreScope(store, game)
        val meta = flowMeta(store)
        flowFailAt(TransactionStep.BeforeCommit, "queue fault before commit")
        val ticket = queueGenreAccepted(store.genreEdits()
            .submit(scope.plan(queueGenreOp(1), At(0), listOf("racing"))))
        assertEquals(UserGenreQueueResult.Unknown, ticket.await().result)
        flowResetProbe()
        assertFlowNothingWritten(store, game, checkNotNull(ticket.outcome?.request), meta)
    }

    @Test fun aLostReplyIsRepairedOnlyByItsActualReceipt() = withQueueGenreLibrary {
        val game = games[0]
        val scope = queueGenreScope(store, game)
        flowFailAt(TransactionStep.AfterCommitBeforeReply, FLOW_LOST_REPLY)
        val ticket = queueGenreAccepted(store.genreEdits()
            .submit(scope.plan(queueGenreOp(1), At(0), listOf("racing"))))
        assertEquals(UserGenreQueueResult.Unknown, ticket.await().result)
        flowResetProbe()
        val request = checkNotNull(ticket.outcome?.request)
        val receipt = flowShaped<UserGenreWrite.Durable>(store.genreEdits().receipt(request))
        assertEquals(flowChoice(listOf("racing"), receipt.revision, game.link, QUEUE_GENRE_AT),
            store.genreEdits().read(game.id))
        assertNull(store.genreEdits().receipt(request.copy(genreIds = listOf("puzzle"))))
    }

    @Test fun anAlteredRetryOfTheSameOperationIsRefused() = withQueueGenreLibrary {
        val game = games[0]
        val scope = queueGenreScope(store, game)
        val queue = store.genreEdits()
        val first = queueGenreAccepted(queue.submit(scope.plan(queueGenreOp(1), At(0), listOf("racing"))))
        val durable = queueGenreWrite(first)
        val request = checkNotNull(first.outcome?.request)
        val altered = queueGenreAccepted(queue.retry(request.copy(genreIds = listOf("puzzle")), QUEUE_GENRE_EDITOR))
        assertEquals(UserGenreWrite.OperationIdReused, queueGenreWrite(altered))
        val later = queueGenreAccepted(queue.retry(request.copy(committedAtMillis = QUEUE_GENRE_AT + 1),
            QUEUE_GENRE_EDITOR))
        assertEquals(UserGenreWrite.OperationIdReused, queueGenreWrite(later))
        assertEquals(flowChoice(listOf("racing"), flowShaped<UserGenreWrite.Durable>(durable).revision, game.link,
            QUEUE_GENRE_AT), store.genreEdits().read(game.id))
    }

    @Test fun anOldReceiptAfterALaterEditNeverRewritesIt() = withQueueGenreLibrary {
        val game = games[0]
        val scope = queueGenreScope(store, game)
        val queue = store.genreEdits()
        val first = queueGenreAccepted(queue.submit(scope.plan(queueGenreOp(1), At(0), listOf("racing"))))
        val firstDurable = flowShaped<UserGenreWrite.Durable>(queueGenreWrite(first))
        val later = queueGenreDurable(queue, scope, queueGenreOp(2), At(firstDurable.revision), listOf("puzzle"))
        val replay = queueGenreAccepted(queue.retry(checkNotNull(first.outcome?.request), QUEUE_GENRE_EDITOR))
        assertEquals(firstDurable, queueGenreWrite(replay))
        assertEquals(flowChoice(listOf("puzzle"), later.revision, game.link, QUEUE_GENRE_AT), queue.read(game.id))
    }

    @Test fun cancellingAWaiterNeverCancelsAnAcceptedWrite() = withQueueGenreLibrary {
        val game = games[0]
        val scope = queueGenreScope(store, game)
        val queue = store.genreEdits()
        val ticket = queueGenreHolding(store) {
            val ticket = queueGenreAccepted(queue.submit(scope.plan(queueGenreOp(1), At(0),
                listOf("racing"))))
            supervisorScope {
                val waiter = launch(Dispatchers.Default, CoroutineStart.UNDISPATCHED) { ticket.await() }
                waiter.cancel()
                waiter.join()
                assertTrue(waiter.isCancelled)
            }
            ticket
        }
        val durable = flowShaped<UserGenreWrite.Durable>(queueGenreWrite(ticket))
        assertEquals(flowChoice(listOf("racing"), durable.revision, game.link, QUEUE_GENRE_AT), queue.read(game.id))
    }

    @Test fun aCallerCancelledBeforeAdmissionWritesNothing() = withQueueGenreLibrary {
        val game = games[0]
        val scope = queueGenreScope(store, game)
        val queue = store.genreEdits()
        val meta = flowMeta(store)
        val plan = scope.plan(queueGenreOp(1), At(0), listOf("racing"))
        val thrown = supervisorScope {
            val caller = async(Dispatchers.Default) { coroutineContext.cancel(); queue.submit(plan) }
            runCatching { caller.await() }.exceptionOrNull()
        }
        assertTrue("$thrown", thrown is CancellationException)
        assertEquals(0, queue.activeCount())
        assertEquals(0, queue.scheduler.load().foreground)
        assertEquals(FLOW_NO_ROWS, flowRows(store, game.id))
        assertEquals(meta, flowMeta(store))
        // A caller cancelled while its own collection is being frozen is refused at the admission decision.
        queueGenreHolding(store) {
            val during = supervisorScope {
                val caller = async(Dispatchers.Default) {
                    val self = coroutineContext.job
                    queue.submit(scope.plan(queueGenreOp(2), At(0), QueueGenreCancelling(listOf("racing")) {
                        self.cancel()
                    }))
                }
                runCatching { caller.await() }.exceptionOrNull()
            }
            assertTrue("$during", during is CancellationException)
            assertEquals(0, queue.activeCount())
            assertEquals(0, queue.scheduler.load().foreground)
        }
        val (rows, after) = queueGenreAfterEverything(store, game.id)
        assertEquals(FLOW_NO_ROWS, rows)
        assertEquals("no revision or receipt, even after the worker ran everything", meta, after)
        assertNull(queue.receipt(UserGenreRequest(scope.generation, scope.epoch, queueGenreOp(2), game.id, game.link,
            0, GenreWords.VERSION, listOf("racing"), QUEUE_GENRE_AT)))
    }

    @Test fun closingTheSharedStoreDrainsAcceptedWork() = withQueueGenreLibrary {
        val game = games[0]
        val scope = queueGenreScope(store, game)
        val queue = store.genreEdits()
        val (ticket, closing) = queueGenreHolding(store) {
            val ticket = queueGenreAccepted(queue.submit(scope.plan(queueGenreOp(1), At(0),
                listOf("racing"))))
            ticket to async(Dispatchers.Default) { store.close() }
        }
        closing.await()
        val durable = flowShaped<UserGenreWrite.Durable>(queueGenreWrite(ticket))
        queueGenreReopen(this) { reopened ->
            assertEquals(flowChoice(listOf("racing"), durable.revision, game.link, QUEUE_GENRE_AT),
                UserGameGenres.forStore(reopened).read(game.id))
        }
    }

    @Test fun aClosedQueueRefusesNewWork() = withQueueGenreLibrary {
        val game = games[0]
        val scope = queueGenreScope(store, game)
        val queue = store.genreEdits()
        val plan = scope.plan(queueGenreOp(1), At(0), listOf("racing"))
        store.close()
        assertEquals(UserGenreAdmission.Rejected(UserGenreQueueRefusal.Closed), queue.submit(plan))
        assertEquals(0, queue.activeCount())
        queueGenreReopen(this) { reopened -> assertEquals(FLOW_NO_ROWS, flowRows(reopened, game.id)) }
    }

    @Test fun theSharedWorkerAdmitsAtMost128() = withQueueGenreLibrary {
        val game = games[0]
        val scope = queueGenreScope(store, game)
        val queue = store.genreEdits()
        val (tickets, refused, load) = queueGenreHolding(store) {
            var previous: UserGenreTicket? = null
            val tickets = (1..128).map { n ->
                val expected = previous?.let { After(it) } ?: At(0)
                queueGenreAccepted(queue.submit(scope.plan(queueGenreOp(n), expected,
                    listOf(if (n % 2 == 0) "racing" else "puzzle")))).also { previous = it }
            }
            Triple(tickets, queue.submit(scope.plan(queueGenreOp(129), At(0), listOf("music"))),
                queue.scheduler.load())
        }
        assertEquals(UserGenreAdmission.Rejected(UserGenreQueueRefusal.Busy), refused)
        assertEquals(128, load.foreground)
        assertEquals(128, tickets.size)
        val revisions = tickets.map { flowShaped<UserGenreWrite.Durable>(queueGenreWrite(it)).revision }
        assertEquals(revisions.sorted(), revisions)
        assertEquals(128, revisions.toSet().size)
        assertEquals(0, queue.activeCount())
        assertEquals(0, queue.scheduler.load().foreground)
    }

    @Test fun changingTheCallersListAfterAdmissionChangesNothing() = withQueueGenreLibrary {
        val game = games[0]
        val scope = queueGenreScope(store, game)
        val ids = mutableListOf("racing", "puzzle")
        val queue = store.genreEdits()
        val ticket = queueGenreHolding(store) {
            queueGenreAccepted(queue.submit(scope.plan(queueGenreOp(1), At(0), ids))).also {
                ids.clear(); ids += "music"
            }
        }
        assertEquals(listOf("puzzle", "racing"), ticket.desired)
        val durable = flowShaped<UserGenreWrite.Durable>(queueGenreWrite(ticket))
        assertEquals(flowChoice(listOf("puzzle", "racing"), durable.revision, game.link, QUEUE_GENRE_AT),
            queue.read(game.id))
    }

    @Test fun anUnderstatedOversizedListIsRefusedWithinBounds() = withQueueGenreLibrary {
        val game = games[0]
        val scope = queueGenreScope(store, game)
        val all = GenreWords.IDS.sorted()
        val lying = FlowLying(reported = 1, offered = all + List(500) { "racing" })
        val queue = store.genreEdits()
        assertEquals(UserGenreAdmission.Rejected(UserGenreQueueRefusal.Invalid),
            queue.submit(scope.plan(queueGenreOp(1), At(0), lying)))
        assertTrue("${lying.visits}", lying.visits <= all.size + 1)
        assertEquals(0, queue.scheduler.load().foreground)
        assertEquals(FLOW_NO_ROWS, flowRows(store, game.id))
    }

    @Test fun anotherCatalogOrUnknownIdsAreRefusedBeforeAdmission() = withQueueGenreLibrary {
        val game = games[0]
        val scope = queueGenreScope(store, game)
        val queue = store.genreEdits()
        val meta = flowMeta(store)
        val refusals = listOf(scope.plan(queueGenreOp(1), At(0), listOf("racing"),
            catalog = GenreWords.VERSION + 1), scope.plan(queueGenreOp(2), At(0), listOf("Racing")),
            scope.plan(queueGenreOp(3), At(0), listOf("racing", "racing")),
            scope.plan(queueGenreOp(4), At(-1), listOf("racing")))
        for (plan in refusals) {
            assertEquals("${plan.operationId}", UserGenreAdmission.Rejected(UserGenreQueueRefusal.Invalid),
                queue.submit(plan))
        }
        assertEquals(FLOW_NO_ROWS, flowRows(store, game.id))
        assertEquals(meta, flowMeta(store))
    }

    @Test fun theStoresIdentityRefusalIsReportedAsIs() = withQueueGenreLibrary {
        val game = games[0]
        val scope = queueGenreScope(store, game)
        val ticket = queueGenreAccepted(store.genreEdits().submit(scope.plan(queueGenreOp(1), At(0),
            listOf("racing"), link = game.link + 1)))
        assertEquals(UserGenreWrite.IdentityChanged, queueGenreWrite(ticket))
        val stranger = game.copy(id = UUID.randomUUID())
        val unknown = queueGenreAccepted(store.genreEdits().submit(queueGenrePlan(store, stranger, queueGenreOp(2),
            At(0), listOf("racing"))))
        assertEquals(UserGenreWrite.IdentityChanged, queueGenreWrite(unknown))
        assertEquals(FLOW_NO_ROWS, flowRows(store, game.id))
    }

    @Test fun settingsEditsAndGenreEditsShareTheWorkerFairly() = withQueueGenreLibrary {
        val game = games[0]
        val scope = queueGenreScope(store, game)
        val edits = store.edits()
        val genres = store.genreEdits()
        val navigation = store.checkpoints()
        val snapshot = store.snapshot()
        val slot = NavigationSlot(UUID.randomUUID(), NavigationSurface.Primary, CheckpointKind.Manual)
        val handle = flowShaped<NavigationOpen.Opened>(navigation.open(slot, UUID.randomUUID())).handle
        val read = handle.current.value.snapshot
        val place = NavigationCodec.encode(PaneNavigation(ManualLocation(NavigationToken("intro.home"), 1,
            "queue genre fair")))
        val (setting, genre, checkpoint) = queueGenreHolding(store) {
            val setting = flowShaped<EditAdmission.Accepted>(edits.submit(EditPlan(snapshot.generation, snapshot.epoch,
                queueGenreOp(1), UUID.randomUUID(), SettingKey.ManualFollow.owner,
                listOf(PlannedField(SettingKey.ManualFollow, RevisionCondition.At(0), true))))).ticket
            val genre = queueGenreAccepted(genres.submit(scope.plan(queueGenreOp(2), At(0),
                listOf("racing"))))
            val checkpoint = flowShaped<NavigationAdmission.Accepted>(navigation.submit(handle,
                NavigationPlan(read.status.generation, read.status.epoch, queueGenreOp(3),
                    NavigationRevision.At(read.revision ?: 0), place))).ticket
            assertEquals(2, genres.scheduler.load().foreground)
            assertEquals("the navigation lane holds its own checkpoint", 1, genres.scheduler.load().pendingCheckpoints)
            Triple(setting, genre, checkpoint)
        }
        assertTrue("${setting.await().result}", setting.await().result is EditResult.Durable)
        assertTrue(queueGenreWrite(genre) is UserGenreWrite.Durable)
        assertEquals(FieldValue.BooleanValue(true), store.snapshot().fields.getValue(SettingKey.ManualFollow).value)
        val saved = checkpoint.await()
        val durable = flowShaped<NavigationResult.Durable>(saved.result)
        assertEquals(queueGenreOp(3), durable.operationId)
        val stored = store.navigation(slot)
        assertEquals(durable.revision, stored.revision)
        val decoded = flowShaped<PaneNavigation>(flowShaped<NavigationDecoded.State>(stored.decoded).value)
        assertEquals("queue genre fair", flowShaped<ManualLocation>(decoded.current).query)
        val replay = flowShaped<NavigationAdmission.Accepted>(navigation.retry(handle, checkNotNull(saved.command)))
        assertEquals("the exact command replays its receipt", durable, replay.ticket.await().result)
        assertEquals(durable.revision, store.navigation(slot).revision)
        assertNull(navigation.release(handle))
        assertEquals(0, genres.scheduler.load().foreground)
        assertEquals(0, genres.scheduler.load().pendingCheckpoints)
    }

    @Test fun aFinishedTicketKeepsNoAncestryAndItsReceiptStaysUsable() = withQueueGenreLibrary {
        val game = games[0]
        val scope = queueGenreScope(store, game)
        val queue = store.genreEdits()
        val (first, second) = queueGenreHolding(store) {
            val first = queueGenreAccepted(queue.submit(scope.plan(queueGenreOp(1), At(0),
                listOf("racing"))))
            first to queueGenreAccepted(queue.submit(scope.plan(queueGenreOp(2), After(first),
                listOf("puzzle"))))
        }
        val durable = flowShaped<UserGenreWrite.Durable>(queueGenreWrite(second))
        queueGenreWrite(first)
        assertEquals(0, queue.activeCount())
        val ancestry = UserGenreTicket::class.java.declaredFields
            .filter {
                UserGenreTicket::class.java.isAssignableFrom(it.type) ||
                    GenreRevisionCondition::class.java.isAssignableFrom(it.type)
            }
        assertEquals("a ticket holds no other ticket", emptyList<Any>(), ancestry)
        assertEquals(durable, queue.receipt(checkNotNull(second.outcome?.request)))
        assertNotEquals(first.operationId, second.operationId)
    }
}
