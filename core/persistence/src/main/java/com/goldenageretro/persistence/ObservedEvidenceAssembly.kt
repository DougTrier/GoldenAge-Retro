/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

/** Supplied observations only; coverage remains private to the original discovery operations. */
internal data class ObservedDescriptorScope(val discovery: ActionDocumentCompetitors, val evidence: List<ObservedRelationshipEvidence>)
internal data class ObservedRootDependency(val receipt: ScanPublicationReceipt, val root: RootScopeObservation)
internal data class ObservedDescriptorDependency(val rootId: String, val documentId: String, val observationDigest: String,
    val grammar: String, val descriptorEvidenceHash: String, val relationshipFingerprint: String)
internal data class ObservedEvidenceAssembly(val stamp: ActionDiscoveryStamp, val candidateRootId: String,
    val entryDocumentId: String, val explicitEntry: Boolean, val roots: List<ObservedRootDependency>,
    val descriptors: List<ObservedDescriptorDependency>, val proofs: List<RootScopeCurrentProof>, val fingerprint: String)
internal sealed interface ObservedEvidenceAssemblyResult {
    data class Accepted(val value: ObservedEvidenceAssembly) : ObservedEvidenceAssemblyResult
    data object EvidenceIneligible : ObservedEvidenceAssemblyResult
    data object OwnershipIneligible : ObservedEvidenceAssemblyResult
    data object CapacityRefused : ObservedEvidenceAssemblyResult
}

/** Bounded pure validation. An Accepted result is never a durable write or currentness authority. */
internal object ObservedEvidenceAssemblies {
    private class Refused(val result: ObservedEvidenceAssemblyResult) : RuntimeException()

    fun assemble(plan: DescriptorRelationshipPlan, scopes: List<ObservedDescriptorScope>,
        proofs: List<RootScopeCurrentProof>): ObservedEvidenceAssemblyResult = try {
        Attempt(plan, scopes, proofs).assemble()
    } catch (failure: Refused) { failure.result }

    private class Attempt(val plan: DescriptorRelationshipPlan, val scopes: List<ObservedDescriptorScope>,
        val suppliedProofs: List<RootScopeCurrentProof>) {
        val budget = DescriptorClosurePlans.StringBudget()
        val roots = HashMap<String, ObservedRootDependency>()
        val descriptors = HashMap<Pair<String, String>, ObservedDescriptorDependency>()
        val sources = HashMap<Pair<String, String>, ScanObservationRow>()
        val descriptorMembers = HashSet<Pair<String, String>>()

        fun assemble(): ObservedEvidenceAssemblyResult {
            capacity(plan.relationships.size in 1..128 && scopes.size in 1..128 && suppliedProofs.size <= 128)
            eligible(scopes.all { it.discovery.evidenceRevision == null })
            eligible(scopes.size == plan.relationships.size)
            val entry = plan.entryDescriptorDocumentId ?: plan.relationships.singleOrNull()?.descriptorDocumentId ?: reject()
            val stamp = scopes.first().discovery.stamp
            eligible(stamp.action.phase in setOf("ready","partial") && stamp.action.registryRevision > 0 && stamp.action.revision > 0 && stamp.nextScanSequence > 0)
            text(entry); text(plan.receipt.rootId); stamp.action.afterRootId?.let { text(it) }
            val nodes = HashMap<String, PlannedDescriptorRelationship>()
            var totalTracks = 0
            for (node in plan.relationships) {
                capacity(node.members.size <= 64 && node.tracks.size <= 4_096)
                totalTracks += node.tracks.size
                capacity(totalTracks <= 4_096)
                text(node.descriptorDocumentId)
                eligible(nodes.put(node.descriptorDocumentId, node) == null)
            }
            val seen = HashSet<String>()
            for (scope in scopes) {
                val discovery = scope.discovery
                capacity(discovery.entries.size <= 17 && scope.evidence.size <= 17)
                eligible(discovery.entries.isNotEmpty() && discovery.entries.size == scope.evidence.size &&
                    discovery.stamp == stamp && discovery.candidateReceipt == plan.receipt && seen.add(discovery.documentId))
                text(discovery.documentId)
                val node = nodes[discovery.documentId] ?: reject()
                readScope(scope, node)
            }
            eligible(seen == nodes.keys && descriptorMembers.all { it in descriptors })
            // Keep legacy singletons normalized; explicit multi-node closure is the only new graph form.
            eligible((plan.entryDescriptorDocumentId == null && plan.relationships.size == 1) ||
                (plan.entryDescriptorDocumentId != null && plan.relationships.size > 1))
            eligible(DescriptorClosurePlans.validate(plan.copy(entryDescriptorDocumentId = entry), allowSingleton = true) == null)
            val proofs = validateProofs(entry)
            val assembly = ObservedEvidenceAssembly(stamp, plan.receipt.rootId, entry, plan.entryDescriptorDocumentId != null,
                roots.values.sortedBy { it.receipt.rootId }, descriptors.values.sortedWith(compareBy({ it.rootId }, { it.documentId })),
                proofs, "")
            return ObservedEvidenceAssemblyResult.Accepted(assembly.copy(fingerprint = ObservedEvidenceDigests.assembly(assembly)))
        }

        private fun readScope(scope: ObservedDescriptorScope, node: PlannedDescriptorRelationship) {
            val entries = HashMap<String, ActionDocumentEntry>()
            for (entry in scope.discovery.entries) {
                text(entry.receipt.rootId); text(entry.root.rootId)
                optional(entry.root.descriptor.androidProfile, 256); optional(entry.root.descriptor.providerAuthority, 256)
                optional(entry.root.descriptor.treeDocumentId)
                val row = entry.observation
                text(row.documentId); optional(row.parentDocumentId); optional(row.mimeType, 256); optional(row.displayName, 255)
                eligible(entries.put(entry.receipt.rootId, entry) == null)
            }
            val seenRoots = HashSet<String>()
            var candidateFingerprint: String? = null
            val fingerprints = HashSet<String>()
            for (side in scope.evidence) {
                when (ObservedRelationshipComparison.validate(side, budget)) {
                    null -> Unit
                    ObservedRelationshipComparisonResult.CapacityRefused -> capacity(false)
                    else -> reject()
                }
                eligible(seenRoots.add(side.receipt.rootId))
                val entry = entries[side.receipt.rootId] ?: reject()
                val descriptor = side.observations.single { it.documentId == side.relationship.descriptorDocumentId }
                eligible(side.relationship.descriptorDocumentId == node.descriptorDocumentId && side.receipt == entry.receipt &&
                    side.root == entry.root && sourceEqual(descriptor, entry.observation))
                val previous = roots.put(side.receipt.rootId, ObservedRootDependency(side.receipt, side.root))
                eligible(previous == null || previous == roots[side.receipt.rootId])
                capacity(roots.size <= 129)
                for (row in side.observations) {
                    val key = side.receipt.rootId to row.documentId
                    val prior = sources.putIfAbsent(key, row)
                    eligible(prior == null || sourceEqual(prior, row))
                    if (row.documentId != descriptor.documentId && row.displayName?.let(DescriptorEligibility::grammarForDisplayName) != null) {
                        descriptorMembers += key
                    }
                }
                val fingerprint = ObservedEvidenceDigests.relationship(side)
                fingerprints += fingerprint
                if (side.receipt.rootId == plan.receipt.rootId) {
                    eligible(side.receipt == plan.receipt && side.relationship == node)
                    candidateFingerprint = fingerprint
                }
                val dependency = ObservedDescriptorDependency(side.receipt.rootId, descriptor.documentId,
                    descriptorObservationEvidenceDigest(descriptor.documentId, descriptor.parentDocumentId, descriptor.mimeType,
                        descriptor.displayName, descriptor.sizeBytes, descriptor.lastModifiedMillis, descriptor.flags),
                    checkNotNull(DescriptorEligibility.grammarForDisplayName(requireNotNull(descriptor.displayName))) {
                        "Eligible descriptor missing grammar for ${descriptor.displayName}"
                    }.name,
                    side.relationship.descriptorEvidenceHash, fingerprint)
                eligible(descriptors.put(side.receipt.rootId to descriptor.documentId, dependency) == null)
                capacity(descriptors.size <= 2_176)
            }
            eligible(seenRoots == entries.keys && candidateFingerprint != null && fingerprints == setOf(candidateFingerprint))
        }

        private fun validateProofs(entryDocumentId: String): List<RootScopeCurrentProof> {
            val candidate = roots[plan.receipt.rootId] ?: reject()
            val entryRoots = scopes.single { it.discovery.documentId == entryDocumentId }.discovery.entries.map { it.receipt.rootId }.toSet()
            ownership(roots.values.map { it.receipt.generationId }.toSet().size == roots.size)
            val seenPeers = HashSet<String>()
            for (current in suppliedProofs) {
                val proof = current.proof
                text(proof.firstRootId); text(proof.secondRootId)
                ownership(proof.firstRootId < proof.secondRootId && proof.proofRevision > 0 &&
                    proof.proofKind == RootScopeProofKind.ProviderValidated &&
                    (proof.firstRootId == plan.receipt.rootId || proof.secondRootId == plan.receipt.rootId))
                val first = roots[proof.firstRootId] ?: rejectOwnership()
                val second = roots[proof.secondRootId] ?: rejectOwnership()
                ownership(current.firstAvailabilityRevision == first.receipt.rootAvailabilityRevision &&
                    current.secondAvailabilityRevision == second.receipt.rootAvailabilityRevision)
                val peer = if (proof.firstRootId == candidate.receipt.rootId) second else first
                // A child relationship can be observed through this grant without owning its standalone entry.
                val selectedOwner = RootScopeOwnerSelector.owner(current)
                ownership(selectedOwner != null && (peer.receipt.rootId !in entryRoots || selectedOwner == plan.receipt.rootId))
                ownership(seenPeers.add(peer.receipt.rootId) && peer.receipt.generationId != candidate.receipt.generationId &&
                    peer.root.descriptor.androidProfile == candidate.root.descriptor.androidProfile &&
                    peer.root.descriptor.providerAuthority == candidate.root.descriptor.providerAuthority)
            }
            ownership(seenPeers == roots.keys - plan.receipt.rootId)
            return suppliedProofs.sortedWith(compareBy({ it.proof.firstRootId }, { it.proof.secondRootId }))
        }

        private fun text(value: String, limit: Int = 4_096) {
            if (!budget.text(value, limit)) { capacity(!budget.capacityExceeded); reject() }
        }
        private fun optional(value: String?, limit: Int = 4_096) { value?.let { text(it, limit) } }
    }

    private fun sourceEqual(a: ScanObservationRow, b: ScanObservationRow): Boolean =
        a.generationId == b.generationId && a.documentId == b.documentId && a.parentDocumentId == b.parentDocumentId &&
            a.mimeType == b.mimeType && a.displayName == b.displayName && a.sizeBytes == b.sizeBytes &&
            a.lastModifiedMillis == b.lastModifiedMillis && a.flags == b.flags
    private fun eligible(value: Boolean) { if (!value) reject() }
    private fun capacity(value: Boolean) { if (!value) throw Refused(ObservedEvidenceAssemblyResult.CapacityRefused) }
    private fun ownership(value: Boolean) { if (!value) rejectOwnership() }
    private fun reject(): Nothing = throw Refused(ObservedEvidenceAssemblyResult.EvidenceIneligible)
    private fun rejectOwnership(): Nothing = throw Refused(ObservedEvidenceAssemblyResult.OwnershipIneligible)
}
