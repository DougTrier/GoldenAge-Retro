/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import java.io.DataOutputStream
import java.io.OutputStream
import java.security.DigestOutputStream
import java.security.MessageDigest

/** Canonical v2 encoding for already structurally validated evidence; no legacy format is changed. */
internal object ObservedEvidenceDigests {
    fun relationship(side: ObservedRelationshipEvidence): String = digest {
        text("observed-relationship/v2")
        val relation = side.relationship
        text(relation.descriptorDocumentId); text(relation.descriptorEvidenceHash); text(relation.primaryMemberDocumentId)
        writeInt(relation.members.size)
        for (member in relation.members) { writeInt(member.ordinal); text(member.documentId); text(member.relativeLocator) }
        writeInt(relation.tracks.size)
        for (track in relation.tracks) {
            writeInt(track.ordinal); writeInt(track.memberOrdinal); writeInt(track.trackNumber)
            text(track.mode); writeLong(track.indexFrames); text(track.evidenceHash)
        }
        writeInt(side.observations.size)
        for (row in side.observations.sortedBy { it.documentId }) {
            text(row.documentId); text(row.parentDocumentId); text(row.mimeType); text(row.displayName)
            number(row.sizeBytes); number(row.lastModifiedMillis); number(row.flags)
        }
    }

    fun assembly(value: ObservedEvidenceAssembly): String = digest {
        text("observed-assembly/v2")
        val stamp = value.stamp
        text(stamp.ownerGeneration.toString()); text(stamp.action.actionId.toString()); writeLong(stamp.action.registryRevision)
        text(stamp.action.phase); text(stamp.action.afterRootId); writeLong(stamp.action.revision); writeLong(stamp.nextScanSequence)
        text(value.candidateRootId); text(value.entryDocumentId); writeBoolean(value.explicitEntry)
        writeInt(value.roots.size)
        for (root in value.roots) {
            text(root.receipt.rootId); text(root.receipt.generationId.toString()); writeLong(root.receipt.rootAvailabilityRevision)
            writeLong(root.receipt.receiptRevision); text(root.root.descriptor.androidProfile)
            text(root.root.descriptor.providerAuthority); text(root.root.descriptor.treeDocumentId)
        }
        writeInt(value.descriptors.size)
        for (descriptor in value.descriptors) {
            text(descriptor.rootId); text(descriptor.documentId); text(descriptor.observationDigest); text(descriptor.grammar)
            text(descriptor.descriptorEvidenceHash); text(descriptor.relationshipFingerprint)
        }
        writeInt(value.proofs.size)
        for (current in value.proofs) {
            val proof = current.proof
            text(proof.firstRootId); text(proof.secondRootId); text(proof.relation.name); text(proof.proofKind.name)
            writeLong(proof.proofRevision); writeLong(current.firstAvailabilityRevision); writeLong(current.secondAvailabilityRevision)
        }
    }

    private fun digest(write: DataOutputStream.() -> Unit): String {
        val hash = MessageDigest.getInstance("SHA-256")
        val sink = object : OutputStream() {
            override fun write(value: Int) = Unit
            override fun write(buffer: ByteArray, offset: Int, length: Int) = Unit
        }
        DataOutputStream(DigestOutputStream(sink, hash)).use { it.write() }
        return hash.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }
    private fun DataOutputStream.text(value: String?) {
        if (value == null) { writeInt(-1); return }
        val bytes = value.toByteArray(Charsets.UTF_8)
        writeInt(bytes.size); write(bytes)
    }
    private fun DataOutputStream.number(value: Long?) {
        writeBoolean(value != null); value?.let { writeLong(it) }
    }
}
