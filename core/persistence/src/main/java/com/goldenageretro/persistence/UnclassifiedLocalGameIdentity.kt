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
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.UUID

/** Opaque candidate identity derived only from already-admitted immutable scan evidence. */
internal data class UnclassifiedLocalGameCandidate(val gameId: UUID, val planDigest: String)

internal sealed interface UnclassifiedLocalGameIdentityResult {
    data class Candidate(val value: UnclassifiedLocalGameCandidate) : UnclassifiedLocalGameIdentityResult
    data object InvalidEvidence : UnclassifiedLocalGameIdentityResult
}

/**
 * Builds a deterministic, platform-free candidate identity without touching durable state.
 *
 * This is deliberately not a content admission writer. A later transaction must still revalidate the
 * receipt, provenance revision and ownership evidence before it can create any durable relationship.
 */
internal object UnclassifiedLocalGameIdentity {
    fun candidate(
        plan: DescriptorRelationshipPlan,
        reconciliationProvenanceRevision: Long,
    ): UnclassifiedLocalGameIdentityResult {
        if (reconciliationProvenanceRevision <= 0L || !isValid(plan)) {
            return UnclassifiedLocalGameIdentityResult.InvalidEvidence
        }
        val digest = digest(canonicalPlanBytes(plan))
        val identityName = canonicalIdentityBytes(digest, reconciliationProvenanceRevision)
        return UnclassifiedLocalGameIdentityResult.Candidate(
            UnclassifiedLocalGameCandidate(uuidV5(NAMESPACE, identityName), digest),
        )
    }

    fun contentSetId(candidate: UnclassifiedLocalGameCandidate, relationship: PlannedDescriptorRelationship): UUID =
        uuidV5(NAMESPACE, bytes { output ->
            output.writeText(SET_DOMAIN)
            output.writeText(candidate.gameId.toString())
            output.writeText(relationship.descriptorDocumentId)
            output.writeText(relationship.descriptorEvidenceHash)
        })

    private fun isValid(plan: DescriptorRelationshipPlan): Boolean {
        if (plan.entryDescriptorDocumentId != null) return DescriptorClosurePlans.validate(plan) == null
        val receipt = plan.receipt
        if (receipt.rootId.isBlank() || receipt.rootAvailabilityRevision <= 0L ||
            receipt.receiptRevision <= 0L || plan.relationships.isEmpty()) return false
        val descriptors = HashSet<String>()
        val documents = HashSet<String>()
        return plan.relationships.all { relationship ->
            relationship.descriptorDocumentId.isNotBlank() && relationship.descriptorEvidenceHash.isNotBlank() &&
                relationship.primaryMemberDocumentId.isNotBlank() && relationship.members.isNotEmpty() &&
                descriptors.add(relationship.descriptorDocumentId) && documents.add(relationship.descriptorDocumentId) &&
                relationship.members.withIndex().all { (ordinal, member) ->
                    member.ordinal == ordinal && member.documentId.isNotBlank() && member.relativeLocator.isNotBlank() &&
                        member.evidenceHash.isNotBlank() && documents.add(member.documentId)
                } && relationship.members.any { it.documentId == relationship.primaryMemberDocumentId } &&
                relationship.tracks.withIndex().all { (ordinal, track) ->
                    track.ordinal == ordinal && track.memberOrdinal in relationship.members.indices && track.trackNumber > 0 &&
                        track.mode.isNotBlank() && track.indexFrames >= 0 && track.evidenceHash.isNotBlank()
                } && relationship.tracks.map { it.trackNumber }.distinct().size == relationship.tracks.size
        }
    }

    private fun canonicalPlanBytes(plan: DescriptorRelationshipPlan): ByteArray = bytes { output ->
        output.writeText(if (plan.entryDescriptorDocumentId == null) PLAN_DOMAIN else CLOSURE_PLAN_DOMAIN)
        plan.entryDescriptorDocumentId?.let {
            output.writeText(it)
            output.writeInt(plan.relationships.size)
        }
        output.writeText(plan.receipt.rootId)
        output.writeText(plan.receipt.generationId.toString())
        output.writeLong(plan.receipt.rootAvailabilityRevision)
        output.writeLong(plan.receipt.receiptRevision)
        plan.relationships.sortedBy { it.descriptorDocumentId }.forEach { relationship ->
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
            output.writeInt(relationship.tracks.size)
            relationship.tracks.forEach { track ->
                output.writeInt(track.ordinal)
                output.writeInt(track.memberOrdinal)
                output.writeInt(track.trackNumber)
                output.writeText(track.mode)
                output.writeLong(track.indexFrames)
                output.writeText(track.evidenceHash)
            }
        }
    }

    private fun canonicalIdentityBytes(planDigest: String, provenanceRevision: Long): ByteArray = bytes { output ->
        output.writeText(IDENTITY_DOMAIN)
        output.writeText(planDigest)
        output.writeLong(provenanceRevision)
    }

    private fun bytes(write: (DataOutputStream) -> Unit): ByteArray = ByteArrayOutputStream().use { buffer ->
        DataOutputStream(buffer).use(write)
        buffer.toByteArray()
    }

    private fun DataOutputStream.writeText(value: String) {
        val bytes = value.toByteArray(Charsets.UTF_8)
        writeInt(bytes.size)
        write(bytes)
    }

    private fun digest(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") {
        "%02x".format(it.toInt() and 0xff)
    }

    private fun uuidV5(namespace: UUID, name: ByteArray): UUID {
        val namespaceBytes = ByteBuffer.allocate(16).putLong(namespace.mostSignificantBits)
            .putLong(namespace.leastSignificantBits).array()
        val hash = MessageDigest.getInstance("SHA-1").digest(namespaceBytes + name)
        hash[6] = ((hash[6].toInt() and 0x0f) or 0x50).toByte()
        hash[8] = ((hash[8].toInt() and 0x3f) or 0x80).toByte()
        return ByteBuffer.wrap(hash, 0, 16).let { UUID(it.long, it.long) }
    }

    private const val PLAN_DOMAIN = "goldenage-retro/descriptor-plan/v1"
    private const val CLOSURE_PLAN_DOMAIN = "goldenage-retro/descriptor-closure-plan/v2"
    private const val IDENTITY_DOMAIN = "goldenage-retro/local-unclassified/v1"
    private const val SET_DOMAIN = "goldenage-retro/local-unclassified-set/v1"
    private val NAMESPACE = UUID.fromString("a0c7f4a0-5c1e-5bb5-9c91-06a5c5b58f21")
}
