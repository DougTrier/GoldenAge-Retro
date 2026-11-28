/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import java.util.UUID

/** Pure structural checks shared by current reads and historical births; never proves current access. */
internal object SourceOwnershipStructure {
    fun valid(evidence: SourceOwnershipEvidence): Boolean {
        val scope = evidence.discovery
        val action = scope.stamp.action
        val budget = DescriptorClosurePlans.StringBudget()
        if (scope.entries.size !in 1..ActionDocumentDiscovery.MAX_ENTRIES || evidence.proofs.size != scope.entries.size - 1 ||
            action.phase !in setOf("ready","partial") || action.registryRevision < 0 || action.revision <= 0 || scope.stamp.nextScanSequence <= 0 ||
            scope.evidenceRevision == null || scope.evidenceRevision !in 0 until Long.MAX_VALUE ||
            !budget.optional(action.afterRootId, 256) || !budget.text(scope.documentId) ||
            !budget.text(evidence.key.androidProfile, 256) || !budget.text(evidence.key.providerAuthority, 256) ||
            evidence.key.documentId != scope.documentId) return false
        val roots = HashMap<String, ActionDocumentEntry>()
        val generations = HashSet<UUID>()
        for (entry in scope.entries) {
            val receipt = entry.receipt
            val root = entry.root
            val row = entry.observation
            val namespace = root.descriptor
            if (!budget.text(receipt.rootId, 256) || receipt.rootAvailabilityRevision <= 0 || receipt.receiptRevision <= 0 ||
                root.rootId != receipt.rootId || root.revision != receipt.rootAvailabilityRevision ||
                namespace.androidProfile != evidence.key.androidProfile || namespace.providerAuthority != evidence.key.providerAuthority ||
                namespace.treeDocumentId == null || !budget.text(namespace.treeDocumentId) ||
                row.generationId != receipt.generationId.toString() || row.documentId != scope.documentId ||
                !budget.optional(row.parentDocumentId) || row.mimeType?.let { !budget.text(it, 512, true) } == true ||
                row.displayName?.let { !budget.text(it, 4096, true) } == true ||
                row.sizeBytes?.let { it < 0 } == true || row.lastModifiedMillis?.let { it < 0 } == true ||
                row.flags?.let { it < 0 } == true || row.referenceNameKey != null || row.referenceKeyVersion != "" ||
                roots.put(receipt.rootId, entry) != null || !generations.add(receipt.generationId)) return false
        }
        val candidate = roots[scope.candidateReceipt.rootId] ?: return false
        if (candidate.receipt != scope.candidateReceipt || scope.entries.any {
            it.observation.copy(generationId = "") != candidate.observation.copy(generationId = "")
        }) return false
        val pairs = HashSet<Pair<String, String>>()
        for (current in evidence.proofs) {
            val proof = current.proof
            if (!budget.text(proof.firstRootId, 256) || !budget.text(proof.secondRootId, 256) ||
                proof.firstRootId >= proof.secondRootId || proof.proofRevision <= 0 ||
                proof.proofKind != RootScopeProofKind.ProviderValidated) return false
            val peerId = when (candidate.receipt.rootId) {
                proof.firstRootId -> proof.secondRootId
                proof.secondRootId -> proof.firstRootId
                else -> return false
            }
            val peer = roots[peerId] ?: return false
            val consumed = RootScopeProofConsumer.consume(RootScopeProofCandidate(candidate.receipt, candidate.observation,
                peer.receipt, peer.observation), current, pairs)
            if (consumed !is RootScopeProofConsumerResult.Reusable || RootScopeOwnerSelector.owner(current) != candidate.receipt.rootId) return false
            pairs += proof.firstRootId to proof.secondRootId
        }
        return true
    }
}
