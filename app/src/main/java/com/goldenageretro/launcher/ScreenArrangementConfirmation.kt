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
import com.goldenageretro.hardware.ArrangementPreview
import com.goldenageretro.hardware.ArrangementState
import com.goldenageretro.hardware.PreviewOutcome
import com.goldenageretro.hardware.PreviewStep
import com.goldenageretro.persistence.DisplayArrangementRecord
import com.goldenageretro.persistence.DisplayArrangementResult
import java.util.UUID

/** What an event did. Only [Prepared] carries a request to send; nothing here is a second persistence status. */
internal sealed interface ConfirmationOutcome {
    /** The preview's own outcome (Previewing, Deferred, Reverted or Ignored), unchanged. */
    data class Preview(val outcome: PreviewOutcome) : ConfirmationOutcome
    /** A timely Keep: [request] is the one confirm to send now. */
    data class Prepared(val request: ArrangementRequest) : ConfirmationOutcome
    /** A timely Keep while nothing can be saved: the preview continues, nothing is sent. */
    data object Blocked : ConfirmationOutcome
    /** A timely Keep the acknowledgement would not admit: nothing changes and nothing is sent. */
    data object Refused : ConfirmationOutcome
    /** The store's answer (or its loss) moved the acknowledgement; its status says what it means. */
    data object Answered : ConfirmationOutcome
    /** A new owner took over from its own read. */
    data object Replaced : ConfirmationOutcome
    /** Nothing changed; the very same instance. */
    data object Ignored : ConfirmationOutcome
}

/** [confirmation] after an event, and what the event did. */
internal data class ConfirmationStep(val confirmation: ScreenArrangementConfirmation,
    val outcome: ConfirmationOutcome) {
    /** The one request the owner may send now, or null. */
    val dispatch: ArrangementRequest? get() = (outcome as? ConfirmationOutcome.Prepared)?.request
}

/**
 * The hand-off from a timely preview confirmation to the store's exact receipt (baseline 162; INV-19/21/22/90/91/92/
 * 96): ArrangementPreview remains the only authority on timed consent and ScreenArrangementAcknowledgement the only
 * authority on requests and receipts; this only composes them. A confirmed preview is not yet the arrangement in
 * effect: while its confirm is Pending, Unknown or Failed, [preview] stays the exact earlier settled state and the
 * chosen arrangement waits in [candidate] beside its [restore] point. Only a Kept receipt makes it Settled(candidate,
 * the earlier confirmed). Nothing is retried, rebased or sent unless a Keep prepares it; a replaced owner keeps the
 * waiting arrangement only as [withdrawn]. The caller supplies every time, operation ID, context and read.
 */
internal class ScreenArrangementConfirmation private constructor(
    /** The preview state in effect: Settled, or Previewing a candidate not yet confirmed. */
    val preview: ArrangementState,
    val acknowledgement: ScreenArrangementAcknowledgement,
    /** The confirmed arrangement waiting for its receipt (Pending, Unknown or Failed), or null. */
    val candidate: Arrangement?,
    /** The settled state [candidate] was confirmed from, or null. */
    val restore: ArrangementState.Settled?,
    /** The arrangement a replaced owner was waiting for or previewing: a draft to show, never permission to send. */
    val withdrawn: Arrangement?,
) {
    private val waiting get() = acknowledgement.status in WAITING

    /** This very instance: the event changed nothing. */
    private val ignored get() = ConfirmationStep(this, ConfirmationOutcome.Ignored)

    /** A new candidate, through the preview; refused while a confirm is waiting for its receipt. */
    fun propose(candidate: Arrangement, nowMs: Long, gameplayActive: Boolean): ConfirmationStep =
        if (waiting) ignored
        else previewed(this, ArrangementPreview.propose(preview, candidate, nowMs, gameplayActive), true)

    fun interact(nowMs: Long): ConfirmationStep =
        if (waiting) ignored else previewed(this, ArrangementPreview.interact(preview, nowMs), clearsDesired = false)

    fun tick(nowMs: Long): ConfirmationStep =
        if (waiting) ignored else previewed(this, ArrangementPreview.tick(preview, nowMs), clearsDesired = false)

    fun cancel(): ConfirmationStep =
        if (waiting) ignored else previewed(this, ArrangementPreview.cancel(preview), clearsDesired = false)

    /**
     * Keep at [nowMs]: the preview decides first, so at or after its deadline this reverts and nothing is sent. A
     * timely Keep is [ConfirmationOutcome.Blocked] when [persistenceReady] is false; otherwise the acknowledgement is
     * asked to begin the confirm under [operationId], continuing from its acknowledged record.
     */
    fun keep(nowMs: Long, operationId: UUID, persistenceReady: Boolean): ConfirmationStep {
        val previewing = preview as? ArrangementState.Previewing
        return if (waiting || previewing == null) ignored
        else confirmed(this, previewing, ArrangementPreview.confirm(previewing, nowMs), operationId, persistenceReady)
    }

    /** The store's [result] for [operationId] under [epoch], judged by the acknowledgement alone. */
    fun complete(epoch: UUID, operationId: UUID, result: DisplayArrangementResult): ConfirmationStep =
        answered(this, acknowledgement.complete(epoch, operationId, result))

    /** The reply for the waiting confirm was lost. */
    fun lostReply(epoch: UUID, operationId: UUID): ConfirmationStep =
        answered(this, acknowledgement.lostReply(epoch, operationId))

    /**
     * A new owner [next] with the record it has just [read] and that record as [settled] (its confirmed arrangement and
     * Undo). Refused when the acknowledgement refuses it or [settled] is not exactly that record.
     */
    fun replace(next: ArrangementContext, read: DisplayArrangementRecord?, settled: ArrangementState.Settled):
        ConfirmationStep {
        val renewed = acknowledgement.invalidate(next, read)
        if (renewed === acknowledgement || !matches(read, settled)) return ignored
        val draft = candidate ?: (preview as? ArrangementState.Previewing)?.candidate ?: withdrawn
        val replaced = ScreenArrangementConfirmation(settled, renewed, null, null, draft)
        return ConfirmationStep(replaced, ConfirmationOutcome.Replaced)
    }

    companion object {
        private val WAITING = setOf(AcknowledgementStatus.Pending, AcknowledgementStatus.Unknown)

        /**
         * Ready for [context] with the record the caller [read] and that record as [settled], or null when the
         * acknowledgement refuses the read or [settled] is not exactly it: its confirmed arrangement encodes to the
         * record's text and its Undo to the record's previous text (both absent when there is no record).
         */
        fun start(context: ArrangementContext, read: DisplayArrangementRecord?, settled: ArrangementState.Settled):
            ScreenArrangementConfirmation? {
            val acknowledgement = ScreenArrangementAcknowledgement.start(context, read) ?: return null
            return if (matches(read, settled)) ScreenArrangementConfirmation(settled, acknowledgement, null, null, null)
            else null
        }

        private fun matches(read: DisplayArrangementRecord?, settled: ArrangementState.Settled): Boolean =
            settled.confirmed?.let(ArrangementCodec::encode) == read?.encoded &&
                settled.undo?.let(ArrangementCodec::encode) == read?.previousEncoded

        /** The preview's answer to a Keep: a revert as itself, or a timely confirmation to prepare or block. */
        private fun confirmed(from: ScreenArrangementConfirmation, previewing: ArrangementState.Previewing,
            step: PreviewStep, operationId: UUID, persistenceReady: Boolean): ConfirmationStep {
            val outcome = step.outcome as? PreviewOutcome.Confirmed
                ?: return ConfirmationStep(moved(from, step.state), ConfirmationOutcome.Preview(step.outcome))
            return if (persistenceReady) prepared(from, previewing.previous, outcome.arrangement, operationId)
            else ConfirmationStep(from, ConfirmationOutcome.Blocked)
        }

        /** The acknowledgement's one request for [chosen], from its acknowledged record; [restore] stays in effect. */
        private fun prepared(from: ScreenArrangementConfirmation, restore: ArrangementState.Settled,
            chosen: Arrangement, operationId: UUID): ConfirmationStep {
            val acknowledgement = from.acknowledgement
            val durable = acknowledgement.durable
            val request = ArrangementRequest(acknowledgement.context, operationId, ArrangementCodec.encode(chosen),
                durable?.encoded, durable?.revision ?: 0L)
            val begun = acknowledgement.begin(request)
            val sent = begun.dispatch ?: return ConfirmationStep(from, ConfirmationOutcome.Refused)
            val next = ScreenArrangementConfirmation(restore, begun.state, chosen, restore, from.withdrawn)
            return ConfirmationStep(next, ConfirmationOutcome.Prepared(sent))
        }

        /** [next] from the acknowledgement: only a Kept receipt makes the waiting arrangement the one in effect. */
        private fun answered(from: ScreenArrangementConfirmation, next: ScreenArrangementAcknowledgement):
            ConfirmationStep {
            if (next === from.acknowledgement) return from.ignored
            val chosen = from.candidate
            val restore = from.restore
            val moved = if (next.status == AcknowledgementStatus.Kept && chosen != null && restore != null) {
                ScreenArrangementConfirmation(ArrangementState.Settled(chosen, restore.confirmed), next, null, null,
                    from.withdrawn)
            } else ScreenArrangementConfirmation(from.preview, next, chosen, restore, from.withdrawn)
            return ConfirmationStep(moved, ConfirmationOutcome.Answered)
        }

        /** The preview's own step; a new proposal replaces any arrangement still waiting from a failed confirm. */
        private fun previewed(from: ScreenArrangementConfirmation, step: PreviewStep, clearsDesired: Boolean):
            ConfirmationStep {
            if (step.state === from.preview) return ConfirmationStep(from, ConfirmationOutcome.Preview(step.outcome))
            val next = if (clearsDesired) {
                ScreenArrangementConfirmation(step.state, from.acknowledgement, null, null, from.withdrawn)
            } else moved(from, step.state)
            return ConfirmationStep(next, ConfirmationOutcome.Preview(step.outcome))
        }

        private fun moved(from: ScreenArrangementConfirmation, preview: ArrangementState) =
            ScreenArrangementConfirmation(preview, from.acknowledgement, from.candidate, from.restore, from.withdrawn)
    }
}
