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
import com.goldenageretro.launcher.AcknowledgementFailure.Conflict
import com.goldenageretro.launcher.AcknowledgementFailure.Ineligible
import com.goldenageretro.launcher.AcknowledgementFailure.OperationMismatch
import com.goldenageretro.launcher.AcknowledgementFailure.ReceiptMismatch
import com.goldenageretro.launcher.AcknowledgementStatus.Failed
import com.goldenageretro.launcher.AcknowledgementStatus.Kept
import com.goldenageretro.launcher.AcknowledgementStatus.Pending
import com.goldenageretro.launcher.AcknowledgementStatus.Ready
import com.goldenageretro.launcher.AcknowledgementStatus.Unknown
import com.goldenageretro.persistence.DisplayArrangementRecord
import com.goldenageretro.persistence.DisplayArrangementResult
import com.goldenageretro.persistence.DisplayArrangements
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The screen-arrangement acknowledgement against the real store (baseline 159; INV-19/21/22/23/24/40/48/49/51/52/65/
 * 69/89/90/91/92/96/127/129/130/288/321/329): each request the reducer dispatches is sent to the app's own
 * DisplayArrangements, and its actual reply is delivered (or deliberately not delivered) back; the store's own
 * readback is checked before and after. Kept only on a matching receipt; a dropped reply is Unknown while the row
 * really exists and is settled by the exact retry's AlreadyRecorded or the late original; a real competing write is a
 * Conflict whose record is evidence only; the store's own OperationMismatch and Ineligible; real receipts for another
 * arrangement, set of screens, operation or revision are not kept; a replaced owner's late replies change nothing.
 *
 * Runs only in Sol's disposable qualification clone: the store is the app's fixed database. Each method files its
 * records under fresh configurations ("159|" plus a random fixture UUID), at most three per method, and deletes
 * nothing. Epochs, operations and payloads are literals; every expected status, field and readback value is written
 * here, never computed by the reducer or taken from a returned record. A dropped reply is modelled by not delivering
 * an actual completed result: it is not a coroutine cancellation, power loss or process death. StoreChanged and
 * ConstraintRefused cannot be produced through the public store and are left to their own gates. Not ScreenSetupPanel,
 * the preview, the screens or anything shown.
 */
@RunWith(AndroidJUnit4::class)
class ScreenArrangementStoreTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    private suspend fun open() = DisplayArrangements.open(context)

    /** A configuration no other method or run uses: its digest is an input identity, not an expectation. */
    private suspend fun fresh(store: DisplayArrangements, name: String): String {
        val digest = DisplayArrangements.configurationDigest("159|${UUID.randomUUID()}|$name")
        assertNull("precondition: a fresh configuration has no record", store.read(digest))
        return digest
    }

    private suspend fun DisplayArrangements.send(request: ArrangementRequest) = confirm(
        request.context.configurationDigest, request.encoded, request.previousEncoded, request.expectedRevision,
        request.operationId)

    private fun recorded(result: DisplayArrangementResult, what: String): DisplayArrangementRecord {
        assertTrue("$what is Recorded: $result", result is DisplayArrangementResult.Recorded)
        return (result as DisplayArrangementResult.Recorded).record
    }

    private fun already(result: DisplayArrangementResult, what: String): DisplayArrangementRecord {
        assertTrue("$what is AlreadyRecorded: $result", result is DisplayArrangementResult.AlreadyRecorded)
        return (result as DisplayArrangementResult.AlreadyRecorded).record
    }

    private fun conflict(result: DisplayArrangementResult, what: String): DisplayArrangementRecord? {
        assertTrue("$what is a Conflict: $result", result is DisplayArrangementResult.Conflict)
        return (result as DisplayArrangementResult.Conflict).current
    }

    private fun assertRecord(what: String, record: DisplayArrangementRecord?, digest: String, encoded: String,
        previous: String?, revision: Long, operation: UUID) {
        assertTrue("$what exists", record != null)
        assertEquals("$what configuration", digest, record!!.configurationDigest)
        assertEquals("$what arrangement", encoded, record.encoded)
        assertEquals("$what previous arrangement", previous, record.previousEncoded)
        assertEquals("$what revision", revision, record.revision)
        assertEquals("$what operation", operation, record.operationId)
    }

    private suspend fun assertStored(store: DisplayArrangements, digest: String, encoded: String, previous: String?,
        revision: Long, operation: UUID) = assertRecord("readback", store.read(digest), digest, encoded, previous,
        revision, operation)

    private fun ready(context: ArrangementContext, durable: DisplayArrangementRecord?):
        ScreenArrangementAcknowledgement {
        val state = ScreenArrangementAcknowledgement.start(context, durable)
        assertTrue("precondition: the owner starts", state != null)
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
        context: ArrangementContext, durable: DisplayArrangementRecord?, request: ArrangementRequest? = null,
        failure: AcknowledgementFailure? = null, conflict: DisplayArrangementRecord? = null,
        withdrawn: ArrangementRequest? = null) {
        assertEquals("status", status, state.status)
        assertEquals("context", context, state.context)
        assertSame("acknowledged record", durable, state.durable)
        assertSame("outstanding request", request, state.request)
        assertEquals("failure", failure, state.failure)
        assertSame("conflict evidence", conflict, state.conflict)
        assertSame("withdrawn draft", withdrawn, state.withdrawn)
    }

    /** A record written before the owner starts: [encoded] from nothing at revision 0 by [operation]. */
    private suspend fun seed(store: DisplayArrangements, digest: String, encoded: String, operation: UUID):
        DisplayArrangementRecord {
        recorded(store.confirm(digest, encoded, null, 0, operation), "the seed")
        val read = store.read(digest)
        assertRecord("the seeded record", read, digest, encoded, null, 1, operation)
        return read!!
    }

    // ---- 01–07: receipts and dropped replies ------------------------------------------------------------------

    // 01
    @Test fun theFirstConfirmIsKeptOnTheStoresReceipt() = runBlocking<Unit> {
        val store = open()
        val d = fresh(store, "01")
        val here = ArrangementContext(EPOCH_A, d)
        val request = ArrangementRequest(here, OP_1, TWO_ON_TOP, null, 0)
        val pending = accepted(ready(here, null), request)
        assertState(pending, Pending, here, null, request)
        val receipt = recorded(store.send(request), "the confirm")
        assertRecord("the receipt", receipt, d, TWO_ON_TOP, null, 1, OP_1)
        assertState(pending.complete(EPOCH_A, OP_1, DisplayArrangementResult.Recorded(receipt)), Kept, here, receipt)
        assertStored(store, d, TWO_ON_TOP, null, 1, OP_1)
    }

    // 02
    @Test fun theNextConfirmRecordsTheNextRevisionFromTheSavedOne() = runBlocking<Unit> {
        val store = open()
        val d = fresh(store, "02")
        val saved = seed(store, d, TWO_ON_TOP, OP_1)
        val here = ArrangementContext(EPOCH_A, d)
        val request = ArrangementRequest(here, OP_2, ONE_ON_TOP, TWO_ON_TOP, 1)
        val pending = accepted(ready(here, saved), request)
        val receipt = recorded(store.send(request), "the confirm")
        assertRecord("the receipt", receipt, d, ONE_ON_TOP, TWO_ON_TOP, 2, OP_2)
        assertState(pending.complete(EPOCH_A, OP_2, DisplayArrangementResult.Recorded(receipt)), Kept, here, receipt)
        assertStored(store, d, ONE_ON_TOP, TWO_ON_TOP, 2, OP_2)
    }

    // 03
    @Test fun anExactRepeatIsAlreadyRecordedWithoutASecondRevision() = runBlocking<Unit> {
        val store = open()
        val d = fresh(store, "03")
        recorded(store.confirm(d, SIDE, null, 0, OP_1), "the first confirm")
        val again = already(store.confirm(d, SIDE, null, 0, OP_1), "the exact repeat")
        assertRecord("the repeat's receipt", again, d, SIDE, null, 1, OP_1)
        assertStored(store, d, SIDE, null, 1, OP_1)
    }

    // 04
    @Test fun anAlreadyRecordedReceiptAcknowledgesThePendingConfirm() = runBlocking<Unit> {
        val store = open()
        val d = fresh(store, "04")
        val here = ArrangementContext(EPOCH_A, d)
        val request = ArrangementRequest(here, OP_1, ONE_ON_TOP, null, 0)
        val pending = accepted(ready(here, null), request)
        recorded(store.send(request), "the first send, whose reply is not delivered")
        val receipt = already(store.send(request), "the second send")
        assertState(pending.complete(EPOCH_A, OP_1, DisplayArrangementResult.AlreadyRecorded(receipt)), Kept, here,
            receipt)
        assertStored(store, d, ONE_ON_TOP, null, 1, OP_1)
    }

    // 05
    @Test fun aDroppedReplyIsUnknownWhileTheRowExists() = runBlocking<Unit> {
        val store = open()
        val d = fresh(store, "05")
        val here = ArrangementContext(EPOCH_A, d)
        val request = ArrangementRequest(here, OP_1, TWO_ON_TOP, null, 0)
        val pending = accepted(ready(here, null), request)
        recorded(store.send(request), "the send whose reply is dropped")
        assertState(pending.lostReply(EPOCH_A, OP_1), Unknown, here, null, request)
        assertStored(store, d, TWO_ON_TOP, null, 1, OP_1)
    }

    // 06
    @Test fun theExactRetryOfAnUnknownConfirmIsAlreadyRecordedAndKept() = runBlocking<Unit> {
        val store = open()
        val d = fresh(store, "06")
        val here = ArrangementContext(EPOCH_A, d)
        val request = ArrangementRequest(here, OP_1, TWO_ON_TOP, null, 0)
        val pending = accepted(ready(here, null), request)
        recorded(store.send(request), "the send whose reply is dropped")
        val unknown = pending.lostReply(EPOCH_A, OP_1)
        val retried = already(store.send(request), "the explicit exact retry")
        assertRecord("the retry's receipt", retried, d, TWO_ON_TOP, null, 1, OP_1)
        assertState(unknown.complete(EPOCH_A, OP_1, DisplayArrangementResult.AlreadyRecorded(retried)), Kept, here,
            retried)
        assertStored(store, d, TWO_ON_TOP, null, 1, OP_1)
    }

    // 07
    @Test fun theDelayedOriginalReplySettlesAnUnknownConfirm() = runBlocking<Unit> {
        val store = open()
        val d = fresh(store, "07")
        val here = ArrangementContext(EPOCH_A, d)
        val request = ArrangementRequest(here, OP_1, SIDE, null, 0)
        val pending = accepted(ready(here, null), request)
        val late = store.send(request)
        val receipt = recorded(late, "the original reply, delivered late")
        val unknown = pending.lostReply(EPOCH_A, OP_1)
        assertState(unknown.complete(EPOCH_A, OP_1, late), Kept, here, receipt)
        assertStored(store, d, SIDE, null, 1, OP_1)
    }

    // ---- 08–10: one request at a time ----------------------------------------------------------------------------

    // 08
    @Test fun aRepeatedBeginWhilePendingSendsNothingMore() = runBlocking<Unit> {
        val store = open()
        val d = fresh(store, "08")
        val here = ArrangementContext(EPOCH_A, d)
        val request = ArrangementRequest(here, OP_1, TWO_ON_TOP, null, 0)
        val pending = accepted(ready(here, null), request)
        recorded(store.send(request), "the one dispatch")
        assertRefused(pending, request)
        assertState(pending, Pending, here, null, request)
        assertStored(store, d, TWO_ON_TOP, null, 1, OP_1)
    }

    // 09
    @Test fun anotherOperationWhilePendingSendsNothing() = runBlocking<Unit> {
        val store = open()
        val d = fresh(store, "09")
        val here = ArrangementContext(EPOCH_A, d)
        val request = ArrangementRequest(here, OP_1, TWO_ON_TOP, null, 0)
        val pending = accepted(ready(here, null), request)
        recorded(store.send(request), "the one dispatch")
        assertRefused(pending, ArrangementRequest(here, OP_2, ONE_ON_TOP, null, 0))
        assertStored(store, d, TWO_ON_TOP, null, 1, OP_1)
    }

    // 10
    @Test fun nothingNewIsSentWhileUnknown() = runBlocking<Unit> {
        val store = open()
        val d = fresh(store, "10")
        val here = ArrangementContext(EPOCH_A, d)
        val request = ArrangementRequest(here, OP_1, TWO_ON_TOP, null, 0)
        val pending = accepted(ready(here, null), request)
        recorded(store.send(request), "the send whose reply is dropped")
        val unknown = pending.lostReply(EPOCH_A, OP_1)
        assertRefused(unknown, ArrangementRequest(here, OP_2, ONE_ON_TOP, null, 0))
        assertRefused(unknown, ArrangementRequest(here, OP_2, ONE_ON_TOP, TWO_ON_TOP, 1))
        assertStored(store, d, TWO_ON_TOP, null, 1, OP_1)
    }

    // ---- 11–16: the store's refusals --------------------------------------------------------------------------------

    // 11
    @Test fun aCompetingWriteMakesTheStaleRequestAConflict() = runBlocking<Unit> {
        val store = open()
        val d = fresh(store, "11")
        val saved = seed(store, d, TWO_ON_TOP, OP_1)
        val here = ArrangementContext(EPOCH_A, d)
        val request = ArrangementRequest(here, OP_2, ONE_ON_TOP, TWO_ON_TOP, 1)
        val pending = accepted(ready(here, saved), request)
        recorded(store.confirm(d, SIDE, TWO_ON_TOP, 1, OP_3), "the competing write")
        val reply = store.send(request)
        val current = conflict(reply, "the stale request")
        assertState(pending.complete(EPOCH_A, OP_2, reply), Failed, here, saved, request, Conflict, current)
        assertStored(store, d, SIDE, TWO_ON_TOP, 2, OP_3)
    }

    // 12
    @Test fun aConflictsRecordIsEvidenceOnly() = runBlocking<Unit> {
        val store = open()
        val d = fresh(store, "12")
        val here = ArrangementContext(EPOCH_A, d)
        val request = ArrangementRequest(here, OP_1, ONE_ON_TOP, null, 0)
        val pending = accepted(ready(here, null), request)
        recorded(store.confirm(d, SINGLE, null, 0, OP_2), "the competing write")
        val reply = store.send(request)
        val current = conflict(reply, "the stale request")
        assertRecord("the conflict's record", current, d, SINGLE, null, 1, OP_2)
        val failed = pending.complete(EPOCH_A, OP_1, reply)
        assertState(failed, Failed, here, null, request, Conflict, current)
        // No rebase: continuing from the conflict's record is not this owner's acknowledged record.
        assertRefused(failed, ArrangementRequest(here, OP_3, ONE_ON_TOP, SINGLE, 1))
        assertStored(store, d, SINGLE, null, 1, OP_2)
    }

    // 13
    @Test fun anOperationReusedWithAnotherArrangementIsAnOperationMismatch() = runBlocking<Unit> {
        val store = open()
        val d = fresh(store, "13")
        val here = ArrangementContext(EPOCH_A, d)
        val request = ArrangementRequest(here, OP_2, ONE_ON_TOP, null, 0)
        val pending = accepted(ready(here, null), request)
        recorded(store.confirm(d, TWO_ON_TOP, null, 0, OP_2), "another writer's confirm under the same operation")
        val reply = store.send(request)
        assertSame("the store's reply", DisplayArrangementResult.OperationMismatch, reply)
        assertState(pending.complete(EPOCH_A, OP_2, reply), Failed, here, null, request, OperationMismatch)
        assertStored(store, d, TWO_ON_TOP, null, 1, OP_2)
    }

    // 14
    @Test fun anOperationReusedFromAnotherPreviousIsAnOperationMismatch() = runBlocking<Unit> {
        val store = open()
        val d = fresh(store, "14")
        val saved = seed(store, d, TWO_ON_TOP, OP_1)
        val here = ArrangementContext(EPOCH_A, d)
        val request = ArrangementRequest(here, OP_2, SIDE, TWO_ON_TOP, 1)
        val pending = accepted(ready(here, saved), request)
        recorded(store.confirm(d, SIDE, SINGLE, 1, OP_2), "another writer's confirm from another previous")
        val reply = store.send(request)
        assertSame("the store's reply", DisplayArrangementResult.OperationMismatch, reply)
        assertState(pending.complete(EPOCH_A, OP_2, reply), Failed, here, saved, request, OperationMismatch)
        assertStored(store, d, SIDE, SINGLE, 2, OP_2)
    }

    // 15
    @Test fun anOversizedArrangementIsIneligibleAndNothingIsWritten() = runBlocking<Unit> {
        val store = open()
        val d = fresh(store, "15")
        val oversized = "x".repeat(OVERSIZED_BYTES)
        assertTrue("precondition: larger than the store's limit",
            oversized.length > DisplayArrangements.MAX_ENCODED_BYTES)
        val here = ArrangementContext(EPOCH_A, d)
        val request = ArrangementRequest(here, OP_1, oversized, null, 0)
        val pending = accepted(ready(here, null), request)
        val reply = store.send(request)
        assertSame("the store's reply", DisplayArrangementResult.Ineligible, reply)
        assertState(pending.complete(EPOCH_A, OP_1, reply), Failed, here, null, request, Ineligible)
        assertNull("nothing was written", store.read(d))
    }

    // 16
    @Test fun aMalformedConfigurationIsIneligibleAndNothingIsWritten() = runBlocking<Unit> {
        val store = open()
        val d = fresh(store, "16")
        val malformed = ArrangementContext(EPOCH_A, "159-not-a-configuration-digest")
        val request = ArrangementRequest(malformed, OP_1, TWO_ON_TOP, null, 0)
        val pending = accepted(ready(malformed, null), request)
        val reply = store.send(request)
        assertSame("the store's reply", DisplayArrangementResult.Ineligible, reply)
        assertState(pending.complete(EPOCH_A, OP_1, reply), Failed, malformed, null, request, Ineligible)
        assertNull("the fixture's own configuration is still empty", store.read(d))
    }

    // ---- 17–22: real receipts that are not this request's --------------------------------------------------------

    // 17
    @Test fun aRealReceiptForAnotherArrangementIsNotKept() = runBlocking<Unit> {
        val store = open()
        val d = fresh(store, "17")
        val here = ArrangementContext(EPOCH_A, d)
        val request = ArrangementRequest(here, OP_1, ONE_ON_TOP, null, 0)
        val pending = accepted(ready(here, null), request)
        val misdelivered = store.confirm(d, SIDE, null, 0, OP_1)
        recorded(misdelivered, "a separate real confirm")
        assertState(pending.complete(EPOCH_A, OP_1, misdelivered), Failed, here, null, request, ReceiptMismatch)
        assertStored(store, d, SIDE, null, 1, OP_1)
    }

    // 18
    @Test fun aRealReceiptForAnotherSetOfScreensIsNotKept() = runBlocking<Unit> {
        val store = open()
        val d = fresh(store, "18a")
        val other = fresh(store, "18b")
        val here = ArrangementContext(EPOCH_A, d)
        val request = ArrangementRequest(here, OP_1, ONE_ON_TOP, null, 0)
        val pending = accepted(ready(here, null), request)
        val misdelivered = store.confirm(other, ONE_ON_TOP, null, 0, OP_1)
        recorded(misdelivered, "the other set's confirm")
        assertState(pending.complete(EPOCH_A, OP_1, misdelivered), Failed, here, null, request, ReceiptMismatch)
        assertNull("this set is still empty", store.read(d))
        assertStored(store, other, ONE_ON_TOP, null, 1, OP_1)
    }

    // 19
    @Test fun aRealReceiptForAnotherOperationIsNotKept() = runBlocking<Unit> {
        val store = open()
        val d = fresh(store, "19")
        val here = ArrangementContext(EPOCH_A, d)
        val request = ArrangementRequest(here, OP_1, ONE_ON_TOP, null, 0)
        val pending = accepted(ready(here, null), request)
        val misdelivered = store.confirm(d, ONE_ON_TOP, null, 0, OP_2)
        recorded(misdelivered, "the same arrangement under another operation")
        assertState(pending.complete(EPOCH_A, OP_1, misdelivered), Failed, here, null, request, ReceiptMismatch)
        assertStored(store, d, ONE_ON_TOP, null, 1, OP_2)
    }

    // 20
    @Test fun aRealReceiptAtAnotherRevisionIsNotKept() = runBlocking<Unit> {
        val store = open()
        val d = fresh(store, "20")
        val saved = seed(store, d, TWO_ON_TOP, OP_1)
        val here = ArrangementContext(EPOCH_A, d)
        val request = ArrangementRequest(here, OP_2, ONE_ON_TOP, TWO_ON_TOP, 1)
        val pending = accepted(ready(here, saved), request)
        recorded(store.confirm(d, SIDE, TWO_ON_TOP, 1, OP_3), "an intervening write")
        val misdelivered = store.confirm(d, ONE_ON_TOP, TWO_ON_TOP, 2, OP_2)
        assertRecord("the later receipt", recorded(misdelivered, "the same arrangement at revision 2"), d, ONE_ON_TOP,
            TWO_ON_TOP, 3, OP_2)
        assertState(pending.complete(EPOCH_A, OP_2, misdelivered), Failed, here, saved, request, ReceiptMismatch)
        assertStored(store, d, ONE_ON_TOP, TWO_ON_TOP, 3, OP_2)
    }

    // 21
    @Test fun aReplyUnderAnotherEpochChangesNothing() = runBlocking<Unit> {
        val store = open()
        val d = fresh(store, "21")
        val here = ArrangementContext(EPOCH_A, d)
        val request = ArrangementRequest(here, OP_1, TWO_ON_TOP, null, 0)
        val pending = accepted(ready(here, null), request)
        val reply = store.send(request)
        val receipt = recorded(reply, "the confirm")
        assertSame("another epoch's delivery", pending, pending.complete(EPOCH_B, OP_1, reply))
        assertStored(store, d, TWO_ON_TOP, null, 1, OP_1)
        assertState(pending.complete(EPOCH_A, OP_1, reply), Kept, here, receipt)
    }

    // 22
    @Test fun aReplyForAnotherOperationChangesNothing() = runBlocking<Unit> {
        val store = open()
        val d = fresh(store, "22")
        val here = ArrangementContext(EPOCH_A, d)
        val request = ArrangementRequest(here, OP_1, TWO_ON_TOP, null, 0)
        val pending = accepted(ready(here, null), request)
        val reply = store.send(request)
        recorded(reply, "the confirm")
        assertSame("another operation's delivery", pending, pending.complete(EPOCH_A, OP_2, reply))
        assertSame("another operation's lost reply", pending, pending.lostReply(EPOCH_A, OP_2))
        assertState(pending, Pending, here, null, request)
        assertStored(store, d, TWO_ON_TOP, null, 1, OP_1)
    }

    // ---- 23–28: a replaced owner ----------------------------------------------------------------------------------

    // 23
    @Test fun aNewOwnerFromAnActualRereadWithdrawsThePendingRequest() = runBlocking<Unit> {
        val store = open()
        val d = fresh(store, "23")
        val here = ArrangementContext(EPOCH_A, d)
        val request = ArrangementRequest(here, OP_1, TWO_ON_TOP, null, 0)
        val pending = accepted(ready(here, null), request)
        recorded(store.send(request), "the send whose reply never arrives")
        val reread = store.read(d)
        assertRecord("the new owner's read", reread, d, TWO_ON_TOP, null, 1, OP_1)
        val renewed = ArrangementContext(EPOCH_B, d)
        assertState(pending.invalidate(renewed, reread), Ready, renewed, reread, withdrawn = request)
    }

    // 24
    @Test fun aNewOwnerAfterUnknownWithdrawsTheRequest() = runBlocking<Unit> {
        val store = open()
        val d = fresh(store, "24")
        val here = ArrangementContext(EPOCH_A, d)
        val request = ArrangementRequest(here, OP_1, SIDE, null, 0)
        val pending = accepted(ready(here, null), request)
        recorded(store.send(request), "the send whose reply is dropped")
        val unknown = pending.lostReply(EPOCH_A, OP_1)
        val reread = store.read(d)
        assertRecord("the new owner's read", reread, d, SIDE, null, 1, OP_1)
        val renewed = ArrangementContext(EPOCH_B, d)
        assertState(unknown.invalidate(renewed, reread), Ready, renewed, reread, withdrawn = request)
    }

    // 25
    @Test fun theOldOwnersSuccessIsIgnoredByTheNewOwner() = runBlocking<Unit> {
        val store = open()
        val d = fresh(store, "25")
        val here = ArrangementContext(EPOCH_A, d)
        val request = ArrangementRequest(here, OP_1, TWO_ON_TOP, null, 0)
        val pending = accepted(ready(here, null), request)
        val reply = store.send(request)
        recorded(reply, "the old owner's confirm")
        val moved = pending.invalidate(ArrangementContext(EPOCH_B, d), store.read(d))
        assertSame("the old owner's success", moved, moved.complete(EPOCH_A, OP_1, reply))
        assertSame("the old owner's lost reply", moved, moved.lostReply(EPOCH_A, OP_1))
        assertStored(store, d, TWO_ON_TOP, null, 1, OP_1)
    }

    // 26
    @Test fun anOperationReusedByANewOwnerTakesOnlyTheNewReply() = runBlocking<Unit> {
        val store = open()
        val d = fresh(store, "26")
        val here = ArrangementContext(EPOCH_A, d)
        val old = ArrangementRequest(here, OP_1, ONE_ON_TOP, null, 0)
        val renewed = ArrangementContext(EPOCH_B, d)
        val moved = accepted(ready(here, null), old).invalidate(renewed, null)
        assertState(moved, Ready, renewed, null, withdrawn = old)
        val again = ArrangementRequest(renewed, OP_1, ONE_ON_TOP, null, 0)
        val pending = accepted(moved, again)
        val reply = store.send(again)
        val receipt = recorded(reply, "the new owner's confirm")
        assertSame("the old epoch's delivery", pending, pending.complete(EPOCH_A, OP_1, reply))
        assertState(pending.complete(EPOCH_B, OP_1, reply), Kept, renewed, receipt, withdrawn = old)
        assertStored(store, d, ONE_ON_TOP, null, 1, OP_1)
    }

    // 27
    @Test fun theSameOwnerCannotBeReplaced() = runBlocking<Unit> {
        val store = open()
        val d = fresh(store, "27")
        val saved = seed(store, d, TWO_ON_TOP, OP_1)
        val here = ArrangementContext(EPOCH_A, d)
        val pending = accepted(ready(here, saved), ArrangementRequest(here, OP_2, SIDE, TWO_ON_TOP, 1))
        assertSame("the same owner", pending, pending.invalidate(here, store.read(d)))
        assertStored(store, d, TWO_ON_TOP, null, 1, OP_1)
    }

    // 28
    @Test fun anotherSetsRecordCannotReplaceTheOwner() = runBlocking<Unit> {
        val store = open()
        val d = fresh(store, "28a")
        val other = fresh(store, "28b")
        val otherRecord = seed(store, other, SIDE, OP_3)
        val here = ArrangementContext(EPOCH_A, d)
        val pending = accepted(ready(here, null), ArrangementRequest(here, OP_1, TWO_ON_TOP, null, 0))
        assertSame("another set's record", pending, pending.invalidate(ArrangementContext(EPOCH_B, d), otherRecord))
        assertNull("this set is still empty", store.read(d))
        assertStored(store, other, SIDE, null, 1, OP_3)
    }

    // ---- 29–32: what comes after -----------------------------------------------------------------------------------

    // 29
    @Test fun afterKeptAnExplicitSecondConfirmIsSentAndKept() = runBlocking<Unit> {
        val store = open()
        val d = fresh(store, "29")
        val here = ArrangementContext(EPOCH_A, d)
        val first = ArrangementRequest(here, OP_1, TWO_ON_TOP, null, 0)
        val firstPending = accepted(ready(here, null), first)
        val firstReply = store.send(first)
        val firstReceipt = recorded(firstReply, "the first confirm")
        val kept = firstPending.complete(EPOCH_A, OP_1, firstReply)
        assertState(kept, Kept, here, firstReceipt)
        val second = ArrangementRequest(here, OP_2, SINGLE, TWO_ON_TOP, 1)
        val pending = accepted(kept, second)
        val reply = store.send(second)
        val receipt = recorded(reply, "the second confirm")
        assertState(pending.complete(EPOCH_A, OP_2, reply), Kept, here, receipt)
        assertStored(store, d, SINGLE, TWO_ON_TOP, 2, OP_2)
    }

    // 30
    @Test fun aConflictSendsNothingUntilANewOwnerRereads() = runBlocking<Unit> {
        val store = open()
        val d = fresh(store, "30")
        val saved = seed(store, d, TWO_ON_TOP, OP_1)
        val here = ArrangementContext(EPOCH_A, d)
        val request = ArrangementRequest(here, OP_2, ONE_ON_TOP, TWO_ON_TOP, 1)
        val pending = accepted(ready(here, saved), request)
        recorded(store.confirm(d, SIDE, TWO_ON_TOP, 1, OP_3), "the competing write")
        val reply = store.send(request)
        val current = conflict(reply, "the stale request")
        val failed = pending.complete(EPOCH_A, OP_2, reply)
        assertState(failed, Failed, here, saved, request, Conflict, current)
        assertStored(store, d, SIDE, TWO_ON_TOP, 2, OP_3)
        val renewed = ArrangementContext(EPOCH_B, d)
        val reread = store.read(d)
        val replaced = failed.invalidate(renewed, reread)
        assertState(replaced, Ready, renewed, reread, withdrawn = request)
        val chosen = ArrangementRequest(renewed, OP_4, ONE_ON_TOP, SIDE, 2)
        val chosenPending = accepted(replaced, chosen)
        val chosenReply = store.send(chosen)
        val receipt = recorded(chosenReply, "the user's new confirm")
        assertState(chosenPending.complete(EPOCH_B, OP_4, chosenReply), Kept, renewed, receipt, withdrawn = request)
        assertStored(store, d, ONE_ON_TOP, SIDE, 3, OP_4)
    }

    // 31
    @Test fun twoSetsOfScreensKeepTheirOwnRecords() = runBlocking<Unit> {
        val store = open()
        val one = fresh(store, "31a")
        val two = fresh(store, "31b")
        val hereOne = ArrangementContext(EPOCH_A, one)
        val hereTwo = ArrangementContext(EPOCH_A, two)
        val first = ArrangementRequest(hereOne, OP_1, TWO_ON_TOP, null, 0)
        val firstPending = accepted(ready(hereOne, null), first)
        val firstReply = store.send(first)
        val keptOne = firstPending.complete(EPOCH_A, OP_1, firstReply)
        assertState(keptOne, Kept, hereOne, recorded(firstReply, "the first set's confirm"))
        val second = ArrangementRequest(hereTwo, OP_1, SIDE, null, 0)
        val secondPending = accepted(ready(hereTwo, null), second)
        val secondReply = store.send(second)
        val keptTwo = secondPending.complete(EPOCH_A, OP_1, secondReply)
        assertState(keptTwo, Kept, hereTwo, recorded(secondReply, "the second set's confirm"))
        val third = ArrangementRequest(hereTwo, OP_2, SINGLE, SIDE, 1)
        val thirdPending = accepted(keptTwo, third)
        val thirdReply = store.send(third)
        val receipt = recorded(thirdReply, "the second set's next confirm")
        assertState(thirdPending.complete(EPOCH_A, OP_2, thirdReply), Kept, hereTwo, receipt)
        assertStored(store, one, TWO_ON_TOP, null, 1, OP_1)
        assertStored(store, two, SINGLE, SIDE, 2, OP_2)
    }

    // 32
    @Test fun aKeptUnknownConfirmIgnoresRepeatsAndEarlierStatesStayAsTheyWere() = runBlocking<Unit> {
        val store = open()
        val d = fresh(store, "32")
        val here = ArrangementContext(EPOCH_A, d)
        val request = ArrangementRequest(here, OP_1, ONE_ON_TOP, null, 0)
        val pending = accepted(ready(here, null), request)
        val reply = store.send(request)
        val receipt = recorded(reply, "the confirm")
        val unknown = pending.lostReply(EPOCH_A, OP_1)
        val kept = unknown.complete(EPOCH_A, OP_1, reply)
        assertState(kept, Kept, here, receipt)
        assertSame("a repeated success", kept, kept.complete(EPOCH_A, OP_1, reply))
        assertSame("a repeated lost reply", kept, kept.lostReply(EPOCH_A, OP_1))
        assertState(pending, Pending, here, null, request)
        assertState(unknown, Unknown, here, null, request)
        assertStored(store, d, ONE_ON_TOP, null, 1, OP_1)
    }

    private companion object {
        val EPOCH_A: UUID = UUID.fromString("00000000-0000-4000-8000-0000000159a1")
        val EPOCH_B: UUID = UUID.fromString("00000000-0000-4000-8000-0000000159b1")
        val OP_1: UUID = UUID.fromString("00000000-0000-4000-8000-000000015901")
        val OP_2: UUID = UUID.fromString("00000000-0000-4000-8000-000000015902")
        val OP_3: UUID = UUID.fromString("00000000-0000-4000-8000-000000015903")
        val OP_4: UUID = UUID.fromString("00000000-0000-4000-8000-000000015904")
        const val TWO_ON_TOP = "159|two-on-top"
        const val ONE_ON_TOP = "159|one-on-top"
        const val SIDE = "159|side-by-side"
        const val SINGLE = "159|single"
        /** One byte over the store's 8 KiB limit (ASCII, so characters are bytes). */
        const val OVERSIZED_BYTES = 8 * 1024 + 1
    }
}
