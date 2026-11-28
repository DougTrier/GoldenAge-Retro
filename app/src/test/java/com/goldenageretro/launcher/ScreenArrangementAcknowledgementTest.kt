/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import com.goldenageretro.launcher.AcknowledgementFailure.ConstraintRefused
import com.goldenageretro.launcher.AcknowledgementFailure.Ineligible
import com.goldenageretro.launcher.AcknowledgementFailure.OperationMismatch
import com.goldenageretro.launcher.AcknowledgementFailure.ReceiptMismatch
import com.goldenageretro.launcher.AcknowledgementFailure.StoreChanged
import com.goldenageretro.launcher.AcknowledgementStatus.Failed
import com.goldenageretro.launcher.AcknowledgementStatus.Kept
import com.goldenageretro.launcher.AcknowledgementStatus.Pending
import com.goldenageretro.launcher.AcknowledgementStatus.Ready
import com.goldenageretro.launcher.AcknowledgementStatus.Unknown
import com.goldenageretro.persistence.DisplayArrangementRecord
import com.goldenageretro.persistence.DisplayArrangementResult
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

/**
 * ScreenArrangementAcknowledgement (baseline 158; INV-19/21/22/23/24/40/48/49/51/52/65/69/89/90/91/92/96/127/129/130/
 * 288/321/329): a kept arrangement is Kept only on a Recorded or AlreadyRecorded receipt that matches the request
 * exactly; a lost reply is Unknown; every refusal is its own failure keeping the request and the acknowledged record;
 * one request at a time, continuing from the acknowledged record; a reply for another owner, operation or state, and
 * any repeat, leaves the very same instance; a replaced owner keeps its request only as a withdrawn draft.
 *
 * Plain JUnit on the JVM. Every ID, digest, text and record is a literal written here; expected states are checked
 * field by field against those literals (instances where identity matters), never computed by the reducer. Input
 * states are reached through the reducer's own entry points. It proves the reducer only: not ScreenSetupPanel's
 * wiring, the store, cancellation, recovery of drafts, the screens or anything shown.
 */
class ScreenArrangementAcknowledgementTest {
    private val here = ArrangementContext(EPOCH_A, DIGEST_A)
    private val elsewhere = ArrangementContext(EPOCH_B, DIGEST_B)

    /** The acknowledged record before: Two on top, revision 1, by operation 1. */
    private val saved = DisplayArrangementRecord(DIGEST_A, TWO_ON_TOP, null, 1, OP_1)

    /** With nothing saved: One on top, from nothing at revision 0, operation 2. */
    private val first = ArrangementRequest(here, OP_2, ONE_ON_TOP, null, 0)
    private val firstReceipt = DisplayArrangementRecord(DIGEST_A, ONE_ON_TOP, null, 1, OP_2)

    /** After [saved]: Side by side, from Two on top at revision 1, operation 2. */
    private val next = ArrangementRequest(here, OP_2, SIDE, TWO_ON_TOP, 1)
    private val nextReceipt = DisplayArrangementRecord(DIGEST_A, SIDE, TWO_ON_TOP, 2, OP_2)

    private fun ready(durable: DisplayArrangementRecord?, context: ArrangementContext = here):
        ScreenArrangementAcknowledgement {
        val state = ScreenArrangementAcknowledgement.start(context, durable)
        assertNotNull("precondition: the owner starts", state)
        return state!!
    }

    private fun accepted(state: ScreenArrangementAcknowledgement, request: ArrangementRequest):
        ScreenArrangementAcknowledgement {
        val result = state.begin(request)
        assertSame("dispatches exactly the request", request, result.dispatch)
        return result.state
    }

    private fun assertRefused(state: ScreenArrangementAcknowledgement, request: ArrangementRequest) {
        val result = state.begin(request)
        assertNull("nothing may be sent", result.dispatch)
        assertSame("the very same state", state, result.state)
    }

    private fun assertState(state: ScreenArrangementAcknowledgement, status: AcknowledgementStatus,
        durable: DisplayArrangementRecord?, request: ArrangementRequest? = null,
        failure: AcknowledgementFailure? = null,
        context: ArrangementContext = here, conflict: DisplayArrangementRecord? = null,
        withdrawn: ArrangementRequest? = null) {
        assertEquals("status", status, state.status)
        assertEquals("context", context, state.context)
        assertSame("acknowledged record", durable, state.durable)
        assertSame("outstanding request", request, state.request)
        assertEquals("failure", failure, state.failure)
        assertSame("conflict evidence", conflict, state.conflict)
        assertSame("withdrawn draft", withdrawn, state.withdrawn)
    }

    private fun pendingNext() = accepted(ready(saved), next)

    private fun recorded(record: DisplayArrangementRecord): DisplayArrangementResult =
        DisplayArrangementResult.Recorded(record)
    private fun already(record: DisplayArrangementRecord): DisplayArrangementResult =
        DisplayArrangementResult.AlreadyRecorded(record)
    private fun start(epoch: UUID, digest: String) =
        ScreenArrangementAcknowledgement.start(ArrangementContext(epoch, digest), null)

    // ---- 01–15: starting and asking -----------------------------------------------------------------------------

    // 01
    @Test fun aNewOwnerWithNothingSavedIsReady() {
        assertState(ready(null), Ready, durable = null)
    }

    // 02
    @Test fun aNewOwnerKeepsTheRecordItRead() {
        assertState(ready(saved), Ready, durable = saved)
        assertNull("a record of another set of screens is refused",
            ScreenArrangementAcknowledgement.start(here, DisplayArrangementRecord(DIGEST_B, TWO_ON_TOP, null, 1, OP_1)))
        assertNull("a record at revision 0 is refused",
            ScreenArrangementAcknowledgement.start(here, DisplayArrangementRecord(DIGEST_A, TWO_ON_TOP, null, 0, OP_1)))
    }

    // 03
    @Test fun theFirstConfirmIsSentFromNothing() {
        assertState(accepted(ready(null), first), Pending, durable = null, request = first)
    }

    // 04
    @Test fun aConfirmContinuesFromTheSavedRecord() {
        assertState(pendingNext(), Pending, durable = saved, request = next)
    }

    // 05
    @Test fun aRepeatedBeginWhilePendingSendsNothing() {
        assertRefused(pendingNext(), next)
    }

    // 06
    @Test fun anotherConfirmWhilePendingSendsNothing() {
        assertRefused(pendingNext(), ArrangementRequest(here, OP_3, ONE_ON_TOP, TWO_ON_TOP, 1))
    }

    // 07
    @Test fun aRequestFromAnotherOwnerIsRefused() {
        val otherOwner = ArrangementContext(EPOCH_B, DIGEST_A)
        assertRefused(ready(saved), ArrangementRequest(otherOwner, OP_2, SIDE, TWO_ON_TOP, 1))
    }

    // 08
    @Test fun aRequestForAnotherSetOfScreensIsRefused() {
        val otherScreens = ArrangementContext(EPOCH_A, DIGEST_B)
        assertRefused(ready(saved), ArrangementRequest(otherScreens, OP_2, SIDE, TWO_ON_TOP, 1))
    }

    // 09
    @Test fun aStaleOrFutureRevisionIsRefused() {
        val state = ready(saved)
        assertRefused(state, ArrangementRequest(here, OP_2, SIDE, TWO_ON_TOP, 0))
        assertRefused(state, ArrangementRequest(here, OP_2, SIDE, TWO_ON_TOP, 2))
    }

    // 10
    @Test fun aRequestFromAnotherPreviousRecordIsRefused() {
        val state = ready(saved)
        assertRefused(state, ArrangementRequest(here, OP_2, SIDE, null, 1))
        assertRefused(state, ArrangementRequest(here, OP_2, SIDE, ONE_ON_TOP, 1))
    }

    // 11
    @Test fun aNegativeRevisionIsRefused() {
        assertRefused(ready(null), ArrangementRequest(here, OP_2, SIDE, null, -1))
    }

    // 12
    @Test fun onlyRevisionsTheStoreAcceptsAreSent() {
        val highest = DisplayArrangementRecord(DIGEST_A, TWO_ON_TOP, null, Long.MAX_VALUE - 2, OP_1)
        val tooHigh = DisplayArrangementRecord(DIGEST_A, TWO_ON_TOP, null, Long.MAX_VALUE - 1, OP_1)
        val max = DisplayArrangementRecord(DIGEST_A, TWO_ON_TOP, null, Long.MAX_VALUE, OP_1)
        val control = ArrangementRequest(here, OP_2, SIDE, TWO_ON_TOP, Long.MAX_VALUE - 2)
        assertState(accepted(ready(highest), control), Pending, durable = highest, request = control)
        assertRefused(ready(tooHigh), ArrangementRequest(here, OP_2, SIDE, TWO_ON_TOP, Long.MAX_VALUE - 1))
        assertRefused(ready(max), ArrangementRequest(here, OP_2, SIDE, TWO_ON_TOP, Long.MAX_VALUE))
    }

    // 13
    @Test fun aBlankArrangementIsRefused() {
        val state = ready(saved)
        assertRefused(state, ArrangementRequest(here, OP_2, "", TWO_ON_TOP, 1))
        assertRefused(state, ArrangementRequest(here, OP_2, "   ", TWO_ON_TOP, 1))
    }

    // 14
    @Test fun aBlankSetOfScreensIsRefused() {
        assertNull("an empty digest cannot start", start(EPOCH_A, ""))
        assertNull("a blank digest cannot start", start(EPOCH_A, " "))
        assertRefused(ready(null), ArrangementRequest(ArrangementContext(EPOCH_A, ""), OP_2, SIDE, null, 0))
    }

    // 15
    @Test fun theSavedRecordsOwnOperationIsNotReused() {
        assertRefused(ready(saved), ArrangementRequest(here, OP_1, SIDE, TWO_ON_TOP, 1))
    }

    // ---- 16–23: replies -----------------------------------------------------------------------------------------

    // 16
    @Test fun aMatchingRecordedReceiptIsKept() {
        val kept = pendingNext().complete(EPOCH_A, OP_2, recorded(nextReceipt))
        assertState(kept, Kept, durable = nextReceipt)
    }

    // 17
    @Test fun aMatchingAlreadyRecordedReceiptIsKeptTheSameWay() {
        val kept = accepted(ready(null), first).complete(EPOCH_A, OP_2, already(firstReceipt))
        assertState(kept, Kept, durable = firstReceipt)
    }

    // 18
    @Test fun aReplyUnderAnotherEpochChangesNothing() {
        val pending = pendingNext()
        assertSame("the very same state", pending,
            pending.complete(EPOCH_B, OP_2, recorded(nextReceipt)))
    }

    // 19
    @Test fun aReplyForAnotherOperationChangesNothing() {
        val pending = pendingNext()
        assertSame("the very same state", pending,
            pending.complete(EPOCH_A, OP_3, recorded(nextReceipt)))
        assertSame("the saved record's operation is not this reply either", pending,
            pending.complete(EPOCH_A, OP_1, already(nextReceipt)))
    }

    private fun assertMismatch(receipt: DisplayArrangementRecord, retried: Boolean = false) {
        val reply = if (retried) already(receipt) else recorded(receipt)
        assertState(pendingNext().complete(EPOCH_A, OP_2, reply), Failed, durable = saved, request = next,
            failure = ReceiptMismatch)
    }

    // 20
    @Test fun aReceiptForAnotherSetOfScreensOrOperationIsNotKept() {
        assertMismatch(DisplayArrangementRecord(DIGEST_B, SIDE, TWO_ON_TOP, 2, OP_2))
        assertMismatch(DisplayArrangementRecord(DIGEST_A, SIDE, TWO_ON_TOP, 2, OP_3), retried = true)
    }

    // 21
    @Test fun aReceiptForAnotherArrangementIsNotKept() {
        assertMismatch(DisplayArrangementRecord(DIGEST_A, ONE_ON_TOP, TWO_ON_TOP, 2, OP_2))
    }

    // 22
    @Test fun aReceiptFromAnotherPreviousRecordIsNotKept() {
        assertMismatch(DisplayArrangementRecord(DIGEST_A, SIDE, null, 2, OP_2))
        assertMismatch(DisplayArrangementRecord(DIGEST_A, SIDE, ONE_ON_TOP, 2, OP_2), retried = true)
    }

    // 23
    @Test fun aReceiptAtAnotherRevisionIsNotKept() {
        assertMismatch(DisplayArrangementRecord(DIGEST_A, SIDE, TWO_ON_TOP, 1, OP_2))
        assertMismatch(DisplayArrangementRecord(DIGEST_A, SIDE, TWO_ON_TOP, 3, OP_2), retried = true)
    }

    // ---- 24–29: the store's refusals ----------------------------------------------------------------------------

    // 24
    @Test fun aConflictWithoutARecordFails() {
        assertState(pendingNext().complete(EPOCH_A, OP_2, DisplayArrangementResult.Conflict(null)), Failed,
            durable = saved, request = next, failure = AcknowledgementFailure.Conflict)
    }

    // 25
    @Test fun aConflictsRecordIsEvidenceOnly() {
        val newer = DisplayArrangementRecord(DIGEST_A, ONE_ON_TOP, TWO_ON_TOP, 5, OP_3)
        assertState(pendingNext().complete(EPOCH_A, OP_2, DisplayArrangementResult.Conflict(newer)), Failed,
            durable = saved, request = next, failure = AcknowledgementFailure.Conflict, conflict = newer)
    }

    private fun assertRefusal(result: DisplayArrangementResult, failure: AcknowledgementFailure) =
        assertState(pendingNext().complete(EPOCH_A, OP_2, result), Failed, durable = saved, request = next,
            failure = failure)

    // 26
    @Test fun anOperationMismatchFails() {
        assertRefusal(DisplayArrangementResult.OperationMismatch, OperationMismatch)
    }

    // 27
    @Test fun anIneligibleConfirmFails() { assertRefusal(DisplayArrangementResult.Ineligible, Ineligible) }

    // 28
    @Test fun aChangedStoreFails() { assertRefusal(DisplayArrangementResult.StoreChanged, StoreChanged) }

    // 29
    @Test fun anUnprovenWriteFailsAndKeepsTheSavedRecord() {
        assertRefusal(DisplayArrangementResult.ConstraintRefused, ConstraintRefused)
    }

    // ---- 30–35: lost replies and repeats ------------------------------------------------------------------------

    private fun unknownNext() = pendingNext().lostReply(EPOCH_A, OP_2)

    // 30
    @Test fun aLostReplyIsUnknown() {
        assertState(unknownNext(), Unknown, durable = saved, request = next)
    }

    // 31
    @Test fun nothingIsSentWhileUnknown() {
        val unknown = unknownNext()
        assertRefused(unknown, next)
        assertRefused(unknown, ArrangementRequest(here, OP_3, SIDE, TWO_ON_TOP, 1))
    }

    // 32
    @Test fun anUnknownConfirmFoundAlreadyRecordedIsKept() {
        assertState(unknownNext().complete(EPOCH_A, OP_2, already(nextReceipt)), Kept,
            durable = nextReceipt)
    }

    // 33
    @Test fun anUnknownConfirmsLateRecordedReplyIsKept() {
        assertState(unknownNext().complete(EPOCH_A, OP_2, recorded(nextReceipt)), Kept,
            durable = nextReceipt)
    }

    // 34
    @Test fun aLostReplyForAnythingElseChangesNothing() {
        val pending = pendingNext()
        assertSame("another epoch", pending, pending.lostReply(EPOCH_B, OP_2))
        assertSame("another operation", pending, pending.lostReply(EPOCH_A, OP_3))
        val unknown = pending.lostReply(EPOCH_A, OP_2)
        assertSame("already unknown", unknown, unknown.lostReply(EPOCH_A, OP_2))
        val idle = ready(saved)
        assertSame("nothing outstanding", idle, idle.lostReply(EPOCH_A, OP_2))
    }

    // 35
    @Test fun aRepeatedReplyChangesNothing() {
        val kept = pendingNext().complete(EPOCH_A, OP_2, recorded(nextReceipt))
        assertSame("after Kept", kept, kept.complete(EPOCH_A, OP_2, recorded(nextReceipt)))
        assertSame("after Kept, a lost reply", kept, kept.lostReply(EPOCH_A, OP_2))
        val failed = pendingNext().complete(EPOCH_A, OP_2, DisplayArrangementResult.StoreChanged)
        assertSame("after Failed", failed, failed.complete(EPOCH_A, OP_2, recorded(nextReceipt)))
    }

    // ---- 36–40: a replaced owner --------------------------------------------------------------------------------

    private val elsewhereSaved = DisplayArrangementRecord(DIGEST_B, SIDE, null, 3, OP_3)

    // 36
    @Test fun aReplacedOwnerKeepsItsRequestOnlyAsAWithdrawnDraft() {
        val moved = pendingNext().invalidate(elsewhere, elsewhereSaved)
        assertState(moved, Ready, durable = elsewhereSaved, context = elsewhere, withdrawn = next)
    }

    // 37
    @Test fun anOldOwnersSuccessAfterReplacementChangesNothing() {
        val moved = pendingNext().invalidate(elsewhere, elsewhereSaved)
        assertSame("a late success", moved, moved.complete(EPOCH_A, OP_2, recorded(nextReceipt)))
        assertSame("a late lost reply", moved, moved.lostReply(EPOCH_A, OP_2))
    }

    // 38
    @Test fun anOperationReusedByANewOwnerIgnoresTheOldOwnersReply() {
        val renewed = ArrangementContext(EPOCH_B, DIGEST_A)
        val again = ArrangementRequest(renewed, OP_2, SIDE, TWO_ON_TOP, 1)
        val pending = accepted(pendingNext().invalidate(renewed, saved), again)
        assertState(pending, Pending, durable = saved, request = again, context = renewed, withdrawn = next)
        assertSame("the old owner's success", pending,
            pending.complete(EPOCH_A, OP_2, recorded(nextReceipt)))
        assertSame("the old owner's lost reply", pending, pending.lostReply(EPOCH_A, OP_2))
        assertState(pending.complete(EPOCH_B, OP_2, recorded(nextReceipt)), Kept,
            durable = nextReceipt, context = renewed, withdrawn = next)
    }

    // 39
    @Test fun aReplacementWithAnotherSetsRecordOrTheSameOwnerIsRefused() {
        val pending = pendingNext()
        assertSame("a record of another set", pending, pending.invalidate(elsewhere, saved))
        assertSame("a record at revision 0", pending,
            pending.invalidate(elsewhere, DisplayArrangementRecord(DIGEST_B, SIDE, null, 0, OP_3)))
        assertSame("the same owner", pending, pending.invalidate(here, saved))
        assertSame("a blank set of screens", pending, pending.invalidate(ArrangementContext(EPOCH_B, ""), null))
    }

    // 40
    @Test fun staleEventsInAnyOrderLeaveEveryStateAsItWas() {
        val pending = pendingNext()
        assertSame("stale lost reply", pending, pending.lostReply(EPOCH_B, OP_2))
        assertSame("stale success", pending, pending.complete(EPOCH_A, OP_3, recorded(nextReceipt)))
        assertRefused(pending, next)
        val unknown = pending.lostReply(EPOCH_A, OP_2)
        assertSame("stale success while unknown", unknown,
            unknown.complete(EPOCH_B, OP_2, already(nextReceipt)))
        assertSame("stale lost reply while unknown", unknown, unknown.lostReply(EPOCH_A, OP_3))
        assertRefused(unknown, next)
        val kept = unknown.complete(EPOCH_A, OP_2, already(nextReceipt))
        assertState(kept, Kept, durable = nextReceipt)
        assertState(pending, Pending, durable = saved, request = next)
        assertState(unknown, Unknown, durable = saved, request = next)
    }

    private companion object {
        val EPOCH_A: UUID = UUID.fromString("00000000-0000-4000-8000-0000000000a1")
        val EPOCH_B: UUID = UUID.fromString("00000000-0000-4000-8000-0000000000b1")
        val OP_1: UUID = UUID.fromString("00000000-0000-4000-8000-000000000001")
        val OP_2: UUID = UUID.fromString("00000000-0000-4000-8000-000000000002")
        val OP_3: UUID = UUID.fromString("00000000-0000-4000-8000-000000000003")
        const val DIGEST_A = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
        const val DIGEST_B = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"
        const val TWO_ON_TOP = "v1|two-on-top"
        const val ONE_ON_TOP = "v1|one-on-top"
        const val SIDE = "v1|side-by-side"
    }
}
