/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Immutable descriptor nomination; the authority supplies the bounded planner graph. */
internal data class DescriptorReaderForegroundCallerRequest(
    val authorityRequest: DescriptorReaderAndroidAuthorityRequest,
    val readerRequest: DescriptorReadRequest,
)

/** One completed authority read and its ephemeral snapshot. Neither value is retained by the caller. */
internal data class DescriptorReaderForegroundBoundRead(
    val readerRequest: DescriptorReadRequest?,
    val result: DescriptorReaderStreamBindingResult,
)

/** Narrow fakeable boundary for the completed Android authority. */
internal fun interface DescriptorReaderForegroundBinding {
    suspend fun bind(request: DescriptorReaderAndroidAuthorityRequest): DescriptorReaderForegroundBoundRead
}

/** Narrow fakeable boundary for one completed foreground planner attempt. */
internal fun interface DescriptorReaderForegroundPlanner {
    suspend fun plan(request: DescriptorReaderForegroundCallerRequest): DescriptorReaderForegroundCallerResult
}

/** Every outcome is transient and does not admit, persist, classify, or publish content. */
internal sealed interface DescriptorReaderForegroundCallerResult {
    data class Planned(val plan: DescriptorRelationshipPlan) : DescriptorReaderForegroundCallerResult
    data class PlannerRejected(val rejection: DescriptorRelationshipPlanRejection) : DescriptorReaderForegroundCallerResult
    data class ReaderRefused(val refusal: DescriptorRelationshipReadResult) : DescriptorReaderForegroundCallerResult
    data class BindingResult(val result: DescriptorReaderStreamBindingResult) : DescriptorReaderForegroundCallerResult
    data object EvidenceIneligible : DescriptorReaderForegroundCallerResult
    data object Busy : DescriptorReaderForegroundCallerResult
    data object Closed : DescriptorReaderForegroundCallerResult
    data object Cancelled : DescriptorReaderForegroundCallerResult
}

/**
 * One explicit foreground owner for one descriptor attempt. It owns no coroutine, retry, queue,
 * provider handle, durable action, or retained result. Lifecycle cancellation belongs to its caller.
 */
internal class DescriptorReaderForegroundCaller(
    private val binding: DescriptorReaderForegroundBinding,
) {
    companion object {
        fun forAndroidAuthority(authority: DescriptorReaderAndroidAuthority): DescriptorReaderForegroundCaller =
            DescriptorReaderForegroundCaller { authority.bindForPlanner(it) }

        fun asPlanner(caller: DescriptorReaderForegroundCaller): DescriptorReaderForegroundPlanner =
            DescriptorReaderForegroundPlanner { caller.plan(it) }
    }

    private val active = AtomicBoolean(false)
    private val closed = AtomicBoolean(false)

    fun close() {
        closed.set(true)
    }

    suspend fun plan(request: DescriptorReaderForegroundCallerRequest): DescriptorReaderForegroundCallerResult {
        if (closed.get()) return DescriptorReaderForegroundCallerResult.Closed
        if (!active.compareAndSet(false, true)) return DescriptorReaderForegroundCallerResult.Busy
        return try {
            currentCoroutineContext().ensureActive()
            if (!request.isExact()) return DescriptorReaderForegroundCallerResult.EvidenceIneligible
            val bound = binding.bind(request.authorityRequest)
            currentCoroutineContext().ensureActive()
            if (closed.get()) return DescriptorReaderForegroundCallerResult.Cancelled
            val readerResult = bound.result as? DescriptorReaderStreamBindingResult.ReaderResult
                ?: return DescriptorReaderForegroundCallerResult.BindingResult(bound.result)
            val parsed = readerResult.result as? DescriptorRelationshipReadResult.Parsed
                ?: return DescriptorReaderForegroundCallerResult.ReaderRefused(readerResult.result)
            val readerRequest = bound.readerRequest
                ?.takeIf { it.matches(request) }
                ?: return DescriptorReaderForegroundCallerResult.EvidenceIneligible
            currentCoroutineContext().ensureActive()
            if (closed.get()) return DescriptorReaderForegroundCallerResult.Cancelled
            when (val planned = DescriptorRelationshipPlanner(readerRequest.receipt, readerRequest.observations)
                .plan(listOf(parsed.declaration))) {
                is DescriptorRelationshipPlanResult.Planned -> DescriptorReaderForegroundCallerResult.Planned(planned.plan)
                is DescriptorRelationshipPlanResult.Rejected -> DescriptorReaderForegroundCallerResult.PlannerRejected(planned.reason)
            }
        } catch (_: CancellationException) {
            DescriptorReaderForegroundCallerResult.Cancelled
        } finally {
            active.set(false)
        }
    }

    private fun DescriptorReaderForegroundCallerRequest.isExact(): Boolean =
        authorityRequest.receipt == readerRequest.receipt &&
            authorityRequest.descriptorDocumentId == readerRequest.descriptorDocumentId &&
            readerRequest.bytes.isEmpty() && readerRequest.observations.size == 1 &&
            readerRequest.observations.singleOrNull { it.documentId == authorityRequest.descriptorDocumentId }
                ?.generationId == authorityRequest.receipt.generationId.toString()

    private fun DescriptorReadRequest.matches(request: DescriptorReaderForegroundCallerRequest): Boolean =
        receipt == request.readerRequest.receipt &&
            descriptorDocumentId == request.readerRequest.descriptorDocumentId &&
            observations.singleOrNull { it.documentId == descriptorDocumentId } == request.readerRequest.observations.single() &&
            observations.size <= 513 &&
            bytes.isEmpty()
}
