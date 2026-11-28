/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import java.security.MessageDigest

/** Caller-supplied bytes for one observed descriptor; provider reads occur before this pure boundary. */
internal data class DescriptorReadRequest(
    val receipt: ScanPublicationReceipt,
    val descriptorDocumentId: String,
    val bytes: ByteArray,
    val observations: List<ScanObservationRow>,
)

internal sealed interface DescriptorRelationshipReadResult {
    data class Parsed(val declaration: DescriptorRelationshipDeclaration) : DescriptorRelationshipReadResult
    data object EvidenceIneligible : DescriptorRelationshipReadResult
    data object UnsupportedFormat : DescriptorRelationshipReadResult
    data object InvalidStructure : DescriptorRelationshipReadResult
    data object ReferenceIneligible : DescriptorRelationshipReadResult
    data object LimitReached : DescriptorRelationshipReadResult
}

/** Resolves pure descriptor syntax against exact frozen observations without provider or store access. */
internal object DescriptorRelationshipReader {
    fun read(request: DescriptorReadRequest): DescriptorRelationshipReadResult {
        if (request.receipt.rootId.isBlank() || request.receipt.rootAvailabilityRevision <= 0 ||
            request.receipt.receiptRevision <= 0 || request.descriptorDocumentId.isBlank()) {
            return DescriptorRelationshipReadResult.EvidenceIneligible
        }
        if (request.bytes.size > 1_048_576 || request.observations.size > 8_320) return DescriptorRelationshipReadResult.LimitReached
        if (request.observations.map { it.documentId }.distinct().size != request.observations.size ||
            request.observations.any { it.generationId != request.receipt.generationId.toString() || it.documentId.isBlank() }) {
            return DescriptorRelationshipReadResult.EvidenceIneligible
        }
        val descriptor = request.observations.singleOrNull { it.documentId == request.descriptorDocumentId }
            ?: return DescriptorRelationshipReadResult.EvidenceIneligible
        val syntax = when (val result = DescriptorSyntaxReader.read(descriptor.displayName, request.bytes)) {
            is DescriptorSyntaxReadResult.Parsed -> result.syntax
            DescriptorSyntaxReadResult.UnsupportedFormat -> return DescriptorRelationshipReadResult.UnsupportedFormat
            DescriptorSyntaxReadResult.InvalidStructure -> return DescriptorRelationshipReadResult.InvalidStructure
            DescriptorSyntaxReadResult.ReferenceIneligible -> return DescriptorRelationshipReadResult.ReferenceIneligible
            DescriptorSyntaxReadResult.LimitReached -> return DescriptorRelationshipReadResult.LimitReached
        }
        val graph = ObservationGraph(request.observations)
        val claimed = hashSetOf(descriptor.documentId)
        val members = ArrayList<DescriptorMemberDeclaration>(syntax.locators.size)
        for (locator in syntax.locators) {
            val segments = descriptorReferenceSegments(locator) ?: return DescriptorRelationshipReadResult.ReferenceIneligible
            val target = graph.resolve(descriptor, segments) ?: return DescriptorRelationshipReadResult.ReferenceIneligible
            if (!claimed.add(target.documentId)) return DescriptorRelationshipReadResult.ReferenceIneligible
            members += DescriptorMemberDeclaration(target.documentId, locator, DescriptorMemberEvidence.hash(target))
        }
        val descriptorHash = request.bytes.sha256()
        val tracks = syntax.tracks.map { track ->
            val member = members[track.memberOrdinal]
            // Preserve the existing v1 evidence digests: syntax separation is not an identity migration.
            val evidence = when (syntax.format) {
                DescriptorSyntaxFormat.Cue -> listOf("goldenage-retro/cue-track/v1", descriptorHash,
                    member.documentId, track.number.toString(), track.mode, track.frames.toString())
                DescriptorSyntaxFormat.Gdi -> listOf("goldenage-retro/gdi-track/v1", descriptorHash,
                    track.number.toString(), track.frames.toString(), track.mode.substringAfter("GDI-").substringBefore('-'),
                    track.mode.substringAfterLast('-'), member.documentId)
                DescriptorSyntaxFormat.Playlist -> error("Playlist syntax cannot contain tracks")
            }
            DescriptorTrackDeclaration(member.documentId, track.number, track.mode, track.frames,
                evidence.joinToString("\u0000").toByteArray().sha256())
        }
        return DescriptorRelationshipReadResult.Parsed(DescriptorRelationshipDeclaration(
            descriptor.documentId, descriptorHash, members.first().documentId, members, tracks,
        ))
    }

    private class ObservationGraph(observations: List<ScanObservationRow>) {
        private val children = observations.groupBy { it.parentDocumentId }

        fun resolve(descriptor: ScanObservationRow, segments: List<String>): ScanObservationRow? {
            var parent = descriptor.parentDocumentId
            var result: ScanObservationRow? = null
            val visited = hashSetOf(descriptor.documentId)
            parent?.let { visited.add(it) }
            for ((index, segment) in segments.withIndex()) {
                result = children[parent].orEmpty().singleOrNull { it.displayName == segment } ?: return null
                if (!visited.add(result.documentId)) return null
                if (index < segments.lastIndex && result.mimeType != DIRECTORY_MIME) return null
                parent = result.documentId
            }
            return result?.takeIf { it.mimeType != DIRECTORY_MIME }
        }
    }

    private fun ByteArray.sha256(): String = MessageDigest.getInstance("SHA-256").digest(this).joinToString("") {
        "%02x".format(it.toInt() and 0xff)
    }

    private const val DIRECTORY_MIME = "vnd.android.document/directory"
}
