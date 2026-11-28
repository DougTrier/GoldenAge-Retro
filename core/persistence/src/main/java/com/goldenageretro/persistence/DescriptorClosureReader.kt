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

internal sealed interface DescriptorClosureReadResult {
    data class Planned(val plan: DescriptorRelationshipPlan, val observations: List<ScanObservationRow>) : DescriptorClosureReadResult
    data class BindingRefused(val documentId: String, val reason: DescriptorReaderStreamBindingResult) : DescriptorClosureReadResult
    data class ReaderRefused(val documentId: String, val reason: DescriptorRelationshipReadResult) : DescriptorClosureReadResult
    data class Rejected(val reason: DescriptorRelationshipPlanRejection) : DescriptorClosureReadResult
    data object Changed : DescriptorClosureReadResult
    data object CapacityRefused : DescriptorClosureReadResult
    data object Busy : DescriptorClosureReadResult
    data object Closed : DescriptorClosureReadResult
    data object Cancelled : DescriptorClosureReadResult
}

/** One foreground closure, using only exact parsed member IDs and the existing per-document authority. */
internal class DescriptorClosureReader(private val binding: DescriptorReaderForegroundBinding) {
    companion object {
        fun forAndroidAuthority(authority: DescriptorReaderAndroidAuthority): DescriptorClosureReader =
            DescriptorClosureReader { authority.bindForPlanner(it) }
    }

    private val active = AtomicBoolean(false)
    private val started = AtomicBoolean(false)
    private val closed = AtomicBoolean(false)
    fun close() { closed.set(true) }

    suspend fun read(receipt: ScanPublicationReceipt, entryDocumentId: String): DescriptorClosureReadResult {
        if (closed.get()) return DescriptorClosureReadResult.Closed
        if (!active.compareAndSet(false, true)) return DescriptorClosureReadResult.Busy
        if (!started.compareAndSet(false, true)) { active.set(false); return DescriptorClosureReadResult.Closed }
        return try {
            val caller = currentCoroutineContext()
            fun checkActive() { caller.ensureActive(); if (closed.get()) throw CancellationException("Closure closed") }
            checkActive()
            val budget = DescriptorClosurePlans.StringBudget()
            if (!budget.text(entryDocumentId) || !budget.text(receipt.rootId) || receipt.rootAvailabilityRevision <= 0 || receipt.receiptRevision <= 0) {
                return DescriptorClosureReadResult.Rejected(DescriptorRelationshipPlanRejection.InvalidReceipt)
            }
            val queue = ArrayDeque<Pair<String, Int>>()
            val queued = hashSetOf(entryDocumentId)
            val observations = LinkedHashMap<String, ScanObservationRow>()
            val declarations = ArrayList<DescriptorRelationshipDeclaration>()
            var tracks = 0
            queue.addLast(entryDocumentId to 1)
            while (queue.isNotEmpty()) {
                checkActive()
                val (documentId, depth) = queue.removeFirst()
                val bound = binding.bind(DescriptorReaderAndroidAuthorityRequest(receipt, null, documentId))
                checkActive()
                val response = bound.result as? DescriptorReaderStreamBindingResult.ReaderResult
                    ?: return DescriptorClosureReadResult.BindingRefused(documentId, bound.result)
                val parsed = response.result as? DescriptorRelationshipReadResult.Parsed
                    ?: return DescriptorClosureReadResult.ReaderRefused(documentId, response.result)
                val input = bound.readerRequest ?: return DescriptorClosureReadResult.Changed
                val node = parsed.declaration
                if (input.receipt != receipt || input.descriptorDocumentId != documentId || input.bytes.isNotEmpty() ||
                    node.descriptorDocumentId != documentId) return DescriptorClosureReadResult.Changed
                if (input.observations.size > 513 || node.members.size !in 1..DescriptorClosurePlans.MAX_MEMBERS ||
                    node.tracks.size > DescriptorClosurePlans.MAX_TRACKS - tracks) return DescriptorClosureReadResult.CapacityRefused
                val byId = input.observations.associateBy { it.documentId }
                if (byId.size != input.observations.size) return DescriptorClosureReadResult.Changed
                val ids = listOf(documentId) + node.members.map { it.documentId }
                if (ids.toSet().size != ids.size) return DescriptorClosureReadResult.Rejected(DescriptorRelationshipPlanRejection.AmbiguousMember)
                val relevant = ArrayList<ScanObservationRow>(ids.size)
                for (id in ids) {
                    checkActive()
                    val row = byId[id] ?: return DescriptorClosureReadResult.Changed
                    if (row.generationId != receipt.generationId.toString()) return DescriptorClosureReadResult.Changed
                    val prior = observations[id]
                    if (prior != null && prior != row) return DescriptorClosureReadResult.Changed
                    if (prior == null) {
                        if (observations.size >= DescriptorClosurePlans.MAX_OBSERVATIONS || !retain(budget, row)) {
                            return DescriptorClosureReadResult.CapacityRefused
                        }
                        observations[id] = row
                    }
                    relevant += row
                }
                if (!retain(budget, node)) return DescriptorClosureReadResult.CapacityRefused
                // Validate this declaration before it can nominate any more provider reads.
                when (val single = DescriptorRelationshipPlanner(receipt, relevant).plan(listOf(node))) {
                    is DescriptorRelationshipPlanResult.Rejected -> return DescriptorClosureReadResult.Rejected(single.reason)
                    is DescriptorRelationshipPlanResult.Planned -> Unit
                }
                declarations += node
                tracks += node.tracks.size
                for (member in relevant.drop(1)) {
                    checkActive()
                    if (member.displayName?.let(DescriptorEligibility::grammarForDisplayName) == null) continue
                    if (depth >= DescriptorClosurePlans.MAX_DEPTH) {
                        return DescriptorClosureReadResult.Rejected(DescriptorRelationshipPlanRejection.ClosureDepthExceeded)
                    }
                    if (member.documentId !in queued) {
                        if (queued.size >= DescriptorClosurePlans.MAX_NODES) return DescriptorClosureReadResult.CapacityRefused
                        queued += member.documentId
                        queue.addLast(member.documentId to depth + 1)
                    }
                }
            }
            checkActive()
            val rows = observations.values.toList()
            val result = when (val planned = DescriptorClosurePlanner(receipt, rows).plan(entryDocumentId, declarations)) {
                is DescriptorRelationshipPlanResult.Planned -> DescriptorClosureReadResult.Planned(planned.plan, rows)
                is DescriptorRelationshipPlanResult.Rejected -> DescriptorClosureReadResult.Rejected(planned.reason)
            }
            checkActive()
            result
        } catch (_: CancellationException) { DescriptorClosureReadResult.Cancelled }
            finally { active.set(false) }
    }

    /** Same logical fields as the pure closure planner, charged before retaining each distinct row/node. */
    private fun retain(budget: DescriptorClosurePlans.StringBudget, row: ScanObservationRow): Boolean =
        budget.text(row.documentId) && budget.optional(row.parentDocumentId) && budget.optional(row.displayName, 255) &&
            budget.optional(row.mimeType, 256) && budget.optional(row.referenceNameKey, 256) &&
            budget.text(row.referenceKeyVersion, 256, allowEmpty = true)

    private fun retain(budget: DescriptorClosurePlans.StringBudget, node: DescriptorRelationshipDeclaration): Boolean =
        budget.text(node.descriptorDocumentId) && budget.text(node.descriptorEvidenceHash, 256) &&
            budget.text(node.primaryMemberDocumentId) && node.members.all {
                budget.text(it.documentId) && budget.text(it.relativeLocator) && budget.text(it.evidenceHash, 256)
            } && node.tracks.all {
                budget.text(it.memberDocumentId) && budget.text(it.mode, 32) && budget.text(it.evidenceHash, 256)
            }
}
