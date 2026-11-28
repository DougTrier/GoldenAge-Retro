/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

/** Caller-owned gate that forwards only a whole accepted assembly to the durable admission writer. */
internal class CompleteAssemblyCandidateAdmission(
    private val admissions: UnclassifiedCandidateAdmissions,
) {
    suspend fun admit(
        plan: DescriptorRelationshipPlan,
        provenance: RootReconciliationProvenance,
        candidate: UnclassifiedLocalGameCandidate,
        layout: UnclassifiedContentLayoutResult.Layout,
        assembly: MultiRelationshipEvidenceAssemblyResult,
    ): UnclassifiedCandidateAdmissionResult = when (assembly) {
        is MultiRelationshipEvidenceAssemblyResult.Accepted ->
            admissions.admit(plan, provenance, candidate, layout, assembly.competitorSets)
        MultiRelationshipEvidenceAssemblyResult.EvidenceIneligible ->
            UnclassifiedCandidateAdmissionResult.EvidenceIneligible
        MultiRelationshipEvidenceAssemblyResult.OwnershipIneligible ->
            UnclassifiedCandidateAdmissionResult.OwnershipIneligible
        MultiRelationshipEvidenceAssemblyResult.CapacityRefused ->
            UnclassifiedCandidateAdmissionResult.EvidenceIneligible
    }
}
