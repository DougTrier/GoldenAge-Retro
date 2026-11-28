/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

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
import com.goldenageretro.launcher.AcknowledgementStatus.Failed
import com.goldenageretro.launcher.AcknowledgementStatus.Kept
import com.goldenageretro.launcher.AcknowledgementStatus.Pending
import com.goldenageretro.launcher.AcknowledgementStatus.Ready
import com.goldenageretro.launcher.AcknowledgementStatus.Unknown
import com.goldenageretro.persistence.DisplayArrangementRecord
import com.goldenageretro.persistence.DisplayArrangementResult
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * The hand-off from a timely preview confirmation to the store's exact receipt (baseline 162; INV-19/21/22/23/24/
 * 40/48/49/51/52/65/69/89/90/91/92/96/127/129/130/288/321/329/330): the preview alone decides timely consent; a
 * timely Keep prepares exactly one request continuing from the acknowledged record, and the earlier settled state
 * stays in effect until a matching receipt is Kept; refusals and a lost reply keep the earlier state, the chosen
 * arrangement and the request; nothing is sent while waiting; a replaced owner keeps the chosen arrangement only as a
 * withdrawn draft; and every stale or repeated event returns the very same instance.
 *
 * Plain JUnit on the JVM. Arrangements A, B and C over two literal displays have literal wire texts, checked against
 * the real ArrangementCodec as a named fixture precondition; every expected request, record, deadline, revision and
 * state is written here and never produced by the composition. Not the owner, the store, cancellation or the screens.
 */
class ScreenArrangementConfirmationTest {
    private val upper = DisplaySignature("Panel 162 A", true, 68 to 120, null, "Upper")
    private val lower = DisplaySignature("Panel 162 B", false, 69 to 121, null, "Lower")
    private val screens = mapOf(Label.One to upper, Label.Two to lower)
    private val a =
        Arrangement(screens, PhysicalLayout.Vertical(Label.One, Label.Two), ContentRoles(Label.One, Label.Two))
    private val b =
        Arrangement(screens, PhysicalLayout.Vertical(Label.Two, Label.One), ContentRoles(Label.One, Label.Two))
    private val c =
        Arrangement(screens, PhysicalLayout.Vertical(Label.One, Label.Two), ContentRoles(Label.Two, Label.One))

    private val here = ArrangementContext(EPOCH_A, DIGEST)
    private val settledA = Settled(a, null)
    private val saved = DisplayArrangementRecord(DIGEST, A_TEXT, null, 1, OP_1)
    private val sentB = ArrangementRequest(here, OP_2, B_TEXT, A_TEXT, 1)
    private val receiptB = DisplayArrangementRecord(DIGEST, B_TEXT, A_TEXT, 2, OP_2)

    @Before fun wireTextsAreTheCodecs() {
        assertEquals("fixture: A's wire text", A_TEXT, ArrangementCodec.encode(a))
        assertEquals("fixture: B's wire text", B_TEXT, ArrangementCodec.encode(b))
        assertEquals("fixture: C's wire text", C_TEXT, ArrangementCodec.encode(c))
    }

    private fun start(read: DisplayArrangementRecord? = saved, settled: Settled = settledA):
        ScreenArrangementConfirmation {
        val started = ScreenArrangementConfirmation.start(here, read, settled)
        assertTrue("precondition: the composition starts", started != null)
        return started!!
    }

    private fun assertState(confirmation: ScreenArrangementConfirmation, preview: ArrangementState,
        status: AcknowledgementStatus, durable: DisplayArrangementRecord?, request: ArrangementRequest? = null,
        candidate: Arrangement? = null, restore: Settled? = null, withdrawn: Arrangement? = null,
        failure: AcknowledgementFailure? = null, conflict: DisplayArrangementRecord? = null,
        context: ArrangementContext = here) {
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

    /** Started from [saved], previewing B from 1 000 ms. */
    private fun previewingB(): ScreenArrangementConfirmation {
        val step = start().propose(b, 1_000, false)
        assertOutcome("propose B", ConfirmationOutcome.Preview(PreviewOutcome.Previewing), step)
        assertState(step.confirmation, Previewing(b, settledA, 16_000, 0), Ready, saved)
        return step.confirmation
    }

    /** B kept at 2 000 under operation 2: Pending, the earlier settled state still in effect. */
    private fun pendingB(): ScreenArrangementConfirmation {
        val step = previewingB().keep(2_000, OP_2, true)
        assertOutcome("keep at 2000", ConfirmationOutcome.Prepared(sentB), step)
        assertEquals("the one dispatch", sentB, step.dispatch)
        assertState(step.confirmation, settledA, Pending, saved, sentB, b, settledA)
        return step.confirmation
    }

    private fun unknownB(): ScreenArrangementConfirmation {
        val step = pendingB().lostReply(EPOCH_A, OP_2)
        assertOutcome("lost reply", ConfirmationOutcome.Answered, step)
        assertState(step.confirmation, settledA, Unknown, saved, sentB, b, settledA)
        return step.confirmation
    }

    // ---- 01–06: starting and proposing -------------------------------------------------------------------------

    // 01
    @Test fun nothingSavedStartsWithNothingConfirmed() {
        val empty = Settled(null, null)
        val started = start(read = null, settled = empty)
        assertState(started, Settled(null, null), Ready, null)
        assertSame("the supplied settled state", empty, started.preview)
        assertNull("a confirmed arrangement without a record is refused",
            ScreenArrangementConfirmation.start(here, null, Settled(a, null)))
    }

    // 02
    @Test fun aSavedRecordWithUndoStartsExactly() {
        val read = DisplayArrangementRecord(DIGEST, B_TEXT, A_TEXT, 2, OP_1)
        val settled = Settled(b, a)
        val started = start(read = read, settled = settled)
        assertState(started, Settled(b, a), Ready, read)
        assertSame("the supplied settled state", settled, started.preview)
        assertSame("the read record", read, started.acknowledgement.durable)
    }

    // 03
    @Test fun aSettledStateThatIsNotTheRecordIsRefused() {
        assertNull("confirmed A against a record of B",
            ScreenArrangementConfirmation.start(here, DisplayArrangementRecord(DIGEST, B_TEXT, null, 1, OP_1),
                settledA))
    }

    // 04
    @Test fun anUndoThatIsNotTheRecordsPreviousIsRefused() {
        assertNull("no Undo against a recorded previous",
            ScreenArrangementConfirmation.start(here, DisplayArrangementRecord(DIGEST, B_TEXT, A_TEXT, 2, OP_1),
                Settled(b, null)))
        assertNull("an Undo the record does not have",
            ScreenArrangementConfirmation.start(here, DisplayArrangementRecord(DIGEST, B_TEXT, null, 1, OP_1),
                Settled(b, a)))
    }

    // 05
    @Test fun aProposalIsThePreviewsOwn() {
        val started = start()
        val step = started.propose(b, 1_000, false)
        assertOutcome("propose B", ConfirmationOutcome.Preview(PreviewOutcome.Previewing), step)
        assertState(step.confirmation, Previewing(b, Settled(a, null), 16_000, 0), Ready, saved)
        assertSame("the restore point is the settled state itself", settledA,
            (step.confirmation.preview as Previewing).previous)
        assertSame("the acknowledgement is untouched", started.acknowledgement, step.confirmation.acknowledgement)
        assertNull("a proposal sends nothing", step.dispatch)
    }

    // 06
    @Test fun aProposalDuringGameplayIsDeferred() {
        val started = start()
        val step = started.propose(b, 1_000, true)
        assertSame("the same instance", started, step.confirmation)
        assertOutcome("propose during gameplay", ConfirmationOutcome.Preview(PreviewOutcome.Deferred), step)
    }

    // ---- 07–13: Keep ----------------------------------------------------------------------------------------------

    // 07
    @Test fun aTimelyKeepPreparesOneRequestAndKeepsTheEarlierStateInEffect() {
        val pending = pendingB()
        assertSame("the earlier settled state stays in effect", settledA, pending.preview)
        assertSame("the restore point", settledA, pending.restore)
    }

    // 08
    @Test fun aTimelyKeepWithoutAStoreIsBlocked() {
        val previewing = previewingB()
        val step = previewing.keep(2_000, OP_2, false)
        assertSame("the same instance", previewing, step.confirmation)
        assertOutcome("keep without a store", ConfirmationOutcome.Blocked, step)
        assertNull("nothing is sent", step.dispatch)
        assertState(step.confirmation, Previewing(b, settledA, 16_000, 0), Ready, saved)
    }

    // 09
    @Test fun aKeepAtTheDeadlineRevertsAndSendsNothing() {
        val previewing = previewingB()
        val step = previewing.keep(16_000, OP_2, true)
        assertOutcome("keep at 16000", ConfirmationOutcome.Preview(PreviewOutcome.Reverted), step)
        assertNull("nothing is sent", step.dispatch)
        assertState(step.confirmation, Settled(a, null), Ready, saved)
        assertSame("the earlier settled state itself", settledA, step.confirmation.preview)
        assertSame("the acknowledgement is untouched", previewing.acknowledgement, step.confirmation.acknowledgement)
    }

    // 10
    @Test fun aLateKeepRevertsAndSendsNothing() {
        val step = previewingB().keep(16_001, OP_2, true)
        assertOutcome("keep at 16001", ConfirmationOutcome.Preview(PreviewOutcome.Reverted), step)
        assertNull("nothing is sent", step.dispatch)
        assertState(step.confirmation, Settled(a, null), Ready, saved)
    }

    // 11
    @Test fun aKeepWithoutAPreviewIsIgnored() {
        val started = start()
        assertIgnored("keep while settled", started, started.keep(2_000, OP_2, true))
    }

    // 12
    @Test fun aRepeatedKeepWhilePendingSendsNothing() {
        val pending = pendingB()
        assertIgnored("keep again", pending, pending.keep(3_000, OP_2, true))
        assertIgnored("propose while pending", pending, pending.propose(c, 3_000, false))
    }

    // 13
    @Test fun aKeepUnderAnotherOperationWhilePendingSendsNothing() {
        val pending = pendingB()
        assertIgnored("keep under operation 3", pending, pending.keep(3_000, OP_3, true))
    }

    // ---- 14–21: receipts and refusals --------------------------------------------------------------------------

    // 14
    @Test fun aMatchingRecordedReceiptMakesTheChoiceTheArrangementInEffect() {
        val step = pendingB().complete(EPOCH_A, OP_2, DisplayArrangementResult.Recorded(receiptB))
        assertOutcome("Recorded", ConfirmationOutcome.Answered, step)
        assertState(step.confirmation, Settled(b, a), Kept, receiptB)
        assertSame("the receipt itself", receiptB, step.confirmation.acknowledgement.durable)
    }

    // 15
    @Test fun aMatchingAlreadyRecordedReceiptIsTheSameSuccess() {
        val step = pendingB().complete(EPOCH_A, OP_2, DisplayArrangementResult.AlreadyRecorded(receiptB))
        assertOutcome("AlreadyRecorded", ConfirmationOutcome.Answered, step)
        assertState(step.confirmation, Settled(b, a), Kept, receiptB)
    }

    private fun assertRefused(result: DisplayArrangementResult, failure: AcknowledgementFailure,
        conflict: DisplayArrangementRecord? = null) {
        val step = pendingB().complete(EPOCH_A, OP_2, result)
        assertOutcome("the store's refusal", ConfirmationOutcome.Answered, step)
        assertState(step.confirmation, Settled(a, null), Failed, saved, sentB, b, settledA, failure = failure,
            conflict = conflict)
        assertSame("the earlier settled state stays in effect", settledA, step.confirmation.preview)
    }

    // 16
    @Test fun aConflictKeepsTheEarlierStateAndItsRecordIsEvidenceOnly() {
        val newer = DisplayArrangementRecord(DIGEST, C_TEXT, A_TEXT, 2, OP_3)
        assertRefused(DisplayArrangementResult.Conflict(newer), AcknowledgementFailure.Conflict, newer)
    }

    // 17
    @Test fun anOperationMismatchFails() {
        assertRefused(DisplayArrangementResult.OperationMismatch, AcknowledgementFailure.OperationMismatch)
    }

    // 18
    @Test fun anIneligibleConfirmFails() {
        assertRefused(DisplayArrangementResult.Ineligible, AcknowledgementFailure.Ineligible)
    }

    // 19
    @Test fun aChangedStoreFails() {
        assertRefused(DisplayArrangementResult.StoreChanged, AcknowledgementFailure.StoreChanged)
    }

    // 20
    @Test fun anUnprovenWriteFailsAndChangesNothingInEffect() {
        assertRefused(DisplayArrangementResult.ConstraintRefused, AcknowledgementFailure.ConstraintRefused)
    }

    // 21
    @Test fun aReceiptForAnotherArrangementFails() {
        assertRefused(DisplayArrangementResult.Recorded(DisplayArrangementRecord(DIGEST, C_TEXT, A_TEXT, 2, OP_2)),
            AcknowledgementFailure.ReceiptMismatch)
    }

    // ---- 22–26: lost and stale replies -------------------------------------------------------------------------

    // 22
    @Test fun aLostReplyIsUnknownAndKeepsEverything() {
        val unknown = unknownB()
        assertSame("the earlier settled state stays in effect", settledA, unknown.preview)
    }

    // 23
    @Test fun nothingIsSentOrPreviewedWhileUnknown() {
        val unknown = unknownB()
        assertIgnored("keep", unknown, unknown.keep(3_000, OP_3, true))
        assertIgnored("propose", unknown, unknown.propose(c, 3_000, false))
        assertIgnored("interact", unknown, unknown.interact(3_000))
        assertIgnored("tick", unknown, unknown.tick(99_000))
        assertIgnored("cancel", unknown, unknown.cancel())
    }

    // 24
    @Test fun aLateMatchingReceiptSettlesAnUnknownConfirm() {
        val step = unknownB().complete(EPOCH_A, OP_2, DisplayArrangementResult.AlreadyRecorded(receiptB))
        assertOutcome("late AlreadyRecorded", ConfirmationOutcome.Answered, step)
        assertState(step.confirmation, Settled(b, a), Kept, receiptB)
    }

    // 25
    @Test fun aReplyUnderAnotherEpochChangesNothing() {
        val pending = pendingB()
        assertIgnored("another epoch", pending,
            pending.complete(EPOCH_B, OP_2, DisplayArrangementResult.Recorded(receiptB)))
        assertIgnored("another epoch's lost reply", pending, pending.lostReply(EPOCH_B, OP_2))
    }

    // 26
    @Test fun aReplyForAnotherOperationChangesNothing() {
        val pending = pendingB()
        assertIgnored("another operation", pending,
            pending.complete(EPOCH_A, OP_3, DisplayArrangementResult.Recorded(receiptB)))
    }

    // ---- 27–29: a replaced owner -----------------------------------------------------------------------------------

    private val renewed = ArrangementContext(EPOCH_B, DIGEST)
    private val reread = DisplayArrangementRecord(DIGEST, C_TEXT, A_TEXT, 2, OP_3)

    private fun replaced(): ScreenArrangementConfirmation {
        val settled = Settled(c, a)
        val step = pendingB().replace(renewed, reread, settled)
        assertOutcome("replace", ConfirmationOutcome.Replaced, step)
        assertNull("nothing is sent", step.dispatch)
        assertState(step.confirmation, Settled(c, a), Ready, reread, withdrawn = b, context = renewed)
        assertSame("the new owner's settled state", settled, step.confirmation.preview)
        return step.confirmation
    }

    // 27
    @Test fun aNewOwnerTakesItsOwnReadAndWithdrawsTheWaitingChoice() {
        assertSame("the new owner's read", reread, replaced().acknowledgement.durable)
    }

    // 28
    @Test fun theOldOwnersReplyIsIgnoredEvenUnderAReusedOperation() {
        val moved = replaced()
        assertIgnored("the old success", moved,
            moved.complete(EPOCH_A, OP_2, DisplayArrangementResult.Recorded(receiptB)))
        assertIgnored("the old lost reply", moved, moved.lostReply(EPOCH_A, OP_2))
        val again = moved.propose(b, 40_000, false).confirmation.keep(41_000, OP_2, true)
        val reused = ArrangementRequest(renewed, OP_2, B_TEXT, C_TEXT, 2)
        assertOutcome("keep under the reused operation", ConfirmationOutcome.Prepared(reused), again)
        val pending = again.confirmation
        assertIgnored("the old owner's reply to the reused operation", pending,
            pending.complete(EPOCH_A, OP_2, DisplayArrangementResult.Recorded(receiptB)))
    }

    // 29
    @Test fun aReplacementThatDoesNotMatchItsReadIsRefused() {
        val pending = pendingB()
        assertIgnored("a settled state that is not the read", pending,
            pending.replace(renewed, reread, Settled(a, null)))
        assertIgnored("a read of another set", pending,
            pending.replace(renewed, DisplayArrangementRecord(DIGEST_B, C_TEXT, A_TEXT, 2, OP_3), Settled(c, a)))
        assertIgnored("the same owner", pending, pending.replace(here, saved, settledA))
    }

    // ---- 30–32: cancel, retry by choice, and one whole sequence ------------------------------------------------

    // 30
    @Test fun cancelAndTimeoutBeforeKeepSendNothing() {
        val previewing = previewingB()
        val cancelled = previewing.cancel()
        assertOutcome("cancel", ConfirmationOutcome.Preview(PreviewOutcome.Reverted), cancelled)
        assertState(cancelled.confirmation, Settled(a, null), Ready, saved)
        assertSame("the earlier settled state", settledA, cancelled.confirmation.preview)
        assertIgnored("keep after cancel", cancelled.confirmation, cancelled.confirmation.keep(2_000, OP_2, true))
        val expired = previewing.tick(16_000)
        assertOutcome("tick at 16000", ConfirmationOutcome.Preview(PreviewOutcome.Reverted), expired)
        assertState(expired.confirmation, Settled(a, null), Ready, saved)
        assertSame("the acknowledgement is untouched", previewing.acknowledgement, expired.confirmation.acknowledgement)
    }

    // 31
    @Test fun afterAFailureOnlyAnExplicitNewChoiceIsSentFromTheAcknowledgedRecord() {
        val newer = DisplayArrangementRecord(DIGEST, C_TEXT, A_TEXT, 2, OP_3)
        val failed = pendingB().complete(EPOCH_A, OP_2, DisplayArrangementResult.Conflict(newer)).confirmation
        assertState(failed, Settled(a, null), Failed, saved, sentB, b, settledA,
            failure = AcknowledgementFailure.Conflict, conflict = newer)
        val proposed = failed.propose(c, 30_000, false)
        assertOutcome("propose C", ConfirmationOutcome.Preview(PreviewOutcome.Previewing), proposed)
        assertState(proposed.confirmation, Previewing(c, settledA, 45_000, 0), Failed, saved, sentB,
            failure = AcknowledgementFailure.Conflict, conflict = newer)
        val kept = proposed.confirmation.keep(31_000, OP_4, true)
        val sentC = ArrangementRequest(here, OP_4, C_TEXT, A_TEXT, 1)
        assertOutcome("keep at 31000", ConfirmationOutcome.Prepared(sentC), kept)
        assertState(kept.confirmation, Settled(a, null), Pending, saved, sentC, c, settledA)
    }

    // 32
    @Test fun aWholeSequenceEndsInExactlyOneKeptReceipt() {
        val started = start()
        val p1 = started.propose(b, 1_000, false)
        assertState(p1.confirmation, Previewing(b, settledA, 16_000, 0), Ready, saved)
        val i1 = p1.confirmation.interact(2_000)
        assertOutcome("interact", ConfirmationOutcome.Preview(PreviewOutcome.Previewing), i1)
        assertState(i1.confirmation, Previewing(b, settledA, 17_000, 1), Ready, saved)
        val p2 = i1.confirmation.propose(c, 3_000, false)
        assertState(p2.confirmation, Previewing(c, settledA, 18_000, 0), Ready, saved)
        val sentC = ArrangementRequest(here, OP_2, C_TEXT, A_TEXT, 1)
        val k = p2.confirmation.keep(4_000, OP_2, true)
        assertOutcome("keep", ConfirmationOutcome.Prepared(sentC), k)
        assertState(k.confirmation, Settled(a, null), Pending, saved, sentC, c, settledA)
        val lost = k.confirmation.lostReply(EPOCH_A, OP_2)
        assertState(lost.confirmation, Settled(a, null), Unknown, saved, sentC, c, settledA)
        val receiptC = DisplayArrangementRecord(DIGEST, C_TEXT, A_TEXT, 2, OP_2)
        val done = lost.confirmation.complete(EPOCH_A, OP_2, DisplayArrangementResult.Recorded(receiptC))
        assertState(done.confirmation, Settled(c, a), Kept, receiptC)
        assertIgnored("a repeated reply", done.confirmation,
            done.confirmation.complete(EPOCH_A, OP_2, DisplayArrangementResult.Recorded(receiptC)))
    }

    private companion object {
        val EPOCH_A: UUID = UUID.fromString("00000000-0000-4000-8000-0000000162a1")
        val EPOCH_B: UUID = UUID.fromString("00000000-0000-4000-8000-0000000162b1")
        val OP_1: UUID = UUID.fromString("00000000-0000-4000-8000-000000016201")
        val OP_2: UUID = UUID.fromString("00000000-0000-4000-8000-000000016202")
        val OP_3: UUID = UUID.fromString("00000000-0000-4000-8000-000000016203")
        val OP_4: UUID = UUID.fromString("00000000-0000-4000-8000-000000016204")
        const val DIGEST = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
        const val DIGEST_B = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"

        /** The two displays in codec order (One, then Two), each `<length>:<text>` with `~` for no modes. */
        const val SCREENS = "4:gra11:23:One11:Panel 162 A4:true6:68x120~5:Upper" +
            "3:Two11:Panel 162 B5:false6:69x121~5:Lower"
        /** One above Two; games on One, library on Two. */
        const val A_TEXT = SCREENS + "8:vertical3:One3:Two3:One3:Two"
        /** Two above One; games on One. */
        const val B_TEXT = SCREENS + "8:vertical3:Two3:One3:One3:Two"
        /** One above Two; games on Two. */
        const val C_TEXT = SCREENS + "8:vertical3:One3:Two3:Two3:One"
    }
}
