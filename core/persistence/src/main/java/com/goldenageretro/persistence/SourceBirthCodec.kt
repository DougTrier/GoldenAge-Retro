/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import android.provider.DocumentsContract
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest
import java.util.UUID

internal data class SourceBirth(val gameId: UUID, val evidence: SourceOwnershipEvidence)

/** GARS format1 is retained evidence only, never a substitute for a live private discovery owner. */
internal object SourceBirthCodec {
    private const val MAGIC = 0x47415253
    private const val VERSION = 1
    private val proofOrder = compareBy<RootScopeCurrentProof>({ it.proof.firstRootId }, { it.proof.secondRootId })

    fun encode(birth: SourceBirth): ByteArray? {
        if (!eligible(birth.evidence)) return null
        val scope = birth.evidence.discovery
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            out.writeInt(MAGIC); out.writeInt(VERSION); out.uuid(birth.gameId)
            out.uuid(scope.stamp.ownerGeneration); out.uuid(scope.stamp.action.actionId)
            val action = scope.stamp.action
            out.writeLong(action.registryRevision); out.text(action.phase); out.text(action.afterRootId)
            out.writeLong(action.revision); out.writeLong(scope.stamp.nextScanSequence); out.writeLong(requireNotNull(scope.evidenceRevision))
            out.text(scope.candidateReceipt.rootId); out.text(scope.documentId); out.writeInt(scope.entries.size)
            for (entry in scope.entries.sortedBy { it.receipt.rootId }) {
                out.text(entry.receipt.rootId); out.uuid(entry.receipt.generationId)
                out.writeLong(entry.receipt.rootAvailabilityRevision); out.writeLong(entry.receipt.receiptRevision)
                val root = entry.root.descriptor
                out.text(root.androidProfile); out.text(root.providerAuthority); out.text(root.treeDocumentId)
                val row = entry.observation
                out.text(row.parentDocumentId); out.text(row.mimeType); out.text(row.displayName)
                out.number(row.sizeBytes); out.number(row.lastModifiedMillis); out.number(row.flags)
            }
            out.writeInt(birth.evidence.proofs.size)
            for (current in birth.evidence.proofs.sortedWith(proofOrder)) {
                val proof = current.proof
                out.text(proof.firstRootId); out.text(proof.secondRootId); out.text(proof.relation.name); out.text(proof.proofKind.name)
                out.writeLong(proof.proofRevision); out.writeLong(current.firstAvailabilityRevision); out.writeLong(current.secondAvailabilityRevision)
            }
        }
        // Structural caps bound construction below2MiB even when every permitted string is maximal.
        return bytes.toByteArray().takeIf { it.size <= LocalLibraryBindingGuards.MAX_ORIGIN_BYTES }
    }

    fun decode(bytes: ByteArray): SourceBirth? {
        if (bytes.size > LocalLibraryBindingGuards.MAX_ORIGIN_BYTES) return null
        return try { Reader(ByteBuffer.wrap(bytes)).read() } catch (_: InvalidBirth) { null }
    }

    fun digest(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it.toInt() and 255) }

    private fun eligible(evidence: SourceOwnershipEvidence) = SourceOwnershipStructure.valid(evidence) &&
        evidence.discovery.entries.none { it.observation.mimeType == DocumentsContract.Document.MIME_TYPE_DIR }

    private fun DataOutputStream.uuid(value: UUID) { writeLong(value.mostSignificantBits); writeLong(value.leastSignificantBits) }
    private fun DataOutputStream.text(value: String?) {
        if (value == null) writeInt(-1) else { val bytes = value.toByteArray(Charsets.UTF_8); writeInt(bytes.size); write(bytes) }
    }
    private fun DataOutputStream.number(value: Long?) { writeByte(if (value == null) 0 else 1); if (value != null) writeLong(value) }
    private class InvalidBirth : RuntimeException()

    private class Reader(private val input: ByteBuffer) {
        private val budget = DescriptorClosurePlans.StringBudget()
        fun read(): SourceBirth {
            requireValue(int() == MAGIC && int() == VERSION)
            val game = uuid(); val owner = uuid(); val actionId = uuid()
            val registry = long(); val phase = text(16); val after = string(256, true)
            val action = ScanActionSnapshot(actionId, registry, phase, after, long())
            val stamp = ActionDiscoveryStamp(owner, action, long()); val epoch = long()
            val candidateId = text(256); val documentId = text(4096)
            val count = int(); requireValue(count in 1..ActionDocumentDiscovery.MAX_ENTRIES)
            val entries = ArrayList<ActionDocumentEntry>(count)
            repeat(count) {
                val rootId = text(256)
                requireValue(entries.lastOrNull()?.receipt?.rootId?.let { it < rootId } != false)
                val receipt = ScanPublicationReceipt(rootId, uuid(), long(), long())
                val root = RootScopeObservation(rootId, receipt.rootAvailabilityRevision, RootScopeDescriptor(text(256), text(256), text(4096)))
                val row = ScanObservationRow(receipt.generationId.toString(), documentId, string(4096, true),
                    string(512, true, true), string(4096, true, true), number(), number(), number())
                entries += ActionDocumentEntry(receipt, root, row)
            }
            val proofCount = int(); requireValue(proofCount == count - 1)
            val proofs = ArrayList<RootScopeCurrentProof>(proofCount)
            repeat(proofCount) {
                val first = text(256); val second = text(256)
                val relation = text(32); val kind = text(32)
                val proof = RootScopeProof(first, second, RootScopeRelation.entries.firstOrNull { it.name == relation } ?: invalid(),
                    RootScopeProofKind.entries.firstOrNull { it.name == kind } ?: invalid(), long())
                val current = RootScopeCurrentProof(proof, long(), long())
                requireValue(proofs.lastOrNull()?.let { proofOrder.compare(it, current) < 0 } != false)
                proofs += current
            }
            requireValue(!input.hasRemaining())
            val candidate = entries.singleOrNull { it.receipt.rootId == candidateId } ?: invalid()
            val root = candidate.root.descriptor
            val evidence = SourceOwnershipEvidence(LocalLibrarySourceKey(requireNotNull(root.androidProfile),
                requireNotNull(root.providerAuthority), documentId),
                ActionDocumentCompetitors(stamp, candidate.receipt, documentId, entries.toList(), epoch), proofs.toList())
            requireValue(eligible(evidence))
            return SourceBirth(game, evidence)
        }

        private fun text(limit: Int): String = string(limit, false) ?: invalid()
        private fun string(limit: Int, nullable: Boolean, allowEmpty: Boolean = false): String? {
            val length = int()
            if (length == -1 && nullable) return null
            requireValue(length in 0..limit * 4 && length <= input.remaining())
            val bytes = ByteArray(length); input.get(bytes)
            val value = try {
                Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes)).toString()
            } catch (_: CharacterCodingException) { invalid() }
            requireValue(budget.text(value, limit, allowEmpty))
            return value
        }
        private fun number(): Long? {
            requireValue(input.hasRemaining())
            return when (input.get().toInt()) { 0 -> null; 1 -> long(); else -> invalid() }
        }
        private fun uuid() = UUID(long(), long())
        private fun int(): Int { requireValue(input.remaining() >= 4); return input.int }
        private fun long(): Long { requireValue(input.remaining() >= 8); return input.long }
        private fun requireValue(value: Boolean) { if (!value) invalid() }
        private fun invalid(): Nothing = throw InvalidBirth()
    }
}
