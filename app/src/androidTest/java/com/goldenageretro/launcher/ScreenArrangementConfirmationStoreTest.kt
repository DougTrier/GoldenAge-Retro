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
import com.goldenageretro.hardware.Arrangement
import com.goldenageretro.hardware.ArrangementCodec
import com.goldenageretro.hardware.ArrangementState
import com.goldenageretro.hardware.ArrangementState.Previewing
import com.goldenageretro.hardware.ArrangementState.Settled
import com.goldenageretro.hardware.ContentRoles
import com.goldenageretro.hardware.DisplaySignature
import com.goldenageretro.hardware.Label
import com.goldenageretro.hardware.PhysicalLayout
import com.goldenageretro.hardware.PreviewOutcome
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
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The preview-to-receipt composition against the real store (baseline 163; INV-19/21/22/23/24/40/48/49/51/52/65/69/
 * 89/90/91/92/96/127/129/130/288/321/329/330): each request ScreenArrangementConfirmation prepares is sent to the app's
 * own DisplayArrangements, and the store's actual reply is delivered back, held back or misdelivered on purpose; the
 * store's own readback is checked around every relevant event. The earlier arrangement and its Undo stay in effect
 * until an exact receipt is Kept; refusals and a lost reply never become saved; nothing is retried or rebased; a
 * replaced owner's late replies change nothing, even under a reused operation ID.
 *
 * Runs only in Sol's disposable qualification clone: the store is the app's fixed database. Each method files records
 * under fresh configurations ("163|" plus a random fixture UUID), at most three records on one configuration and two
 * configurations per method, and deletes nothing. Arrangements, wire texts, epochs, operations, revisions and every
 * expected state are literals; a held-back reply is a deliberate non-delivery of a completed result, not coroutine
 * cancellation or process death. StoreChanged and ConstraintRefused cannot be produced through the public store and
 * are left uncovered here. Not ScreenSetupPanel, its UI or the screens.
 */
@RunWith(AndroidJUnit4::class)
class ScreenArrangementConfirmationStoreTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    private val upper = DisplaySignature("Panel 163 A", true, 68 to 120, null, "Upper")
    private val lower = DisplaySignature("Panel 163 B", false, 69 to 121, null, "Lower")
    private val screens = mapOf(Label.One to upper, Label.Two to lower)
    private val a = arrangement(PhysicalLayout.Vertical(Label.One, Label.Two), Label.One, Label.Two)
    private val b = arrangement(PhysicalLayout.Vertical(Label.Two, Label.One), Label.One, Label.Two)
    private val c = arrangement(PhysicalLayout.Vertical(Label.One, Label.Two), Label.Two, Label.One)
    private val s = arrangement(PhysicalLayout.SideBySide(Label.One, Label.Two), Label.One, Label.Two)

    private fun arrangement(layout: PhysicalLayout, games: Label, library: Label) =
        Arrangement(screens, layout, ContentRoles(games, library))

    @Before fun wireTextsAreTheCodecs() {
        assertEquals("fixture: A's wire text", A_TEXT, ArrangementCodec.encode(a))
        assertEquals("fixture: B's wire text", B_TEXT, ArrangementCodec.encode(b))
        assertEquals("fixture: C's wire text", C_TEXT, ArrangementCodec.encode(c))
        assertEquals("fixture: S's wire text", S_TEXT, ArrangementCodec.encode(s))
    }

    // ---- the real store -----------------------------------------------------------------------------------------

    private suspend fun open() = DisplayArrangements.open(context)

    /** A configuration no other method or run uses; its digest is an input identity, not an expectation. */
    private suspend fun fresh(store: DisplayArrangements, tag: String): String {
        val digest = DisplayArrangements.configurationDigest("163|${UUID.randomUUID()}|$tag")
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

    /** A written before the owner starts: A from nothing at revision 0 by operation 1; returns the store's read. */
    private suspend fun seedA(store: DisplayArrangements, digest: String): DisplayArrangementRecord {
        recorded(store.confirm(digest, A_TEXT, null, 0, OP_1), "the seed")
        val read = store.read(digest)
        assertRecord("the seeded record", read, digest, A_TEXT, null, 1, OP_1)
        return read!!
    }

    // ---- the composition ----------------------------------------------------------------------------------------

    private fun start(context: ArrangementContext, read: DisplayArrangementRecord?, settled: Settled):
        ScreenArrangementConfirmation {
        val started = ScreenArrangementConfirmation.start(context, read, settled)
        assertTrue("precondition: the composition starts", started != null)
        return started!!
    }

    private fun assertState(confirmation: ScreenArrangementConfirmation, preview: ArrangementState,
        status: AcknowledgementStatus, context: ArrangementContext, durable: DisplayArrangementRecord?,
        request: ArrangementRequest? = null, candidate: Arrangement? = null, restore: Settled? = null,
        withdrawn: Arrangement? = null, failure: AcknowledgementFailure? = null,
        conflict: DisplayArrangementRecord? = null) {
        assertEquals("preview in effect", preview, confirmation.preview)
        assertEquals("status", status, confirmation.acknowledgement.status)
        assertEquals("context", context, confirmation.acknowledgement.context)
        assertEquals("acknowledged record", durable, confirmation.acknowledgement.durable)
        assertEquals("outstanding request", request, confirmation.acknowledgement.request)
        assertEquals("failure", failure, confirmation.acknowledgement.failure)
        assertEquals("conflict evidence", conflict, confirmation.acknowledgement.conflict)
        assertEquals("waiting arrangement", candidate, confirmation.candidate)
        assertEquals("restore point", restore, confirmation.restore)
        assertEquals("withdrawn draft", withdrawn, confirmation.withdrawn)
    }

    private fun assertIgnored(event: String, before: ScreenArrangementConfirmation, step: ConfirmationStep) {
        assertSame("$event keeps the same instance", before, step.confirmation)
        assertEquals("$event outcome", ConfirmationOutcome.Ignored, step.outcome)
        assertNull("$event sends nothing", step.dispatch)
    }

    private fun assertOutcome(event: String, outcome: ConfirmationOutcome, step: ConfirmationStep) =
        assertEquals("$event outcome", outcome, step.outcome)

    /** The fixture after [seedA]: started from the read A, previewing [candidate] from 1 000 ms. */
    private fun previewing(here: ArrangementContext, read: DisplayArrangementRecord, settled: Settled,
        candidate: Arrangement): ScreenArrangementConfirmation {
        val step = start(here, read, settled).propose(candidate, 1_000, false)
        assertOutcome("propose", ConfirmationOutcome.Preview(PreviewOutcome.Previewing), step)
        assertState(step.confirmation, Previewing(candidate, settled, 16_000, 0), Ready, here, read)
        return step.confirmation
    }

    /** [candidate] kept at 2 000 under operation 2: Pending, A still in effect, [sent] the one dispatch. */
    private fun pending(here: ArrangementContext, read: DisplayArrangementRecord, settled: Settled,
        candidate: Arrangement, sent: ArrangementRequest): ScreenArrangementConfirmation {
        val step = previewing(here, read, settled, candidate).keep(2_000, OP_2, true)
        assertOutcome("keep at 2000", ConfirmationOutcome.Prepared(sent), step)
        assertEquals("the one dispatch", sent, step.dispatch)
        assertState(step.confirmation, settled, Pending, here, read, sent, candidate, settled)
        assertSame("the earlier settled state stays in effect", settled, step.confirmation.preview)
        return step.confirmation
    }

    // ---- 01–07: start and preview, nothing written ------------------------------------------------------------------

    // 01
    @Test fun anEmptyStoreStartsWithNothingAndWritesNothing() = runBlocking<Unit> {
        val store = open()
        val d = fresh(store, "01")
        val here = ArrangementContext(EPOCH_A, d)
        val empty = Settled(null, null)
        assertState(start(here, null, empty), Settled(null, null), Ready, here, null)
        assertNull("nothing was written", store.read(d))
    }

    // 02
    @Test fun aStoredArrangementAndUndoStartExactly() = runBlocking<Unit> {
        val store = open()
        val d = fresh(store, "02")
        seedA(store, d)
        recorded(store.confirm(d, B_TEXT, A_TEXT, 1, OP_2), "B from A")
        val read = store.read(d)
        assertRecord("the read", read, d, B_TEXT, A_TEXT, 2, OP_2)
        val here = ArrangementContext(EPOCH_A, d)
        val settled = Settled(b, a)
        val started = start(here, read, settled)
        assertState(started, Settled(b, a), Ready, here, read)
        assertSame("the read record", read, started.acknowledgement.durable)
        assertStored(store, d, B_TEXT, A_TEXT, 2, OP_2)
    }

    // 03
    @Test fun aTimelyPreviewWritesNothing() = runBlocking<Unit> {
        val store = open()
        val d = fresh(store, "03")
        previewing(ArrangementContext(EPOCH_A, d), seedA(store, d), Settled(a, null), b)
        assertStored(store, d, A_TEXT, null, 1, OP_1)
    }

    // 04
    @Test fun aKeepAtTheDeadlineRevertsAndWritesNothing() = runBlocking<Unit> {
        val store = open()
        val d = fresh(store, "04")
        val here = ArrangementContext(EPOCH_A, d)
        val read = seedA(store, d)
        val settledA = Settled(a, null)
        val step = previewing(here, read, settledA, b).keep(16_000, OP_2, true)
        assertOutcome("keep at 16000", ConfirmationOutcome.Preview(PreviewOutcome.Reverted), step)
        assertNull("nothing is sent", step.dispatch)
        assertState(step.confirmation, Settled(a, null), Ready, here, read)
        assertStored(store, d, A_TEXT, null, 1, OP_1)
    }

    // 05
    @Test fun aLateKeepRevertsAndWritesNothing() = runBlocking<Unit> {
        val store = open()
        val d = fresh(store, "05")
        val here = ArrangementContext(EPOCH_A, d)
        val read = seedA(store, d)
        val step = previewing(here, read, Settled(a, null), b).keep(16_001, OP_2, true)
        assertOutcome("keep at 16001", ConfirmationOutcome.Preview(PreviewOutcome.Reverted), step)
        assertNull("nothing is sent", step.dispatch)
        assertState(step.confirmation, Settled(a, null), Ready, here, read)
        assertStored(store, d, A_TEXT, null, 1, OP_1)
    }

    // 06
    @Test fun aCancelBeforeKeepWritesNothing() = runBlocking<Unit> {
        val store = open()
        val d = fresh(store, "06")
        val here = ArrangementContext(EPOCH_A, d)
        val read = seedA(store, d)
        val settledA = Settled(a, null)
        val step = previewing(here, read, settledA, b).cancel()
        assertOutcome("cancel", ConfirmationOutcome.Preview(PreviewOutcome.Reverted), step)
        assertState(step.confirmation, Settled(a, null), Ready, here, read)
        assertSame("the earlier settled state", settledA, step.confirmation.preview)
        assertStored(store, d, A_TEXT, null, 1, OP_1)
    }

    // 07
    @Test fun aKeepWithoutAStoreKeepsThePreviewAndWritesNothing() = runBlocking<Unit> {
        val store = open()
        val d = fresh(store, "07")
        val here = ArrangementContext(EPOCH_A, d)
        val read = seedA(store, d)
        val previewing = previewing(here, read, Settled(a, null), b)
        val step = previewing.keep(2_000, OP_2, false)
        assertSame("the same instance", previewing, step.confirmation)
        assertOutcome("keep without a store", ConfirmationOutcome.Blocked, step)
        assertNull("nothing is sent", step.dispatch)
        assertStored(store, d, A_TEXT, null, 1, OP_1)
    }

    // ---- 08–14: Keep and the real receipt -------------------------------------------------------------------------

    // 08
    @Test fun aKeptChoiceTakesEffectOnlyOnTheRealReceipt() = runBlocking<Unit> {
        val store = open()
        val d = fresh(store, "08")
        val here = ArrangementContext(EPOCH_A, d)
        val read = seedA(store, d)
        val sent = ArrangementRequest(here, OP_2, B_TEXT, A_TEXT, 1)
        val waiting = pending(here, read, Settled(a, null), b, sent)
        assertStored(store, d, A_TEXT, null, 1, OP_1)
        val reply = store.send(sent)
        val receipt = recorded(reply, "the confirm")
        assertRecord("the receipt", receipt, d, B_TEXT, A_TEXT, 2, OP_2)
        val kept = waiting.complete(EPOCH_A, OP_2, reply)
        assertOutcome("Recorded", ConfirmationOutcome.Answered, kept)
        assertState(kept.confirmation, Settled(b, a), Kept, here, receipt)
        assertStored(store, d, B_TEXT, A_TEXT, 2, OP_2)
    }

    // 09
    @Test fun anExactReplaysAlreadyRecordedIsTheSameSuccess() = runBlocking<Unit> {
        val store = open()
        val d = fresh(store, "09")
        val here = ArrangementContext(EPOCH_A, d)
        val read = seedA(store, d)
        val sent = ArrangementRequest(here, OP_2, B_TEXT, A_TEXT, 1)
        val waiting = pending(here, read, Settled(a, null), b, sent)
        recorded(store.send(sent), "the first send, not delivered")
        val replay = store.send(sent)
        val receipt = already(replay, "the exact replay")
        assertRecord("the replay's receipt", receipt, d, B_TEXT, A_TEXT, 2, OP_2)
        assertState(waiting.complete(EPOCH_A, OP_2, replay).confirmation, Settled(b, a), Kept, here, receipt)
        assertStored(store, d, B_TEXT, A_TEXT, 2, OP_2)
    }

    // 10
    @Test fun aLayoutChoiceIsKeptWithItsRolesUnchanged() = runBlocking<Unit> {
        val store = open()
        val d = fresh(store, "10")
        val here = ArrangementContext(EPOCH_A, d)
        val read = seedA(store, d)
        val sent = ArrangementRequest(here, OP_2, S_TEXT, A_TEXT, 1)
        val waiting = pending(here, read, Settled(a, null), s, sent)
        val reply = store.send(sent)
        val receipt = recorded(reply, "the side-by-side confirm")
        assertRecord("the receipt", receipt, d, S_TEXT, A_TEXT, 2, OP_2)
        val kept = waiting.complete(EPOCH_A, OP_2, reply).confirmation
        assertState(kept, Settled(s, a), Kept, here, receipt)
        assertEquals("roles unchanged", ContentRoles(Label.One, Label.Two), (kept.preview as Settled).confirmed?.roles)
        assertStored(store, d, S_TEXT, A_TEXT, 2, OP_2)
    }

    // 11
    @Test fun aRolesChoiceIsKeptWithItsLayoutUnchanged() = runBlocking<Unit> {
        val store = open()
        val d = fresh(store, "11")
        val here = ArrangementContext(EPOCH_A, d)
        val read = seedA(store, d)
        val sent = ArrangementRequest(here, OP_2, C_TEXT, A_TEXT, 1)
        val waiting = pending(here, read, Settled(a, null), c, sent)
        val reply = store.send(sent)
        val receipt = recorded(reply, "the roles confirm")
        assertRecord("the receipt", receipt, d, C_TEXT, A_TEXT, 2, OP_2)
        val kept = waiting.complete(EPOCH_A, OP_2, reply).confirmation
        assertState(kept, Settled(c, a), Kept, here, receipt)
        assertEquals("layout unchanged", PhysicalLayout.Vertical(Label.One, Label.Two),
            (kept.preview as Settled).confirmed?.layout)
        assertStored(store, d, C_TEXT, A_TEXT, 2, OP_2)
    }

    // 12
    @Test fun aRepeatedKeepWhilePendingSendsAndWritesNothingMore() = runBlocking<Unit> {
        val store = open()
        val d = fresh(store, "12")
        val here = ArrangementContext(EPOCH_A, d)
        val read = seedA(store, d)
        val sent = ArrangementRequest(here, OP_2, B_TEXT, A_TEXT, 1)
        val waiting = pending(here, read, Settled(a, null), b, sent)
        recorded(store.send(sent), "the one dispatch")
        assertIgnored("keep again", waiting, waiting.keep(3_000, OP_2, true))
        assertStored(store, d, B_TEXT, A_TEXT, 2, OP_2)
    }

    // 13
    @Test fun aKeepUnderAnotherOperationWhilePendingSendsNothing() = runBlocking<Unit> {
        val store = open()
        val d = fresh(store, "13")
        val here = ArrangementContext(EPOCH_A, d)
        val read = seedA(store, d)
        val waiting = pending(here, read, Settled(a, null), b, ArrangementRequest(here, OP_2, B_TEXT, A_TEXT, 1))
        assertIgnored("keep under operation 3", waiting, waiting.keep(3_000, OP_3, true))
        assertStored(store, d, A_TEXT, null, 1, OP_1)
    }

    // 14
    @Test fun previewEventsWhilePendingChangeNothing() = runBlocking<Unit> {
        val store = open()
        val d = fresh(store, "14")
        val here = ArrangementContext(EPOCH_A, d)
        val read = seedA(store, d)
        val waiting = pending(here, read, Settled(a, null), b, ArrangementRequest(here, OP_2, B_TEXT, A_TEXT, 1))
        assertIgnored("propose", waiting, waiting.propose(c, 3_000, false))
        assertIgnored("tick", waiting, waiting.tick(99_000))
        assertIgnored("cancel", waiting, waiting.cancel())
        assertStored(store, d, A_TEXT, null, 1, OP_1)
    }

    // ---- 15–19: the store's refusals and misdelivered receipts -----------------------------------------------------

    // 15
    @Test fun aRealCompetingWriteIsAConflictWithEvidenceOnly() = runBlocking<Unit> {
        val store = open()
        val d = fresh(store, "15")
        val here = ArrangementContext(EPOCH_A, d)
        val read = seedA(store, d)
        val settledA = Settled(a, null)
        val sent = ArrangementRequest(here, OP_2, B_TEXT, A_TEXT, 1)
        val waiting = pending(here, read, settledA, b, sent)
        recorded(store.confirm(d, C_TEXT, A_TEXT, 1, OP_3), "the competing write")
        val reply = store.send(sent)
        val current = conflict(reply, "the stale confirm")
        assertRecord("the conflict's record", current, d, C_TEXT, A_TEXT, 2, OP_3)
        val failed = waiting.complete(EPOCH_A, OP_2, reply).confirmation
        assertState(failed, Settled(a, null), Failed, here, read, sent, b, settledA, failure = Conflict,
            conflict = current)
        assertSame("A stays in effect", settledA, failed.preview)
        assertStored(store, d, C_TEXT, A_TEXT, 2, OP_3)
    }

    // 16
    @Test fun aReusedOperationWithAnotherArrangementIsAMismatch() = runBlocking<Unit> {
        val store = open()
        val d = fresh(store, "16")
        val here = ArrangementContext(EPOCH_A, d)
        val empty = Settled(null, null)
        val sent = ArrangementRequest(here, OP_2, B_TEXT, null, 0)
        val previewed = start(here, null, empty).propose(b, 1_000, false).confirmation
        val step = previewed.keep(2_000, OP_2, true)
        assertOutcome("keep", ConfirmationOutcome.Prepared(sent), step)
        recorded(store.confirm(d, C_TEXT, null, 0, OP_2), "another writer under operation 2")
        val reply = store.send(sent)
        assertSame("the store's reply", DisplayArrangementResult.OperationMismatch, reply)
        assertState(step.confirmation.complete(EPOCH_A, OP_2, reply).confirmation, Settled(null, null), Failed, here,
            null, sent, b, empty, failure = OperationMismatch)
        assertStored(store, d, C_TEXT, null, 1, OP_2)
    }

    // 17
    @Test fun anIneligibleConfirmFailsAndTheEarlierStateRemains() = runBlocking<Unit> {
        val store = open()
        val d = fresh(store, "17")
        val malformed = ArrangementContext(EPOCH_A, "163-not-a-configuration-digest")
        val empty = Settled(null, null)
        val sent = ArrangementRequest(malformed, OP_2, B_TEXT, null, 0)
        val step = start(malformed, null, empty).propose(b, 1_000, false).confirmation.keep(2_000, OP_2, true)
        assertOutcome("keep", ConfirmationOutcome.Prepared(sent), step)
        val reply = store.send(sent)
        assertSame("the store's reply", DisplayArrangementResult.Ineligible, reply)
        assertState(step.confirmation.complete(EPOCH_A, OP_2, reply).confirmation, Settled(null, null), Failed,
            malformed, null, sent, b, empty, failure = Ineligible)
        assertNull("the fixture's own configuration is still empty", store.read(d))
    }

    // 18
    @Test fun aRealReceiptForAnotherConfigurationIsNeverAdopted() = runBlocking<Unit> {
        val store = open()
        val d = fresh(store, "18a")
        val other = fresh(store, "18b")
        val here = ArrangementContext(EPOCH_A, d)
        val read = seedA(store, d)
        val settledA = Settled(a, null)
        val sent = ArrangementRequest(here, OP_2, B_TEXT, A_TEXT, 1)
        val waiting = pending(here, read, settledA, b, sent)
        val misdelivered = store.confirm(other, B_TEXT, A_TEXT, 0, OP_2)
        assertRecord("the other configuration's receipt", recorded(misdelivered, "the other confirm"), other, B_TEXT,
            A_TEXT, 1, OP_2)
        assertState(waiting.complete(EPOCH_A, OP_2, misdelivered).confirmation, Settled(a, null), Failed, here, read,
            sent, b, settledA, failure = ReceiptMismatch)
        assertStored(store, d, A_TEXT, null, 1, OP_1)
        assertStored(store, other, B_TEXT, A_TEXT, 1, OP_2)
    }

    // 19
    @Test fun aRealReceiptForAnotherOperationIsNeverAdopted() = runBlocking<Unit> {
        val store = open()
        val d = fresh(store, "19")
        val here = ArrangementContext(EPOCH_A, d)
        val read = seedA(store, d)
        val settledA = Settled(a, null)
        val sent = ArrangementRequest(here, OP_2, B_TEXT, A_TEXT, 1)
        val waiting = pending(here, read, settledA, b, sent)
        val misdelivered = store.confirm(d, B_TEXT, A_TEXT, 1, OP_3)
        assertRecord("operation 3's receipt", recorded(misdelivered, "the same choice under operation 3"), d, B_TEXT,
            A_TEXT, 2, OP_3)
        assertState(waiting.complete(EPOCH_A, OP_2, misdelivered).confirmation, Settled(a, null), Failed, here, read,
            sent, b, settledA, failure = ReceiptMismatch)
        assertStored(store, d, B_TEXT, A_TEXT, 2, OP_3)
    }

    // ---- 20–25: a reply held back, and stale replies ---------------------------------------------------------------

    /** Pending B under operation 2, actually committed, its Recorded reply held back; then Unknown. */
    private class Held(val unknown: ScreenArrangementConfirmation, val reply: DisplayArrangementResult,
        val receipt: DisplayArrangementRecord, val sent: ArrangementRequest)

    private suspend fun held(store: DisplayArrangements, d: String, here: ArrangementContext,
        read: DisplayArrangementRecord): Held {
        val settledA = Settled(a, null)
        val sent = ArrangementRequest(here, OP_2, B_TEXT, A_TEXT, 1)
        val waiting = pending(here, read, settledA, b, sent)
        val reply = store.send(sent)
        val receipt = recorded(reply, "the committed confirm whose reply is held back")
        assertRecord("the held receipt", receipt, d, B_TEXT, A_TEXT, 2, OP_2)
        val lost = waiting.lostReply(EPOCH_A, OP_2)
        assertOutcome("lost reply", ConfirmationOutcome.Answered, lost)
        assertState(lost.confirmation, Settled(a, null), Unknown, here, read, sent, b, settledA)
        assertSame("A stays in effect", settledA, lost.confirmation.preview)
        return Held(lost.confirmation, reply, receipt, sent)
    }

    // 20
    @Test fun aHeldBackReplyIsUnknownWhileTheRowReallyExists() = runBlocking<Unit> {
        val store = open()
        val d = fresh(store, "20")
        held(store, d, ArrangementContext(EPOCH_A, d), seedA(store, d))
        assertStored(store, d, B_TEXT, A_TEXT, 2, OP_2)
    }

    // 21
    @Test fun nothingIsSentWhileUnknownAndTheRowIsKept() = runBlocking<Unit> {
        val store = open()
        val d = fresh(store, "21")
        val unknown = held(store, d, ArrangementContext(EPOCH_A, d), seedA(store, d)).unknown
        assertIgnored("keep", unknown, unknown.keep(3_000, OP_3, true))
        assertIgnored("propose", unknown, unknown.propose(c, 3_000, false))
        assertIgnored("interact", unknown, unknown.interact(3_000))
        assertIgnored("tick", unknown, unknown.tick(99_000))
        assertIgnored("cancel", unknown, unknown.cancel())
        assertStored(store, d, B_TEXT, A_TEXT, 2, OP_2)
    }

    // 22
    @Test fun theHeldBackReceiptSettlesAnUnknownConfirm() = runBlocking<Unit> {
        val store = open()
        val d = fresh(store, "22")
        val here = ArrangementContext(EPOCH_A, d)
        val held = held(store, d, here, seedA(store, d))
        val kept = held.unknown.complete(EPOCH_A, OP_2, held.reply)
        assertOutcome("the held reply", ConfirmationOutcome.Answered, kept)
        assertState(kept.confirmation, Settled(b, a), Kept, here, held.receipt)
        assertStored(store, d, B_TEXT, A_TEXT, 2, OP_2)
    }

    // 23
    @Test fun anExactReplayOfTheUnknownRequestSettlesIt() = runBlocking<Unit> {
        val store = open()
        val d = fresh(store, "23")
        val here = ArrangementContext(EPOCH_A, d)
        val held = held(store, d, here, seedA(store, d))
        val replay = store.send(held.sent)
        val receipt = already(replay, "the exact replay")
        assertRecord("the replay's receipt", receipt, d, B_TEXT, A_TEXT, 2, OP_2)
        assertState(held.unknown.complete(EPOCH_A, OP_2, replay).confirmation, Settled(b, a), Kept, here, receipt)
        assertStored(store, d, B_TEXT, A_TEXT, 2, OP_2)
    }

    // 24
    @Test fun aRealReceiptUnderAnotherEpochIsIgnored() = runBlocking<Unit> {
        val store = open()
        val d = fresh(store, "24")
        val here = ArrangementContext(EPOCH_A, d)
        val read = seedA(store, d)
        val sent = ArrangementRequest(here, OP_2, B_TEXT, A_TEXT, 1)
        val waiting = pending(here, read, Settled(a, null), b, sent)
        val reply = store.send(sent)
        val receipt = recorded(reply, "the confirm")
        assertIgnored("another epoch", waiting, waiting.complete(EPOCH_B, OP_2, reply))
        assertStored(store, d, B_TEXT, A_TEXT, 2, OP_2)
        assertState(waiting.complete(EPOCH_A, OP_2, reply).confirmation, Settled(b, a), Kept, here, receipt)
    }

    // 25
    @Test fun aRealReceiptUnderAnotherOperationIsIgnored() = runBlocking<Unit> {
        val store = open()
        val d = fresh(store, "25")
        val here = ArrangementContext(EPOCH_A, d)
        val read = seedA(store, d)
        val sent = ArrangementRequest(here, OP_2, B_TEXT, A_TEXT, 1)
        val waiting = pending(here, read, Settled(a, null), b, sent)
        val reply = store.send(sent)
        recorded(reply, "the confirm")
        assertIgnored("another operation", waiting, waiting.complete(EPOCH_A, OP_3, reply))
        assertIgnored("another operation's lost reply", waiting, waiting.lostReply(EPOCH_A, OP_3))
        assertStored(store, d, B_TEXT, A_TEXT, 2, OP_2)
    }

    // ---- 26–30: a replaced owner and consistent reads ------------------------------------------------------------

    // 26
    @Test fun aNewOwnerTakesTheOtherOwnersCommittedChoiceAndWithdrawsTheWaitingOne() = runBlocking<Unit> {
        val store = open()
        val d = fresh(store, "26")
        val here = ArrangementContext(EPOCH_A, d)
        val read = seedA(store, d)
        val waiting = pending(here, read, Settled(a, null), b, ArrangementRequest(here, OP_2, B_TEXT, A_TEXT, 1))
        recorded(store.confirm(d, C_TEXT, A_TEXT, 1, OP_3), "the other owner's committed choice")
        val reread = store.read(d)
        assertRecord("the new owner's read", reread, d, C_TEXT, A_TEXT, 2, OP_3)
        assertEquals("the read decodes to C", c, ArrangementCodec.decode(reread!!.encoded))
        val renewed = ArrangementContext(EPOCH_B, d)
        val settled = Settled(c, a)
        val step = waiting.replace(renewed, reread, settled)
        assertOutcome("replace", ConfirmationOutcome.Replaced, step)
        assertNull("nothing is sent", step.dispatch)
        assertState(step.confirmation, Settled(c, a), Ready, renewed, reread, withdrawn = b)
        assertSame("the new owner's settled state", settled, step.confirmation.preview)
        assertStored(store, d, C_TEXT, A_TEXT, 2, OP_3)
    }

    /** [held] replaced by a new owner (epoch B) from the actual read of the committed B, decoded as Settled(B, A). */
    private suspend fun replacedAfterUnknown(store: DisplayArrangements, d: String, held: Held):
        ScreenArrangementConfirmation {
        val reread = store.read(d)
        assertRecord("the new owner's read", reread, d, B_TEXT, A_TEXT, 2, OP_2)
        assertEquals("the read decodes to B", b, ArrangementCodec.decode(reread!!.encoded))
        assertEquals("its previous decodes to A", a, ArrangementCodec.decode(reread.previousEncoded!!))
        val renewed = ArrangementContext(EPOCH_B, d)
        val step = held.unknown.replace(renewed, reread, Settled(b, a))
        assertOutcome("replace", ConfirmationOutcome.Replaced, step)
        assertState(step.confirmation, Settled(b, a), Ready, renewed, reread, withdrawn = b)
        return step.confirmation
    }

    // 27
    @Test fun aNewOwnerAfterUnknownStartsFromTheActualCommittedRead() = runBlocking<Unit> {
        val store = open()
        val d = fresh(store, "27")
        replacedAfterUnknown(store, d, held(store, d, ArrangementContext(EPOCH_A, d), seedA(store, d)))
        assertStored(store, d, B_TEXT, A_TEXT, 2, OP_2)
    }

    // 28
    @Test fun theOldOwnersRepliesAreIgnoredEvenUnderAReusedOperation() = runBlocking<Unit> {
        val store = open()
        val d = fresh(store, "28")
        val here = ArrangementContext(EPOCH_A, d)
        val read = seedA(store, d)
        val oldSent = ArrangementRequest(here, OP_2, B_TEXT, A_TEXT, 1)
        val waiting = pending(here, read, Settled(a, null), b, oldSent)
        recorded(store.confirm(d, C_TEXT, A_TEXT, 1, OP_3), "another owner's committed choice")
        val reread = store.read(d)
        assertRecord("the new owner's read", reread, d, C_TEXT, A_TEXT, 2, OP_3)
        val renewed = ArrangementContext(EPOCH_B, d)
        val moved = waiting.replace(renewed, reread, Settled(c, a)).confirmation
        assertState(moved, Settled(c, a), Ready, renewed, reread, withdrawn = b)
        val oldReply = store.send(oldSent)
        assertRecord("the old owner's real reply", conflict(oldReply, "the old owner's late send"), d, C_TEXT,
            A_TEXT, 2, OP_3)
        assertIgnored("the old owner's reply", moved, moved.complete(EPOCH_A, OP_2, oldReply))
        assertIgnored("the old owner's lost reply", moved, moved.lostReply(EPOCH_A, OP_2))
        val reused = ArrangementRequest(renewed, OP_2, B_TEXT, C_TEXT, 2)
        val step = moved.propose(b, 40_000, false).confirmation.keep(41_000, OP_2, true)
        assertOutcome("keep under the reused operation", ConfirmationOutcome.Prepared(reused), step)
        val reply = store.send(reused)
        val receipt = recorded(reply, "the new owner's confirm")
        assertRecord("the new receipt", receipt, d, B_TEXT, C_TEXT, 3, OP_2)
        assertIgnored("the new receipt under the old epoch", step.confirmation,
            step.confirmation.complete(EPOCH_A, OP_2, reply))
        assertState(step.confirmation.complete(EPOCH_B, OP_2, reply).confirmation, Settled(b, c), Kept, renewed,
            receipt, withdrawn = b)
        assertStored(store, d, B_TEXT, C_TEXT, 3, OP_2)
    }

    // 29
    @Test fun aReplacementWhoseSettledStateIsNotTheReadIsRefused() = runBlocking<Unit> {
        val store = open()
        val d = fresh(store, "29")
        val here = ArrangementContext(EPOCH_A, d)
        val read = seedA(store, d)
        val waiting = pending(here, read, Settled(a, null), b, ArrangementRequest(here, OP_2, B_TEXT, A_TEXT, 1))
        val reread = store.read(d)
        assertIgnored("B is not the read A", waiting,
            waiting.replace(ArrangementContext(EPOCH_B, d), reread, Settled(b, null)))
        assertNull("a start from it is refused too",
            ScreenArrangementConfirmation.start(here, reread, Settled(b, null)))
        assertStored(store, d, A_TEXT, null, 1, OP_1)
    }

    // 30
    @Test fun aSettledStateWithTheWrongUndoIsRefused() = runBlocking<Unit> {
        val store = open()
        val d = fresh(store, "30")
        seedA(store, d)
        recorded(store.confirm(d, B_TEXT, A_TEXT, 1, OP_2), "B from A")
        val read = store.read(d)
        assertRecord("the read", read, d, B_TEXT, A_TEXT, 2, OP_2)
        val here = ArrangementContext(EPOCH_A, d)
        assertNull("no Undo", ScreenArrangementConfirmation.start(here, read, Settled(b, null)))
        assertNull("the wrong Undo", ScreenArrangementConfirmation.start(here, read, Settled(b, c)))
        val started = start(here, read, Settled(b, a))
        assertIgnored("a replacement with the wrong Undo", started,
            started.replace(ArrangementContext(EPOCH_B, d), read, Settled(b, c)))
        assertStored(store, d, B_TEXT, A_TEXT, 2, OP_2)
    }

    // ---- 31–32: a new choice after Conflict, and one whole sequence ---------------------------------------------

    // 31
    @Test fun aNewChoiceAfterAConflictIsSentFromTheAcknowledgedBaseAndConflictsAgain() = runBlocking<Unit> {
        val store = open()
        val d = fresh(store, "31")
        val here = ArrangementContext(EPOCH_A, d)
        val read = seedA(store, d)
        val settledA = Settled(a, null)
        val sent = ArrangementRequest(here, OP_2, B_TEXT, A_TEXT, 1)
        val waiting = pending(here, read, settledA, b, sent)
        recorded(store.confirm(d, C_TEXT, A_TEXT, 1, OP_3), "the competing write")
        val first = store.send(sent)
        val evidence = conflict(first, "the stale confirm")
        assertRecord("the first conflict's record", evidence, d, C_TEXT, A_TEXT, 2, OP_3)
        val failed = waiting.complete(EPOCH_A, OP_2, first).confirmation
        assertState(failed, Settled(a, null), Failed, here, read, sent, b, settledA, failure = Conflict,
            conflict = evidence)
        val proposed = failed.propose(s, 30_000, false)
        assertState(proposed.confirmation, Previewing(s, settledA, 45_000, 0), Failed, here, read, sent,
            failure = Conflict, conflict = evidence)
        val chosen = ArrangementRequest(here, OP_4, S_TEXT, A_TEXT, 1)
        val step = proposed.confirmation.keep(31_000, OP_4, true)
        assertOutcome("keep at 31000", ConfirmationOutcome.Prepared(chosen), step)
        val reply = store.send(chosen)
        val current = conflict(reply, "the new choice from the acknowledged base")
        assertRecord("the store's current record", current, d, C_TEXT, A_TEXT, 2, OP_3)
        assertState(step.confirmation.complete(EPOCH_A, OP_4, reply).confirmation, Settled(a, null), Failed, here, read,
            chosen, s, settledA, failure = Conflict, conflict = current)
        assertStored(store, d, C_TEXT, A_TEXT, 2, OP_3)
    }

    // 32
    @Test fun aWholeSequenceEndsInExactlyOneKeptReceipt() = runBlocking<Unit> {
        val store = open()
        val d = fresh(store, "32")
        val here = ArrangementContext(EPOCH_A, d)
        val read = seedA(store, d)
        val settledA = Settled(a, null)
        val previewed = start(here, read, settledA).propose(b, 1_000, false)
        assertState(previewed.confirmation, Previewing(b, settledA, 16_000, 0), Ready, here, read)
        val extended = previewed.confirmation.interact(2_000)
        assertState(extended.confirmation, Previewing(b, settledA, 17_000, 1), Ready, here, read)
        val sent = ArrangementRequest(here, OP_2, B_TEXT, A_TEXT, 1)
        val kept = extended.confirmation.keep(3_000, OP_2, true)
        assertOutcome("keep", ConfirmationOutcome.Prepared(sent), kept)
        assertState(kept.confirmation, Settled(a, null), Pending, here, read, sent, b, settledA)
        assertStored(store, d, A_TEXT, null, 1, OP_1)
        val reply = store.send(sent)
        val receipt = recorded(reply, "the commit")
        assertStored(store, d, B_TEXT, A_TEXT, 2, OP_2)
        val lost = kept.confirmation.lostReply(EPOCH_A, OP_2)
        assertState(lost.confirmation, Settled(a, null), Unknown, here, read, sent, b, settledA)
        val done = lost.confirmation.complete(EPOCH_A, OP_2, reply)
        assertState(done.confirmation, Settled(b, a), Kept, here, receipt)
        assertIgnored("a repeated reply", done.confirmation, done.confirmation.complete(EPOCH_A, OP_2, reply))
        assertStored(store, d, B_TEXT, A_TEXT, 2, OP_2)
    }

    private companion object {
        val EPOCH_A: UUID = UUID.fromString("00000000-0000-4000-8000-0000000163a1")
        val EPOCH_B: UUID = UUID.fromString("00000000-0000-4000-8000-0000000163b1")
        val OP_1: UUID = UUID.fromString("00000000-0000-4000-8000-000000016301")
        val OP_2: UUID = UUID.fromString("00000000-0000-4000-8000-000000016302")
        val OP_3: UUID = UUID.fromString("00000000-0000-4000-8000-000000016303")
        val OP_4: UUID = UUID.fromString("00000000-0000-4000-8000-000000016304")

        /** The two displays in codec order, each `<length>:<text>`, `~` for no modes. */
        const val SCREENS = "4:gra11:23:One11:Panel 163 A4:true6:68x120~5:Upper" +
            "3:Two11:Panel 163 B5:false6:69x121~5:Lower"
        const val A_TEXT = SCREENS + "8:vertical3:One3:Two3:One3:Two"
        const val B_TEXT = SCREENS + "8:vertical3:Two3:One3:One3:Two"
        const val C_TEXT = SCREENS + "8:vertical3:One3:Two3:Two3:One"
        const val S_TEXT = SCREENS + "4:side3:One3:Two3:One3:Two"
    }
}
