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
import java.util.UUID

/**
 * Turns a classifier Conflict into a record the conflict store will accept.
 *
 * The counterpart to [ClassificationProposalDraft], and the reason the pair is worth having: the
 * classifier's Conflict reasons and the store's conflict reasons are two vocabularies that must
 * stay aligned, and checking one against the other already found a real bug — an outcome the
 * classifier could produce and the store could not name. A bridge that is *checked* keeps that
 * alignment enforced rather than remembered.
 *
 * A conflict records two sides that disagree, and the store requires them to actually differ.
 * Where the mapping fields live is the interesting difference from a proposal: a proposal carrying
 * a mapping id must have selected a platform, so a Conflict proposal cannot carry one — but a
 * conflict record *must* carry it for `ManualValidated`, because the user's mapping is one of the
 * two sides. The mapping is not lost between the two records; it moves to the one that can hold it.
 */
internal object ClassificationConflictDraft {

    /**
     * The version string recorded for the explicit-mapping side.
     *
     * A judgment call worth flagging rather than burying. The store requires a non-blank version
     * per side; a reader supplies its own, and a user's mapping has no "version" except the
     * revision that identifies exactly which edit this was. Using the revision keeps the field
     * meaning what it means on the other side — *which version of this evidence* — instead of
     * recording a rule-set version that says nothing about the mapping. If the original design
     * intended something else here, this is the line to change.
     */
    internal fun mappingVersion(revision: Long): String = "mapping-revision-$revision"

    private fun digest(value: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(value.toByteArray(Charsets.UTF_8))
            .joinToString("") { byte -> "%02x".format(byte) }

    private fun sideDigest(evidence: AutomaticClassification.Evidence, side: String): String =
        digest(side + "\u0001" + ClassificationProposalDraft.canonical(evidence))

    /** Builds the conflict record, or null when this decision is not a recordable conflict. */
    fun from(
        decision: AutomaticClassification.Decision,
        evidence: AutomaticClassification.Evidence,
        conflictId: UUID,
        candidateGameId: UUID,
        outcomeRevision: Long,
        outcomeFingerprint: String,
        mappingId: UUID? = null,
    ): ClassificationConflict? {
        if (decision.outcome != ClassificationProposalOutcome.Conflict) return null
        val validated = evidence.validated
            .filter { it.status == AutomaticClassification.ValidatedEvidence.Status.Validated }

        val value = when (decision.reason) {
            AutomaticClassification.Reason.MappingContradictedByReader -> {
                val mapping = evidence.explicitMapping ?: return null
                if (mappingId == null) return null
                val proven = validated.flatMap { it.platformIds }.distinct().sorted()
                val reader = validated.firstOrNull() ?: return null
                ClassificationConflict(
                    conflictId = conflictId,
                    candidateGameId = candidateGameId,
                    outcomeRevision = outcomeRevision,
                    outcomeFingerprint = outcomeFingerprint,
                    reason = ClassificationConflictReason.ManualValidated,
                    mappingId = mappingId,
                    mappingScope = mapping.scope,
                    mappingRevision = mapping.revision,
                    firstSource = ConflictEvidenceSource.ExplicitMapping,
                    firstVersion = mappingVersion(mapping.revision),
                    firstDigest = sideDigest(evidence, "mapping"),
                    firstPlatforms = listOf(mapping.platformId),
                    secondSource = ConflictEvidenceSource.ValidatedReader,
                    secondVersion = reader.readerVersion,
                    secondDigest = sideDigest(evidence, "reader"),
                    secondPlatforms = proven,
                )
            }

            AutomaticClassification.Reason.ReadersDisagree -> {
                // Group by what each reader concluded, then take the two lowest groups by
                // (platforms, readerId). Deterministic on purpose: the same disagreement must
                // produce the same record every time, or a repeated scan appends a duplicate
                // issue instead of updating one, which DOC-18.03 forbids.
                val sides = validated
                    .groupBy { it.platformIds.distinct().sorted() }
                    .toList()
                    .sortedWith(compareBy(
                        { it.first.joinToString(",") },
                        { it.second.minOf { reader -> reader.readerId } }))
                if (sides.size < 2) return null
                // A readers-disagreement can only arise where no explicit mapping exists -- the
                // classifier consults a mapping first, and a mapping plus validated evidence is
                // either Resolved or a MappingContradictedByReader conflict. So a caller offering
                // a mapping id here is inconsistent with its own evidence, and quietly dropping
                // it would hide that. Refused instead.
                if (mappingId != null) return null
                val (firstPlatforms, firstReaders) = sides[0]
                val (secondPlatforms, secondReaders) = sides[1]
                ClassificationConflict(
                    conflictId = conflictId,
                    candidateGameId = candidateGameId,
                    outcomeRevision = outcomeRevision,
                    outcomeFingerprint = outcomeFingerprint,
                    reason = ClassificationConflictReason.ValidatedValidated,
                    // The store refuses a validated-versus-validated conflict that names a
                    // mapping; no user choice is involved when two readers disagree.
                    mappingId = null,
                    mappingScope = null,
                    mappingRevision = null,
                    firstSource = ConflictEvidenceSource.ValidatedReader,
                    firstVersion = checkNotNull(firstReaders.minByOrNull { it.readerId }) {
                        "Validated conflict side must have at least one reader"
                    }.readerVersion,
                    firstDigest = sideDigest(evidence, "first"),
                    firstPlatforms = firstPlatforms,
                    secondSource = ConflictEvidenceSource.ValidatedReader,
                    secondVersion = checkNotNull(secondReaders.minByOrNull { it.readerId }) {
                        "Validated conflict side must have at least one reader"
                    }.readerVersion,
                    secondDigest = sideDigest(evidence, "second"),
                    secondPlatforms = secondPlatforms,
                )
            }

            else -> return null
        }
        return value.takeIf { it.recordable() }
    }
}

/**
 * The conflict store's structural contract, shared for the same reason the proposal's is.
 *
 * Restating it in a producer would let the two drift, and the drift surfaces at runtime as
 * `EvidenceIneligible` with no statement of which condition failed.
 */
internal fun ClassificationConflict.recordable(): Boolean {
    fun platforms(items: List<String>) = items.size in 1..16 && items == items.sorted() &&
        items.distinct().size == items.size && items.all { it.isNotBlank() }
    if (outcomeRevision <= 0 || !hexDigest(outcomeFingerprint) || !hexDigest(firstDigest) ||
        !hexDigest(secondDigest) || firstVersion.isBlank() || secondVersion.isBlank() ||
        !platforms(firstPlatforms) || !platforms(secondPlatforms) ||
        firstPlatforms == secondPlatforms
    ) return false
    return when (reason) {
        ClassificationConflictReason.ManualValidated ->
            firstSource == ConflictEvidenceSource.ExplicitMapping &&
                secondSource == ConflictEvidenceSource.ValidatedReader &&
                mappingId != null && mappingScope != null && mappingRevision != null
        ClassificationConflictReason.ValidatedValidated ->
            firstSource == ConflictEvidenceSource.ValidatedReader &&
                secondSource == ConflictEvidenceSource.ValidatedReader &&
                mappingId == null && mappingScope == null && mappingRevision == null
    }
}
