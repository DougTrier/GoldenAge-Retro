/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import com.goldenageretro.persistence.DisplayArrangementRecord
import com.goldenageretro.persistence.DisplayArrangementResult
import java.util.UUID

/**
 * Which owner is asking, for which exact set of screens. The owner supplies [epoch] and replaces it whenever it is
 * replaced (a new panel, a new set of screens), so a reply to an older owner can never be taken for a current one.
 */
internal data class ArrangementContext(val epoch: UUID, val configurationDigest: String)

/**
 * One confirm the store is asked for. Every value comes from the caller: nothing here makes an ID, reads a clock or
 * encodes an arrangement. [previousEncoded] and [expectedRevision] are the last acknowledged record's (null and 0 when
 * there is none).
 */
internal data class ArrangementRequest(val context: ArrangementContext, val operationId: UUID, val encoded: String,
    val previousEncoded: String?, val expectedRevision: Long)

/**
 * Ready: nothing asked. Pending: asked, no reply yet. Kept: the store acknowledged exactly what was asked. Failed: the
 * store answered and nothing is claimed saved. Unknown: the reply was lost, so the write may or may not have happened.
 */
internal enum class AcknowledgementStatus { Ready, Pending, Kept, Failed, Unknown }

/** Why a confirm is not kept: a receipt that does not match the request, or the store's own refusal. */
internal enum class AcknowledgementFailure {
    ReceiptMismatch, Conflict, OperationMismatch, Ineligible, StoreChanged, ConstraintRefused
}

/** [state] after a begin, and the one request the owner may send now, or null when it may send nothing. */
internal data class BeginResult(val state: ScreenArrangementAcknowledgement, val dispatch: ArrangementRequest?)

/**
 * Whether a screen arrangement the user kept is acknowledged by the store (baseline 158; INV-21/22/90/91/92/96): an
 * immutable record of the owner's [context], the last acknowledged [durable] record (only ever the store's own receipt
 * or the caller's own read), and at most one outstanding [request]. Kept only when a Recorded or AlreadyRecorded
 * receipt matches the request exactly; a lost reply is Unknown, never kept and never rolled back; every refusal is its
 * own [failure] and keeps the request and the acknowledged record. A reply for another owner, operation or state, and
 * any repeat, returns this very instance. It holds no clock, coroutine, store or platform service, makes no ID and
 * never retries: what is sent, and when, stays the owner's.
 */
internal class ScreenArrangementAcknowledgement private constructor(
    val context: ArrangementContext,
    val durable: DisplayArrangementRecord?,
    val status: AcknowledgementStatus,
    val request: ArrangementRequest?,
    val failure: AcknowledgementFailure?,
    /** A Conflict's current record, as evidence only: never the acknowledged record and never a new request. */
    val conflict: DisplayArrangementRecord?,
    /** The request outstanding when an older owner was replaced: a draft to show, never permission to send. */
    val withdrawn: ArrangementRequest?,
) {
    /**
     * Pending with [request] as the one dispatch, when nothing is outstanding and the request is for this owner,
     * continues from the acknowledged record with a new operation, and names a revision the store accepts.
     */
    fun begin(request: ArrangementRequest): BeginResult =
        if (admits(request)) BeginResult(moved(AcknowledgementStatus.Pending, request = request), request)
        else BeginResult(this, null)

    /** The store's [result] for [operationId] under [epoch]; only the outstanding request's own reply counts. */
    fun complete(epoch: UUID, operationId: UUID, result: DisplayArrangementResult): ScreenArrangementAcknowledgement {
        val asked = request
        return if (asked != null && status in AWAITING && answers(asked, epoch, operationId)) {
            settled(asked, result)
        } else this
    }

    /** The reply for the pending request was lost (cancelled, or the process left): Unknown, not failed or saved. */
    fun lostReply(epoch: UUID, operationId: UUID): ScreenArrangementAcknowledgement {
        val asked = request
        return if (asked != null && status == AcknowledgementStatus.Pending && answers(asked, epoch, operationId)) {
            moved(AcknowledgementStatus.Unknown)
        } else this
    }

    /**
     * A new owner [next] with the record the caller has just read for it: Ready, with any outstanding request kept as
     * the withdrawn draft. Refused (this instance) for the same owner or a record of another set of screens.
     */
    fun invalidate(next: ArrangementContext, read: DisplayArrangementRecord?): ScreenArrangementAcknowledgement =
        if (next != context && admissible(next, read)) {
            val draft = request ?: withdrawn
            ScreenArrangementAcknowledgement(next, read, AcknowledgementStatus.Ready, null, null, null, draft)
        } else this

    private fun admits(request: ArrangementRequest): Boolean {
        val continues = request.context == context && request.previousEncoded == durable?.encoded &&
            request.expectedRevision == (durable?.revision ?: 0L)
        val sendable = request.expectedRevision in 0..LAST_EXPECTED_REVISION && request.encoded.isNotBlank() &&
            request.operationId != durable?.operationId
        return status in STARTABLE && continues && sendable
    }

    private fun answers(asked: ArrangementRequest, epoch: UUID, operationId: UUID): Boolean =
        asked.context == context && epoch == context.epoch && operationId == asked.operationId

    private fun settled(asked: ArrangementRequest, result: DisplayArrangementResult) = when (result) {
        is DisplayArrangementResult.Recorded -> receipt(asked, result.record)
        // The same confirm retried after a lost reply: nothing was written twice, and it is the same success.
        is DisplayArrangementResult.AlreadyRecorded -> receipt(asked, result.record)
        is DisplayArrangementResult.Conflict -> failed(AcknowledgementFailure.Conflict, result.current)
        DisplayArrangementResult.OperationMismatch -> failed(AcknowledgementFailure.OperationMismatch)
        DisplayArrangementResult.Ineligible -> failed(AcknowledgementFailure.Ineligible)
        DisplayArrangementResult.StoreChanged -> failed(AcknowledgementFailure.StoreChanged)
        // The store could not prove the write; nothing is claimed saved, and nothing more is claimed here.
        DisplayArrangementResult.ConstraintRefused -> failed(AcknowledgementFailure.ConstraintRefused)
    }

    private fun receipt(asked: ArrangementRequest, record: DisplayArrangementRecord) =
        if (matches(asked, record)) moved(AcknowledgementStatus.Kept, request = null, durable = record)
        else failed(AcknowledgementFailure.ReceiptMismatch)

    private fun matches(asked: ArrangementRequest, record: DisplayArrangementRecord): Boolean {
        val identity = record.configurationDigest == asked.context.configurationDigest &&
            record.operationId == asked.operationId
        val content = record.encoded == asked.encoded && record.previousEncoded == asked.previousEncoded
        val revision = asked.expectedRevision < Long.MAX_VALUE && record.revision == asked.expectedRevision + 1
        return identity && content && revision
    }

    private fun failed(reason: AcknowledgementFailure, conflict: DisplayArrangementRecord? = null) =
        moved(AcknowledgementStatus.Failed, failure = reason, conflict = conflict)

    private fun moved(status: AcknowledgementStatus, request: ArrangementRequest? = this.request,
        durable: DisplayArrangementRecord? = this.durable, failure: AcknowledgementFailure? = null,
        conflict: DisplayArrangementRecord? = null) =
        ScreenArrangementAcknowledgement(context, durable, status, request, failure, conflict, withdrawn)

    companion object {
        /** The highest expected revision the store accepts (DisplayArrangements.confirm: below Long.MAX_VALUE - 1). */
        const val LAST_EXPECTED_REVISION: Long = Long.MAX_VALUE - 2

        private val STARTABLE =
            setOf(AcknowledgementStatus.Ready, AcknowledgementStatus.Kept, AcknowledgementStatus.Failed)
        private val AWAITING = setOf(AcknowledgementStatus.Pending, AcknowledgementStatus.Unknown)

        /** Ready for [context] with the record the caller read for it, or null when that record is another set's. */
        fun start(context: ArrangementContext, durable: DisplayArrangementRecord?): ScreenArrangementAcknowledgement? =
            if (admissible(context, durable)) {
                ScreenArrangementAcknowledgement(context, durable, AcknowledgementStatus.Ready, null, null, null, null)
            } else null

        private fun admissible(context: ArrangementContext, durable: DisplayArrangementRecord?): Boolean =
            context.configurationDigest.isNotBlank() &&
                (durable == null || durable.configurationDigest == context.configurationDigest && durable.revision >= 1)
    }
}
