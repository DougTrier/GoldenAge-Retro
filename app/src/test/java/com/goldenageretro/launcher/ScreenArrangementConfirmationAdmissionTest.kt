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
import com.goldenageretro.launcher.AcknowledgementStatus.Pending
import com.goldenageretro.launcher.AcknowledgementStatus.Ready
import com.goldenageretro.persistence.DisplayArrangementRecord
import com.goldenageretro.persistence.DisplayArrangementResult
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * The composition's remaining admission branches (baseline 163; INV-19/21/22/90/91/92/96/321): a Keep the
 * acknowledgement will not admit (the highest stored revision, the saved record's own operation) is Refused, sends
 * nothing and keeps the preview, which still reverts at its deadline; a start or replacement must match its read
 * exactly; a replaced preview and an earlier withdrawn draft stay drafts; nothing moves while Pending; a cancel
 * restores the exact Undo; a new proposal after a failure clears only the composition's waiting choice; gameplay
 * defers without touching it; and an arrangement the codec cannot encode throws its own refusal and changes nothing.
 *
 * Plain JUnit on the JVM; every record, request, revision and state is a literal, and the wire texts are checked
 * against the real ArrangementCodec as a named fixture precondition. Not the store, the owner or the screens.
 */
class ScreenArrangementConfirmationAdmissionTest {
    private val upper = DisplaySignature("Panel 163 A", true, 68 to 120, null, "Upper")
    private val lower = DisplaySignature("Panel 163 B", false, 69 to 121, null, "Lower")
    private val a = arrangement(upper, PhysicalLayout.Vertical(Label.One, Label.Two), Label.One)
    private val b = arrangement(upper, PhysicalLayout.Vertical(Label.Two, Label.One), Label.One)
    private val c = arrangement(upper, PhysicalLayout.Vertical(Label.One, Label.Two), Label.Two)

    /** A display whose product name alone is 9 000 bytes: more than the codec's 8 KiB. */
    private val huge = arrangement(DisplaySignature("x".repeat(9_000), true, 68 to 120, null, "Upper"),
        PhysicalLayout.Vertical(Label.One, Label.Two), Label.One)

    private fun arrangement(first: DisplaySignature, layout: PhysicalLayout, games: Label) = Arrangement(
        mapOf(Label.One to first, Label.Two to lower), layout,
        ContentRoles(games, if (games == Label.One) Label.Two else Label.One))

    private val here = ArrangementContext(EPOCH_A, DIGEST)
    private val settledA = Settled(a, null)
    private val saved = DisplayArrangementRecord(DIGEST, A_TEXT, null, 1, OP_1)
    private val sentB = ArrangementRequest(here, OP_2, B_TEXT, A_TEXT, 1)

    @Before fun wireTextsAreTheCodecs() {
        assertEquals("fixture: A's wire text", A_TEXT, ArrangementCodec.encode(a))
        assertEquals("fixture: B's wire text", B_TEXT, ArrangementCodec.encode(b))
        assertEquals("fixture: C's wire text", C_TEXT, ArrangementCodec.encode(c))
    }

    private fun start(read: DisplayArrangementRecord? = saved, settled: Settled = settledA,
        context: ArrangementContext = here): ScreenArrangementConfirmation {
        val started = ScreenArrangementConfirmation.start(context, read, settled)
        assertTrue("precondition: the composition starts", started != null)
        return started!!
    }

    private fun assertState(confirmation: ScreenArrangementConfirmation, preview: ArrangementState,
        status: AcknowledgementStatus, durable: DisplayArrangementRecord?, request: ArrangementRequest? = null,
        candidate: Arrangement? = null, restore: Settled? = null, withdrawn: Arrangement? = null,
        failure: AcknowledgementFailure? = null, context: ArrangementContext = here) {
        assertEquals("preview in effect", preview, confirmation.preview)
        assertEquals("status", status, confirmation.acknowledgement.status)
        assertEquals("context", context, confirmation.acknowledgement.context)
        assertEquals("acknowledged record", durable, confirmation.acknowledgement.durable)
        assertEquals("outstanding request", request, confirmation.acknowledgement.request)
        assertEquals("failure", failure, confirmation.acknowledgement.failure)
        assertEquals("waiting arrangement", candidate, confirmation.candidate)
        assertEquals("restore point", restore, confirmation.restore)
        assertEquals("withdrawn draft", withdrawn, confirmation.withdrawn)
    }

    private fun assertSameStep(event: String, before: ScreenArrangementConfirmation, outcome: ConfirmationOutcome,
        step: ConfirmationStep) {
        assertSame("$event keeps the same instance", before, step.confirmation)
        assertEquals("$event outcome", outcome, step.outcome)
        assertNull("$event sends nothing", step.dispatch)
    }

    private fun previewing(started: ScreenArrangementConfirmation, candidate: Arrangement, from: Settled):
        ScreenArrangementConfirmation {
        val step = started.propose(candidate, 1_000, false)
        assertEquals("propose outcome", ConfirmationOutcome.Preview(PreviewOutcome.Previewing), step.outcome)
        assertEquals("previewing", Previewing(candidate, from, 16_000, 0), step.confirmation.preview)
        return step.confirmation
    }

    private fun pendingB(): ScreenArrangementConfirmation {
        val step = previewing(start(), b, settledA).keep(2_000, OP_2, true)
        assertEquals("keep outcome", ConfirmationOutcome.Prepared(sentB), step.outcome)
        assertState(step.confirmation, Settled(a, null), Pending, saved, sentB, b, settledA)
        return step.confirmation
    }

    private fun failedB(): ScreenArrangementConfirmation {
        val failed = pendingB().complete(EPOCH_A, OP_2, DisplayArrangementResult.StoreChanged).confirmation
        assertState(failed, Settled(a, null), Failed, saved, sentB, b, settledA,
            failure = AcknowledgementFailure.StoreChanged)
        return failed
    }

    /** The saved record at revision Long.MAX_VALUE - 1, the store's highest valid row revision. */
    private val highest = DisplayArrangementRecord(DIGEST, A_TEXT, null, 9_223_372_036_854_775_806, OP_1)

    // H01
    @Test fun aKeepFromTheHighestStoredRevisionIsRefused() {
        val previewing = previewing(start(read = highest), b, settledA)
        val step = previewing.keep(2_000, OP_2, true)
        assertSameStep("keep from the highest revision", previewing, ConfirmationOutcome.Refused, step)
        assertState(step.confirmation, Previewing(b, settledA, 16_000, 0), Ready, highest)
    }

    // H02
    @Test fun aKeepUnderTheSavedRecordsOwnOperationIsRefused() {
        val previewing = previewing(start(), b, settledA)
        assertSameStep("keep under operation 1", previewing, ConfirmationOutcome.Refused,
            previewing.keep(2_000, OP_1, true))
        assertState(previewing, Previewing(b, settledA, 16_000, 0), Ready, saved)
    }

    // H03
    @Test fun aRefusedPreviewStillRevertsByDeadlineOrCancel() {
        val refused = previewing(start(read = highest), b, settledA)
        assertEquals("refused first", ConfirmationOutcome.Refused, refused.keep(2_000, OP_2, true).outcome)
        val expired = refused.tick(16_000)
        assertEquals("tick at 16000", ConfirmationOutcome.Preview(PreviewOutcome.Reverted), expired.outcome)
        assertState(expired.confirmation, Settled(a, null), Ready, highest)
        assertSame("the earlier settled state", settledA, expired.confirmation.preview)
        assertSame("the acknowledgement is untouched", refused.acknowledgement, expired.confirmation.acknowledgement)
        val cancelled = refused.cancel()
        assertEquals("cancel", ConfirmationOutcome.Preview(PreviewOutcome.Reverted), cancelled.outcome)
        assertSame("the earlier settled state", settledA, cancelled.confirmation.preview)
    }

    // H04
    @Test fun aStartFromAnotherSetsRecordIsRefused() {
        assertNull("another set's record",
            ScreenArrangementConfirmation.start(here, DisplayArrangementRecord(DIGEST_B, A_TEXT, null, 1, OP_1),
                settledA))
        assertNull("a blank set", ScreenArrangementConfirmation.start(ArrangementContext(EPOCH_A, " "), null,
            Settled(null, null)))
    }

    // H05
    @Test fun aReplacedPreviewBecomesTheWithdrawnDraft() {
        val previewing = previewing(start(), b, settledA)
        val renewed = ArrangementContext(EPOCH_B, DIGEST)
        val settled = Settled(a, null)
        val step = previewing.replace(renewed, saved, settled)
        assertEquals("replace", ConfirmationOutcome.Replaced, step.outcome)
        assertNull("nothing is sent", step.dispatch)
        assertState(step.confirmation, Settled(a, null), Ready, saved, withdrawn = b, context = renewed)
        assertSame("the new owner's settled state", settled, step.confirmation.preview)
    }

    // H06
    @Test fun anEarlierWithdrawnDraftSurvivesAnotherReplacement() {
        val first = previewing(start(), b, settledA)
            .replace(ArrangementContext(EPOCH_B, DIGEST), saved, Settled(a, null))
        val third = ArrangementContext(EPOCH_C, DIGEST)
        val step = first.confirmation.replace(third, saved, Settled(a, null))
        assertEquals("replace again", ConfirmationOutcome.Replaced, step.outcome)
        assertState(step.confirmation, Settled(a, null), Ready, saved, withdrawn = b, context = third)
    }

    // H07
    @Test fun previewEventsWhilePendingEachChangeNothing() {
        val pending = pendingB()
        assertSameStep("interact", pending, ConfirmationOutcome.Ignored, pending.interact(3_000))
        assertSameStep("tick", pending, ConfirmationOutcome.Ignored, pending.tick(99_000))
        assertSameStep("cancel", pending, ConfirmationOutcome.Ignored, pending.cancel())
    }

    // H08
    @Test fun aCancelRestoresTheExactUndo() {
        val read = DisplayArrangementRecord(DIGEST, B_TEXT, A_TEXT, 2, OP_1)
        val settled = Settled(b, a)
        val previewing = previewing(start(read = read, settled = settled), c, settled)
        val step = previewing.cancel()
        assertEquals("cancel", ConfirmationOutcome.Preview(PreviewOutcome.Reverted), step.outcome)
        assertState(step.confirmation, Settled(b, a), Ready, read)
        assertSame("the settled state with its Undo", settled, step.confirmation.preview)
    }

    // H09
    @Test fun anUndoWithoutAnyRecordIsRefused() {
        assertNull("a phantom Undo", ScreenArrangementConfirmation.start(here, null, Settled(null, a)))
    }

    // H10
    @Test fun aNewProposalAfterAFailureClearsOnlyTheWaitingChoice() {
        val failed = failedB()
        val step = failed.propose(c, 30_000, false)
        assertEquals("propose C", ConfirmationOutcome.Preview(PreviewOutcome.Previewing), step.outcome)
        assertSame("the acknowledgement keeps its failure and request", failed.acknowledgement,
            step.confirmation.acknowledgement)
        assertState(step.confirmation, Previewing(c, settledA, 45_000, 0), Failed, saved, sentB,
            failure = AcknowledgementFailure.StoreChanged)
    }

    // H11
    @Test fun gameplayDefersAProposalAndLeavesTheFailedChoice() {
        val failed = failedB()
        assertSameStep("propose during gameplay", failed, ConfirmationOutcome.Preview(PreviewOutcome.Deferred),
            failed.propose(c, 30_000, true))
        assertState(failed, Settled(a, null), Failed, saved, sentB, b, settledA,
            failure = AcknowledgementFailure.StoreChanged)
    }

    // H12
    @Test fun anArrangementTheCodecCannotEncodeThrowsAndChangesNothing() {
        val refusal = assertThrows("fixture: the codec refuses it", IllegalArgumentException::class.java) {
            ArrangementCodec.encode(huge)
        }
        assertEquals("the codec's own message", "Encoded arrangement exceeds 8192 bytes", refusal.message)
        val previewing = previewing(start(), huge, settledA)
        val thrown = assertThrows("keep", IllegalArgumentException::class.java) { previewing.keep(2_000, OP_2, true) }
        assertEquals("the same refusal", "Encoded arrangement exceeds 8192 bytes", thrown.message)
        assertState(previewing, Previewing(huge, settledA, 16_000, 0), Ready, saved)
    }

    private companion object {
        val EPOCH_A: UUID = UUID.fromString("00000000-0000-4000-8000-0000000163a1")
        val EPOCH_B: UUID = UUID.fromString("00000000-0000-4000-8000-0000000163b1")
        val EPOCH_C: UUID = UUID.fromString("00000000-0000-4000-8000-0000000163c1")
        val OP_1: UUID = UUID.fromString("00000000-0000-4000-8000-000000016301")
        val OP_2: UUID = UUID.fromString("00000000-0000-4000-8000-000000016302")
        const val DIGEST = "cccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccc"
        const val DIGEST_B = "dddddddddddddddddddddddddddddddddddddddddddddddddddddddddddddddd"
        const val SCREENS = "4:gra11:23:One11:Panel 163 A4:true6:68x120~5:Upper" +
            "3:Two11:Panel 163 B5:false6:69x121~5:Lower"
        const val A_TEXT = SCREENS + "8:vertical3:One3:Two3:One3:Two"
        const val B_TEXT = SCREENS + "8:vertical3:Two3:One3:One3:Two"
        const val C_TEXT = SCREENS + "8:vertical3:One3:Two3:Two3:One"
    }
}
