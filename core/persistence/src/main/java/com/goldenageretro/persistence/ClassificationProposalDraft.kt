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
 * Turns a classifier [AutomaticClassification.Decision] into a proposal the store will accept.
 *
 * The two halves were built to refuse each other's authority, which leaves exactly one thing
 * between them, and it is not a formality. [ClassificationProposals] enforces a strict structural
 * contract, and a decision does not satisfy it by construction: `Resolved` requires the candidate
 * list to be *exactly* the selected platform, every proposal requires between one and sixteen
 * sorted distinct candidates, and both digests must be 64 lowercase hex characters. A writer that
 * passed a decision through unchanged would be refused with `EvidenceIneligible` and no statement
 * of which condition failed.
 *
 * So this builds the proposal and then checks it against [structurallyValid] — the store's own
 * rule, shared rather than restated, so the two cannot drift.
 *
 * **A decision with no candidate platforms yields no proposal at all.** That is not a gap. A
 * proposal is a statement about candidate platforms, and DOC-18.03 says an unknown suffix
 * "remains a discoverable observation, not a disposable file" — an observation, which some other
 * record holds. Inventing a placeholder platform to satisfy the contract would put a guess into
 * the evidence store, which is the one thing that store exists to prevent.
 */
internal object ClassificationProposalDraft {

    /**
     * The canonical evidence encoding that [evidenceDigest] hashes.
     *
     * Deterministic and explicit: the same evidence must produce the same digest on any device
     * and any run, because the digest is how a later rule version recognises which observations
     * an unchanged input already covers. Fields are length-prefixed so that no combination of
     * values can be rearranged into another one — without it, a folder hint ending in a
     * separator and a title hint beginning with one would collide.
     */
    internal fun canonical(evidence: AutomaticClassification.Evidence): String = buildString {
        fun field(label: String, value: String?) {
            append(label).append(':')
            if (value == null) append("-\u0000") else append(value.length).append('\u0000').append(value)
            append('\u0001')
        }
        field("name", evidence.originalName)
        field("mapping", evidence.explicitMapping?.let { "${it.platformId}@${it.scope.name}#${it.revision}" })
        field("identity", evidence.localIdentity?.let {
            "${it.algorithm}/${it.algorithmVersion}/${it.platformId}/${it.exactMatch}"
        })
        field("bound", evidence.boundExceeded.toString())
        for (reader in evidence.validated.sortedWith(
            compareBy({ it.readerId }, { it.readerVersion }, { it.status.name }))
        ) {
            field("reader", "${reader.readerId}/${reader.readerVersion}/${reader.status.name}/" +
                reader.platformIds.sorted().joinToString(","))
        }
        // Hints are digested although they never influence the outcome. They are part of what was
        // observed, so a change in them is a genuinely different observation worth re-recording.
        for (hint in evidence.folderHints.sorted()) field("folder", hint)
        for (hint in evidence.titleHints.sorted()) field("title", hint)
    }

    internal fun evidenceDigest(evidence: AutomaticClassification.Evidence): String =
        MessageDigest.getInstance("SHA-256")
            .digest(canonical(evidence).toByteArray(Charsets.UTF_8))
            .joinToString("") { byte -> "%02x".format(byte) }

    /**
     * Builds the proposal, or null when there is nothing to propose.
     *
     * [proposalId] is supplied rather than derived, because identity of a record is the caller's
     * concern and deriving it here would quietly decide whether a re-observation updates a
     * proposal or creates a second one.
     */
    fun from(
        decision: AutomaticClassification.Decision,
        evidence: AutomaticClassification.Evidence,
        proposalId: UUID,
        candidateGameId: UUID,
        outcomeRevision: Long,
        outcomeFingerprint: String,
        variantScope: String? = null,
        mappingId: UUID? = null,
    ): ClassificationProposal? {
        val platforms = when (decision.outcome) {
            // The store requires the candidate list to be exactly the conclusion, so a resolved
            // proposal carries one platform and not the wider list that was considered.
            ClassificationProposalOutcome.Resolved ->
                listOfNotNull(decision.selectedPlatformId)
            else -> decision.candidatePlatformIds.filter { it.isNotBlank() }.distinct().sorted()
        }
        if (platforms.isEmpty() || platforms.size > 16) return null

        // When a mapping may be referenced, and when it must not be.
        //
        // Two separate constraints meet here, and only one of them is visible in the structural
        // contract. The store also queries the mapping with `requireNotNull(selectedPlatformId)`,
        // so a proposal carrying a mappingId whose outcome selected nothing would throw inside
        // the transaction rather than being refused. A Conflict therefore records no mappingId,
        // even though the mapping is exactly what it conflicts with -- the conflicting platform
        // is preserved in the candidate list instead.
        //
        // The other direction matters just as much: a Resolved proposal sourced from the user's
        // mapping must carry the id and revision, because that pair is what lets the store detect
        // MappingChanged. Recording the conclusion without it silently drops the CAS.
        val referencesMapping = evidence.explicitMapping != null &&
            decision.outcome == ClassificationProposalOutcome.Resolved &&
            decision.source == ClassificationEvidenceSource.ExplicitMapping
        if (referencesMapping != (mappingId != null)) return null
        val mapping = evidence.explicitMapping.takeIf { referencesMapping }

        val value = ClassificationProposal(
            proposalId = proposalId,
            candidateGameId = candidateGameId,
            outcomeRevision = outcomeRevision,
            outcomeFingerprint = outcomeFingerprint,
            source = decision.source,
            sourceVersion = decision.ruleSetVersion,
            evidenceDigest = evidenceDigest(evidence),
            variantScope = variantScope,
            mappingScope = mapping?.scope ?: ClassificationMappingScope.None,
            expectedMappingRevision = mapping?.revision,
            outcome = decision.outcome,
            selectedPlatformId = decision.selectedPlatformId,
            platformIds = platforms,
            mappingId = mappingId,
        )
        // Held to the store's own rule rather than to a restatement of it. A draft that would be
        // refused is not returned, so the refusal surfaces here with the inputs still in hand.
        return value.takeIf { it.structurallyValid() }
    }
}
