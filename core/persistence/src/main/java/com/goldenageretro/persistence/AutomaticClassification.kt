/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

/**
 * The automatic classifier: evidence in, one decision out, no authority to act on it.
 *
 * This is the piece IMP-06.04 named as remaining. [ClassificationProposals] already owns the
 * immutable evidence store and deliberately holds no assignment authority; this owns the opposite
 * half and holds no storage authority. It reads nothing, writes nothing, and touches no Android
 * API — which is what makes every rule below testable against the fixtures DOC-18.03 requires.
 *
 * **What it is not allowed to do** is the substance of the design, so it is stated first. A
 * filename is untrusted text that anyone can write. A suffix match therefore *suggests* candidates
 * and never establishes a platform, even when exactly one candidate is listed — otherwise the name
 * of a file would decide how its bytes are interpreted, which is the whole attack. Folder names,
 * title similarity and catalog hints are weaker still: DOC-18.03 says they may not conflict with a
 * validated header as though they were authoritative, so they cannot create a conflict and cannot
 * resolve one.
 *
 * Precedence follows the evidence source, most authoritative first: an explicit mapping the user
 * made, then a validated reader, then local identity, then a rule hint. The order is not a
 * ranking of confidence but of *ownership*: the first two are decisions somebody is accountable
 * for, and the last is a guess about a string.
 */
internal object AutomaticClassification {

    /** Why a decision came out the way it did. Bounded, enumerated, and safe to persist. */
    internal enum class Reason {
        ExplicitMappingApplied,
        ValidatedSinglePlatform,
        LocalIdentityResolved,
        SuffixSuggestsOnly,
        SeveralCandidates,
        MappingContradictedByReader,
        ReadersDisagree,
        UnknownSuffix,
        UnsupportedFormatOrVersion,
        InvalidStructure,
        BoundExceeded,
        EvidenceUnavailable,
    }

    /** A user's durable choice, with the scope it was made at. Most specific scope wins. */
    internal data class ExplicitMapping(
        val platformId: String,
        val scope: ClassificationMappingScope,
        val revision: Long,
    )

    /** What a supported reader actually proved about the bytes. */
    internal data class ValidatedEvidence(
        val readerId: String,
        val readerVersion: String,
        val platformIds: List<String>,
        val status: Status,
    ) {
        internal enum class Status { Validated, UnsupportedVersion, InvalidStructure, Deferred }
    }

    /** Optional identity evidence. It must name its exact algorithm and version to be usable. */
    internal data class LocalIdentity(
        val algorithm: String,
        val algorithmVersion: String,
        val platformId: String?,
        val exactMatch: Boolean,
    )

    /**
     * Everything known about one candidate. [folderHints] and [titleHints] are recorded so their
     * origin is auditable, and are deliberately never consulted to resolve or to conflict.
     */
    internal data class Evidence(
        val originalName: String,
        val explicitMapping: ExplicitMapping? = null,
        val validated: List<ValidatedEvidence> = emptyList(),
        val localIdentity: LocalIdentity? = null,
        val folderHints: List<String> = emptyList(),
        val titleHints: List<String> = emptyList(),
        val previousAssignment: String? = null,
        val boundExceeded: Boolean = false,
    )

    internal data class Decision(
        val outcome: ClassificationProposalOutcome,
        val source: ClassificationEvidenceSource,
        val selectedPlatformId: String?,
        val candidatePlatformIds: List<String>,
        val ruleId: String?,
        val ruleSetVersion: String,
        val reason: Reason,
        /**
         * The previous durable assignment, carried through a failed or incomplete recheck.
         * DOC-18.03: never erase a choice on a read error, and keep the retained choice visibly
         * distinct from current evidence — so it travels beside the outcome, never as it.
         */
        val retainedAssignment: String? = null,
    )

    fun classify(evidence: Evidence): Decision {
        val rule = ClassificationRules.match(evidence.originalName)
        // Rule set 1 is frozen and names one console twice (`mega-drive`, `genesis`); fold its
        // aliases so a hint names each registered platform once (PLATFORM-EVIDENCE Part E).
        val candidates = rule?.candidatePlatformIds.orEmpty().map(PlatformRegistry::canonical).distinct()

        // A bound was hit, so nothing was fully observed. An incomplete look is never a
        // conclusion about the file, and the previous choice survives it untouched.
        if (evidence.boundExceeded) {
            return decision(ClassificationProposalOutcome.LimitReached,
                ClassificationEvidenceSource.RuleHint, null, candidates, rule,
                Reason.BoundExceeded, evidence.previousAssignment)
        }

        val validated = evidence.validated.filter { it.status == ValidatedEvidence.Status.Validated }
        val unsupported = evidence.validated.any { it.status == ValidatedEvidence.Status.UnsupportedVersion }
        val invalid = evidence.validated.any { it.status == ValidatedEvidence.Status.InvalidStructure }
        val deferred = evidence.validated.any { it.status == ValidatedEvidence.Status.Deferred }
        val proven = validated.flatMap { it.platformIds }.distinct()

        // An explicit mapping is a decision the user made and outranks automatic ranking -- but a
        // validated reader that contradicts it is a visible conflict, never a silent override in
        // either direction. Guessing here is how a library launches the wrong thing.
        evidence.explicitMapping?.let { mapping ->
            if (proven.isNotEmpty() && mapping.platformId !in proven) {
                return decision(ClassificationProposalOutcome.Conflict,
                    ClassificationEvidenceSource.ExplicitMapping, null,
                    (proven + mapping.platformId).distinct(), rule,
                    Reason.MappingContradictedByReader, evidence.previousAssignment)
            }
            return decision(ClassificationProposalOutcome.Resolved,
                ClassificationEvidenceSource.ExplicitMapping, mapping.platformId,
                candidates, rule, Reason.ExplicitMappingApplied)
        }

        if (invalid) {
            return decision(ClassificationProposalOutcome.Invalid,
                ClassificationEvidenceSource.ValidatedReader, null, candidates, rule,
                Reason.InvalidStructure, evidence.previousAssignment)
        }
        if (unsupported) {
            return decision(ClassificationProposalOutcome.Unsupported,
                ClassificationEvidenceSource.ValidatedReader, null, candidates, rule,
                Reason.UnsupportedFormatOrVersion, evidence.previousAssignment)
        }

        // Several candidates and a contradiction are different things, and only one is a Conflict.
        //
        // Two readers that each validated and disagree is contradictory evidence: somebody is
        // wrong, and the store carries that as ValidatedValidated. But one reader legitimately
        // reporting several compatible platforms is not a contradiction at all -- nothing
        // disagrees, the evidence simply does not narrow. DOC-18.03 is explicit: "Multiple valid
        // candidates remain Needs platform."
        //
        // The distinction was not obvious from the spec alone. It became visible in the conflict
        // store's vocabulary, which offers exactly ManualValidated and ValidatedValidated -- a
        // single reader's several candidates fits neither, because there is no second source to
        // name. A Conflict here would have been unrecordable.
        if (proven.size > 1) {
            return if (validated.size > 1) {
                decision(ClassificationProposalOutcome.Conflict,
                    ClassificationEvidenceSource.ValidatedReader, null, proven, rule,
                    Reason.ReadersDisagree, evidence.previousAssignment)
            } else {
                decision(ClassificationProposalOutcome.NeedsPlatform,
                    ClassificationEvidenceSource.ValidatedReader, null, proven, rule,
                    Reason.SeveralCandidates, evidence.previousAssignment)
            }
        }

        if (proven.size == 1) {
            return decision(ClassificationProposalOutcome.Resolved,
                ClassificationEvidenceSource.ValidatedReader, proven.single(),
                candidates.ifEmpty { proven }, rule, Reason.ValidatedSinglePlatform)
        }

        // Identity evidence may settle a remaining ambiguity, but only an exact match from a
        // named algorithm and version. A weak or partial fingerprint cannot merge games.
        evidence.localIdentity?.let { identity ->
            if (identity.exactMatch && identity.platformId != null &&
                identity.algorithm.isNotBlank() && identity.algorithmVersion.isNotBlank()
            ) {
                return decision(ClassificationProposalOutcome.Resolved,
                    ClassificationEvidenceSource.LocalIdentity, identity.platformId,
                    candidates, rule, Reason.LocalIdentityResolved)
            }
        }

        // Everything below here is a suggestion. Note that a single candidate falls through to
        // NeedsPlatform exactly like several do: "one candidate" is a property of the table, not
        // evidence about these bytes, and DOC-18.03 refuses it in as many words.
        val reason = when {
            rule == null -> Reason.UnknownSuffix
            deferred -> Reason.EvidenceUnavailable
            candidates.size > 1 -> Reason.SeveralCandidates
            candidates.size == 1 -> Reason.SuffixSuggestsOnly
            else -> Reason.SuffixSuggestsOnly
        }
        return decision(ClassificationProposalOutcome.NeedsPlatform,
            ClassificationEvidenceSource.RuleHint, null, candidates, rule, reason,
            evidence.previousAssignment)
    }

    private fun decision(
        outcome: ClassificationProposalOutcome,
        source: ClassificationEvidenceSource,
        selected: String?,
        candidates: List<String>,
        rule: ClassificationRule?,
        reason: Reason,
        retained: String? = null,
    ) = Decision(
        outcome = outcome,
        source = source,
        selectedPlatformId = selected,
        candidatePlatformIds = candidates,
        ruleId = rule?.ruleId,
        ruleSetVersion = ClassificationRules.RULE_SET_VERSION,
        reason = reason,
        retainedAssignment = retained,
    )
}
