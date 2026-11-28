/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.security.MessageDigest

/** Immutable caller-supplied coverage for one planned descriptor relationship. */
internal data class RelationshipCompetitorSet(
    val candidateReceipt: ScanPublicationReceipt,
    val descriptorDocumentId: String,
    val relationshipFingerprint: String,
    val coverageComplete: Boolean,
    val competitors: List<RelationshipCompetitor>,
)

internal data class RelationshipCompetitor(
    val receipt: ScanPublicationReceipt,
    val descriptorDocumentId: String,
    val relationshipFingerprint: String,
    val proof: RootScopeCurrentProof?,
)

internal sealed interface RelationshipCompetitorAggregationResult {
    data class Accepted(val ownerRootIds: Map<String, String>) : RelationshipCompetitorAggregationResult
    data object EvidenceIneligible : RelationshipCompetitorAggregationResult
    data object OwnershipIneligible : RelationshipCompetitorAggregationResult
    data object CapacityRefused : RelationshipCompetitorAggregationResult
}

/**
 * Validates bounded caller-discovered relationship competitors without querying a provider or store.
 */
internal object RelationshipCompetitorAggregation {
    const val MAX_RELATIONSHIPS = 128
    const val MAX_COMPETITORS_PER_RELATIONSHIP = 16

    fun aggregate(
        plan: DescriptorRelationshipPlan,
        competitorSets: List<RelationshipCompetitorSet>,
    ): RelationshipCompetitorAggregationResult {
        if (plan.relationships.size !in 1..MAX_RELATIONSHIPS || competitorSets.size > MAX_RELATIONSHIPS) {
            return RelationshipCompetitorAggregationResult.CapacityRefused
        }
        val expected = plan.relationships.associateBy { it.descriptorDocumentId }
        if (expected.size != plan.relationships.size || competitorSets.size != expected.size) {
            return RelationshipCompetitorAggregationResult.EvidenceIneligible
        }
        val supplied = competitorSets.associateBy { it.descriptorDocumentId }
        if (supplied.size != competitorSets.size || supplied.keys != expected.keys) {
            return RelationshipCompetitorAggregationResult.EvidenceIneligible
        }
        val owners = LinkedHashMap<String, String>(expected.size)
        for ((descriptorDocumentId, relationship) in expected.toSortedMap()) {
            val set = supplied.getValue(descriptorDocumentId)
            val fingerprint = fingerprint(relationship)
            if (set.candidateReceipt != plan.receipt || set.relationshipFingerprint != fingerprint ||
                !set.coverageComplete || set.competitors.size > MAX_COMPETITORS_PER_RELATIONSHIP) {
                return if (set.competitors.size > MAX_COMPETITORS_PER_RELATIONSHIP) {
                    RelationshipCompetitorAggregationResult.CapacityRefused
                } else RelationshipCompetitorAggregationResult.EvidenceIneligible
            }
            if (set.competitors.isEmpty()) {
                owners[descriptorDocumentId] = plan.receipt.rootId
                continue
            }
            val roots = HashSet<String>(set.competitors.size)
            for (competitor in set.competitors) {
                if (competitor.receipt.rootId == plan.receipt.rootId || !roots.add(competitor.receipt.rootId) ||
                    competitor.descriptorDocumentId != descriptorDocumentId ||
                    competitor.relationshipFingerprint != fingerprint ||
                    !proofSelectsCandidate(plan.receipt, competitor.receipt, competitor.proof)) {
                    return RelationshipCompetitorAggregationResult.OwnershipIneligible
                }
            }
            owners[descriptorDocumentId] = plan.receipt.rootId
        }
        return RelationshipCompetitorAggregationResult.Accepted(owners)
    }

    fun fingerprint(relationship: PlannedDescriptorRelationship): String = sha256(bytes { output ->
        output.writeText(FINGERPRINT_DOMAIN)
        output.writeText(relationship.descriptorDocumentId)
        output.writeText(relationship.descriptorEvidenceHash)
        output.writeText(relationship.primaryMemberDocumentId)
        output.writeInt(relationship.members.size)
        relationship.members.forEach { member ->
            output.writeInt(member.ordinal)
            output.writeText(member.documentId)
            output.writeText(member.relativeLocator)
            output.writeText(member.evidenceHash)
        }
    })

    private fun proofSelectsCandidate(
        candidate: ScanPublicationReceipt,
        competitor: ScanPublicationReceipt,
        current: RootScopeCurrentProof?,
    ): Boolean {
        val proof = current ?: return false
        val pair = canonical(candidate.rootId, competitor.rootId) ?: return false
        if (proof.proof.firstRootId != pair.first || proof.proof.secondRootId != pair.second ||
            proof.proof.proofKind != RootScopeProofKind.ProviderValidated) return false
        val firstReceipt = if (candidate.rootId == pair.first) candidate else competitor
        val secondReceipt = if (candidate.rootId == pair.second) candidate else competitor
        return proof.firstAvailabilityRevision == firstReceipt.rootAvailabilityRevision &&
            proof.secondAvailabilityRevision == secondReceipt.rootAvailabilityRevision &&
            RootScopeOwnerSelector.owner(proof) == candidate.rootId
    }

    private fun canonical(first: String, second: String): Pair<String, String>? =
        if (first.isBlank() || second.isBlank() || first == second) null else if (first < second) first to second else second to first

    private fun bytes(write: (DataOutputStream) -> Unit): ByteArray = ByteArrayOutputStream().use { buffer ->
        DataOutputStream(buffer).use(write)
        buffer.toByteArray()
    }

    private fun DataOutputStream.writeText(value: String) {
        val bytes = value.toByteArray(Charsets.UTF_8)
        writeInt(bytes.size)
        write(bytes)
    }

    private fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") {
        "%02x".format(it.toInt() and 0xff)
    }

    private const val FINGERPRINT_DOMAIN = "goldenage-retro/relationship-competitor/v1"
}
