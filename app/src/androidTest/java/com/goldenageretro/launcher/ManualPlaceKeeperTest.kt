/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.ManualSearchHarness.Companion.FACTS
import com.goldenageretro.launcher.ManualSearchHarness.Companion.WAIT_MS
import com.goldenageretro.persistence.ManualCurrency
import com.goldenageretro.persistence.ManualKeepAdmission
import com.goldenageretro.persistence.ManualKeepResult
import com.goldenageretro.persistence.ManualKeepTicket
import com.goldenageretro.persistence.ManualPlace
import com.goldenageretro.persistence.ManualPlaces
import com.goldenageretro.persistence.ManualPlacesOpen
import com.goldenageretro.persistence.ManualRestored
import java.io.IOException
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The keeper itself on the real facade and store (baseline 178C1; INV-89/90/91): each case has its own fixed slot,
 * reused across runs and started from a place kept through the facade. Ticket results are held at gates so the order
 * of events is fixed: the newest intent owns the status from admission; a newest place the store cannot hold never
 * hears an older Kept; revisions never wrap; and an attempt whose session was replaced while it waited reports
 * nothing, while the newest intent is written again through the current session. Every write and read is the store's.
 * Baseline 178C2 adds the store's operational failures injected at one boundary each (after a ticket's wait, at the
 * open, at a restore's open): the intent ends visibly, an older one never changes a newer status, and the next place
 * is still kept; a cancellation is not reported as a failure, and the ended keeper refuses visibly. Every gate, keeper
 * and slot is owned by [ManualFixtures] and ended after the case. Baseline 536 adds case 12: a restore while the
 * keeper's newest place is still on its way answers that place, never the older one the store holds (INV-91).
 */
@RunWith(AndroidJUnit4::class)
class ManualPlaceKeeperTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val fixtures = ManualFixtures(context)

    @After fun dispose() = fixtures.dispose()

    /** Holds the [n]th ticket result until released, and tells when that ticket reached its wait. */
    private inner class Gates(count: Int) {
        val reached = List(count) { CompletableDeferred<ManualKeepTicket>() }
        val release = List(count) { fixtures.gate() }
        private val calls = AtomicInteger()
        suspend fun await(ticket: ManualKeepTicket): ManualKeepResult {
            val call = calls.getAndIncrement()
            reached.getOrNull(call)?.complete(ticket)
            release.getOrNull(call)?.await()
            return ticket.await()
        }
    }

    /** Holds the [held]th open of the facade (counting from 0), and tells when it is reached. */
    private inner class Opens(private val workspace: UUID, private val held: Int) {
        val reached = CompletableDeferred<Unit>()
        val release = fixtures.gate()
        private val calls = AtomicInteger()
        suspend fun open(): ManualPlacesOpen {
            if (calls.getAndIncrement() == held) {
                reached.complete(Unit)
                release.await()
            }
            return ManualPlaces.open(context, workspace)
        }
    }

    private fun session(workspace: UUID): ManualPlaces = runBlocking {
        (ManualPlaces.open(context, fixtures.slot(workspace)) as ManualPlacesOpen.Opened).places
    }

    /** Sets [workspace]'s place through the facade and proves it kept, so every case starts from a known place. */
    private fun start(workspace: UUID, place: ManualPlace) = runBlocking {
        val admission = session(workspace).keep(place, FACTS, false)
        val result = (admission as ManualKeepAdmission.Accepted).ticket.await()
        assertTrue("prerequisite: the starting place is kept ($result)", result is ManualKeepResult.Kept)
    }

    private fun stored(workspace: UUID): ManualPlace? = runBlocking {
        (session(workspace).restore(FACTS) as? ManualRestored.Place)?.place
    }

    private fun keeper(open: suspend () -> ManualPlacesOpen, gates: Gates, start: Long = 0) =
        fixtures.keeper(open, gates::await, start)

    /** An I/O failure the store could raise, injected at one boundary only. */
    private fun failure() = IOException("injected store failure (baseline 178C2 test)")

    private fun onMain(block: () -> Unit) = instrumentation.runOnMainSync(block)

    private fun <T> within(what: String, block: suspend () -> T): T = runBlocking {
        try { withTimeout(WAIT_MS) { block() } } catch (_: TimeoutCancellationException) {
            throw AssertionError("$what within $WAIT_MS ms")
        }
    }

    private fun status(keeper: ManualPlaceKeeper): ManualKeepStatus {
        var status: ManualKeepStatus? = null
        onMain { status = keeper.keep.value.status }
        return checkNotNull(status)
    }

    // 01
    @Test fun theNewestPlaceOwnsTheStatusFromTheMomentItIsAdmitted() {
        val workspace = ManualSearchHarness.workspace("keeper.01")
        start(workspace, ManualPlace("start"))
        val gates = Gates(1)
        val opens = Opens(workspace, held = 1)
        val keeper = keeper(opens::open, gates)
        onMain { keeper.keep(ManualPlace("older"), FACTS, false) }
        val older = within("the older place reaches its wait") { gates.reached[0].await() }
        assertEquals("the older place is pending", ManualKeepStatus.Pending, status(keeper))
        var admitted: ManualKeepStatus? = null
        onMain {
            keeper.keep(ManualPlace("newer"), FACTS, false)
            admitted = keeper.keep.value.status
        }
        assertEquals("the newer place is queued at once, in the same call", ManualKeepStatus.Queued, admitted)
        gates.release[0].complete(Unit)
        assertTrue("prerequisite: the older place became durable",
            runBlocking { older.await() } is ManualKeepResult.Kept)
        within("the newer place's attempt begins") { opens.reached.await() }
        assertEquals("the older durable keep said nothing: the newer place is still only queued",
            ManualKeepStatus.Queued, status(keeper))
        assertEquals("prerequisite: the store holds the older place meanwhile", "older", stored(workspace)?.query)
        opens.release.complete(Unit)
        within("the newer place is kept") { keeper.keep.first { it.status == ManualKeepStatus.Kept } }
        assertEquals("Kept means the newest place is what the store holds", "newer", stored(workspace)?.query)
    }

    // 02
    @Test fun aNewestPlaceTheStoreCannotHoldNeverHearsAnOlderKept() {
        val workspace = ManualSearchHarness.workspace("keeper.02")
        start(workspace, ManualPlace("start"))
        val gates = Gates(1)
        val opens = Opens(workspace, held = 1)
        val keeper = keeper(opens::open, gates)
        onMain { keeper.keep(ManualPlace("older"), FACTS, false) }
        val older = within("the older place reaches its wait") { gates.reached[0].await() }
        val tooLong = "é".repeat(513)
        onMain { keeper.keep(ManualPlace(tooLong), FACTS, true) }
        gates.release[0].complete(Unit)
        assertTrue("prerequisite: the older place became durable",
            runBlocking { older.await() } is ManualKeepResult.Kept)
        within("the newest place's attempt begins") { opens.reached.await() }
        assertEquals("the older durable keep said nothing", ManualKeepStatus.Queued, status(keeper))
        opens.release.complete(Unit)
        within("the newest place is refused") { keeper.keep.first { it.status == ManualKeepStatus.NotKeepable } }
        assertEquals("it stays not keepable, never Kept", ManualKeepStatus.NotKeepable, status(keeper))
        assertEquals("the store keeps the last place it could hold", "older", stored(workspace)?.query)
    }

    // 03
    @Test fun revisionsNeverWrapAndEveryLaterPlaceIsRefusedVisibly() {
        val workspace = ManualSearchHarness.workspace("keeper.03")
        start(workspace, ManualPlace("start"))
        val keeper = keeper({ ManualPlaces.open(context, workspace) }, Gates(0), start = Long.MAX_VALUE - 1)
        onMain { keeper.keep(ManualPlace("last"), FACTS, false) }
        within("the last revision is kept") { keeper.keep.first { it.status == ManualKeepStatus.Kept } }
        for (query in listOf("past", "further")) {
            var after: ManualKeepStatus? = null
            onMain {
                keeper.keep(ManualPlace(query), FACTS, false)
                after = keeper.keep.value.status
            }
            assertEquals("'$query' is refused at once", ManualKeepStatus.Failed, after)
            assertEquals("'$query' wrote nothing", "last", stored(workspace)?.query)
        }
    }

    // 04
    @Test fun aSessionReplacedWhileTheNewestPlaceWaitedIsNeverReportedAndTheCurrentOneWritesIt() {
        val first = ManualSearchHarness.workspace("keeper.04a")
        val second = ManualSearchHarness.workspace("keeper.04b")
        start(first, ManualPlace("start"))
        start(second, ManualPlace("start"))
        val gates = Gates(2)
        val current = AtomicReference(first)
        val keeper = keeper({ ManualPlaces.open(context, current.get()) }, gates)
        onMain { keeper.keep(ManualPlace("mine"), FACTS, false) }
        within("the place reaches its wait in the first session") { gates.reached[0].await() }
        current.set(second)
        gates.release[0].complete(Unit)
        within("the place is written again through the current session") { gates.reached[1].await() }
        assertEquals("the replaced session's durable keep is not reported", ManualKeepStatus.Pending, status(keeper))
        gates.release[1].complete(Unit)
        within("then it is kept") { keeper.keep.first { it.status == ManualKeepStatus.Kept } }
        assertEquals("the current session holds the place", "mine", stored(second)?.query)
        assertEquals("the replaced session's own durable write was never undone", "mine", stored(first)?.query)
    }

    // 05
    @Test fun aSessionReplacedWhileAnOlderPlaceWaitedWritesOnlyTheNewestThroughTheCurrentOne() {
        val first = ManualSearchHarness.workspace("keeper.05a")
        val second = ManualSearchHarness.workspace("keeper.05b")
        start(first, ManualPlace("start"))
        start(second, ManualPlace("start"))
        val gates = Gates(2)
        val current = AtomicReference(first)
        val keeper = keeper({ ManualPlaces.open(context, current.get()) }, gates)
        onMain { keeper.keep(ManualPlace("older"), FACTS, false) }
        within("the older place reaches its wait") { gates.reached[0].await() }
        current.set(second)
        onMain { keeper.keep(ManualPlace("newer"), FACTS, false) }
        gates.release[0].complete(Unit)
        within("the newer place reaches its wait") { gates.reached[1].await() }
        // The newer ticket was accepted before its wait, so its write may already be stored (October 15, 2026: "newer"
        // was, once on API 30); what must never be there is the older place.
        val seen = stored(second)?.query
        assertTrue("the older place was not written again: $seen", seen == "start" || seen == "newer")
        assertEquals("nothing was reported for the older place", ManualKeepStatus.Pending, status(keeper))
        gates.release[1].complete(Unit)
        within("the newer place is kept") { keeper.keep.first { it.status == ManualKeepStatus.Kept } }
        assertEquals("the current session holds only the newest place", "newer", stored(second)?.query)
        assertEquals("the replaced session keeps what it made durable", "older", stored(first)?.query)
    }

    // 06 (178C2)
    @Test fun anOperationalErrorAfterTheWaitSaysUnknownAndTheNextPlaceIsStillKept() {
        val workspace = ManualSearchHarness.workspace("keeper.06")
        start(workspace, ManualPlace("start"))
        val observations = AtomicInteger()
        val keeper = fixtures.keeper({ ManualPlaces.open(context, workspace) }, observe = { session, ticket ->
            if (observations.getAndIncrement() == 0) throw failure() else session.currency(ticket)
        })
        onMain { keeper.keep(ManualPlace("first"), FACTS, false) }
        within("the first place ends Unknown, never Kept") {
            keeper.keep.first { it.status == ManualKeepStatus.Unknown }
        }
        assertEquals("prerequisite: its write itself was real and stays", "first", stored(workspace)?.query)
        onMain { keeper.keep(ManualPlace("second"), FACTS, false) }
        within("the worker survived: the next place is kept") {
            keeper.keep.first { it.status == ManualKeepStatus.Kept }
        }
        assertEquals("the store holds the next place", "second", stored(workspace)?.query)
    }

    // 07 (178C2)
    @Test fun anOperationalErrorWhileOpeningIsNotKeptAndTheNextPlaceIsStillKept() {
        val workspace = ManualSearchHarness.workspace("keeper.07")
        start(workspace, ManualPlace("start"))
        val opens = AtomicInteger()
        val keeper = fixtures.keeper({
            if (opens.getAndIncrement() == 0) throw failure() else ManualPlaces.open(context, workspace)
        })
        onMain { keeper.keep(ManualPlace("first"), FACTS, false) }
        within("the first place is not kept") { keeper.keep.first { it.status == ManualKeepStatus.Failed } }
        assertEquals("nothing was written for it", "start", stored(workspace)?.query)
        onMain { keeper.keep(ManualPlace("second"), FACTS, false) }
        within("the worker survived: the next place is kept") {
            keeper.keep.first { it.status == ManualKeepStatus.Kept }
        }
        assertEquals("the store holds the next place", "second", stored(workspace)?.query)
    }

    // 08 (178C2)
    @Test fun anOlderPlacesOperationalErrorNeverChangesTheNewerQueuedStatus() {
        val workspace = ManualSearchHarness.workspace("keeper.08")
        start(workspace, ManualPlace("start"))
        val reached = CompletableDeferred<ManualKeepTicket>()
        val release = fixtures.gate()
        val waits = AtomicInteger()
        val opens = Opens(workspace, held = 1)
        val keeper = fixtures.keeper(opens::open, await = { ticket ->
            if (waits.getAndIncrement() == 0) {
                reached.complete(ticket)
                release.await()
                throw failure()
            }
            ticket.await()
        })
        onMain { keeper.keep(ManualPlace("older"), FACTS, false) }
        within("the older place reaches its wait") { reached.await() }
        onMain { keeper.keep(ManualPlace("newer"), FACTS, false) }
        release.complete(Unit)
        within("the newer place's attempt begins") { opens.reached.await() }
        assertEquals("the older place's failure said nothing over the newer place", ManualKeepStatus.Queued,
            status(keeper))
        opens.release.complete(Unit)
        within("the newer place is kept") { keeper.keep.first { it.status == ManualKeepStatus.Kept } }
        assertEquals("the store holds the newer place", "newer", stored(workspace)?.query)
    }

    // 09 (178C2)
    @Test fun aRestoreThatCannotOpenTheStoreIsUnavailableAndWritesNothing() {
        val workspace = ManualSearchHarness.workspace("keeper.09")
        start(workspace, ManualPlace("start"))
        val opens = AtomicInteger()
        val keeper = fixtures.keeper({
            if (opens.getAndIncrement() == 0) throw failure() else ManualPlaces.open(context, workspace)
        })
        assertEquals("the stored place is unknown, never empty", ManualRestored.Unavailable,
            runBlocking { keeper.restore(FACTS) })
        var notice: ManualRestoreNotice? = null
        onMain { notice = keeper.notice.value }
        assertEquals("the reader is told it could not be read", ManualRestoreNotice.Unread, notice)
        assertEquals("nothing was written over it", "start", stored(workspace)?.query)
        onMain { keeper.keep(ManualPlace("mine"), FACTS, false) }
        within("the reader's own newer place is kept") { keeper.keep.first { it.status == ManualKeepStatus.Kept } }
        assertEquals("mine", stored(workspace)?.query)
    }

    // 10 (178C2)
    @Test fun aCancellationIsNotAFailureAndTheEndedKeeperRefusesVisibly() {
        val workspace = ManualSearchHarness.workspace("keeper.10")
        start(workspace, ManualPlace("start"))
        val thrown = CompletableDeferred<Unit>()
        val keeper = fixtures.keeper({ ManualPlaces.open(context, workspace) }, observe = { _, _ ->
            thrown.complete(Unit)
            throw CancellationException("injected cancellation (baseline 178C2 test)")
        })
        onMain { keeper.keep(ManualPlace("first"), FACTS, false) }
        within("the cancellation reaches the worker") { thrown.await() }
        assertEquals("a cancellation is not reported as a failure", ManualKeepStatus.Pending, status(keeper))
        var after: ManualKeepStatus? = null
        onMain {
            keeper.keep(ManualPlace("second"), FACTS, false)
            after = keeper.keep.value.status
        }
        assertEquals("the ended keeper refuses at once, never queues unseen", ManualKeepStatus.Failed, after)
        assertEquals("the first write stays as the store made it", "first", stored(workspace)?.query)
    }

    // 11 (178C2)
    @Test fun anUnknownCurrencyIsNeitherKeptNorRetriedNorRebased() {
        val workspace = ManualSearchHarness.workspace("keeper.11")
        start(workspace, ManualPlace("start"))
        val observations = AtomicInteger()
        val waits = AtomicInteger()
        val keeper = fixtures.keeper({ ManualPlaces.open(context, workspace) }, await = { ticket ->
            waits.incrementAndGet()
            ticket.await()
        }, observe = { session, ticket ->
            if (observations.getAndIncrement() == 0) ManualCurrency.Unavailable else session.currency(ticket)
        })
        onMain { keeper.keep(ManualPlace("first"), FACTS, false) }
        within("an unknown currency says Unknown") { keeper.keep.first { it.status == ManualKeepStatus.Unknown } }
        assertEquals("it was neither retried nor rebased: one wait only", 1, waits.get())
        onMain { keeper.keep(ManualPlace("second"), FACTS, false) }
        within("the next place is kept") { keeper.keep.first { it.status == ManualKeepStatus.Kept } }
        assertEquals("second", stored(workspace)?.query)
    }

    // 12 (536)
    @Test fun aRestoreWhileTheNewestPlaceIsOnItsWayAnswersItNeverTheOlderStoredPlace() {
        val workspace = ManualSearchHarness.workspace("keeper.12")
        start(workspace, ManualPlace("start"))
        val opens = Opens(workspace, held = 0)
        val keeper = keeper(opens::open, Gates(0))
        onMain { keeper.keep(ManualPlace("mine"), FACTS, true) }
        within("the newest place's attempt is held at its open") { opens.reached.await() }
        assertEquals("prerequisite: the store still holds only the older place", "start", stored(workspace)?.query)
        val restored = within("a restore answers while the newest place is still on its way") {
            keeper.restore(FACTS)
        }
        assertEquals("the restore answers the newest place, never the older stored one", "mine",
            (restored as? ManualRestored.Place)?.place?.query)
        opens.release.complete(Unit)
        within("the newest place is kept") { keeper.keep.first { it.status == ManualKeepStatus.Kept } }
        within("nothing is on its way once it is kept") { keeper.onItsWay.first { !it } }
        assertEquals("a restore now reads the store, which holds that place", "mine",
            (within("the store is read") { keeper.restore(FACTS) } as? ManualRestored.Place)?.place?.query)
    }
}
