/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CompetitorPlanBindingTest {
    @Test fun matchingCurrentPlansBindInCanonicalReceiptOrder() {
        val candidate = input("b-root", "00000000-0000-0000-0000-000000000123")
        val competitor = input("a-root", "00000000-0000-0000-0000-000000000124")
        val discovery = CurrentDocumentCompetitors(candidate.receipt, "cue", listOf(competitor.receipt, candidate.receipt))

        assertEquals(CompetitorPlanBindingResult.Bound(listOf(BoundCompetitorPlan(competitor.receipt, competitor.plan.relationships.single()), BoundCompetitorPlan(candidate.receipt, candidate.plan.relationships.single()))), CompetitorPlanBinding.bind(discovery, listOf(candidate, competitor)))
    }

    @Test fun missingChangedOrStalePlansAreRefused() {
        val candidate = input("b-root", "00000000-0000-0000-0000-000000000123")
        val competitor = input("a-root", "00000000-0000-0000-0000-000000000124")
        val discovery = CurrentDocumentCompetitors(candidate.receipt, "cue", listOf(candidate.receipt, competitor.receipt))
        val changed = competitor.copy(plan = competitor.plan.copy(relationships = listOf(competitor.plan.relationships.single().copy(descriptorEvidenceHash = "changed"))))
        val stale = competitor.copy(provenance = competitor.provenance.copy(provenanceRevision = 2))
        val replacedReceipt = competitor.copy(
            receipt = competitor.receipt.copy(receiptRevision = 2),
            provenance = competitor.provenance.copy(receiptRevision = 2),
        )

        assertEquals(CompetitorPlanBindingResult.EvidenceIneligible, CompetitorPlanBinding.bind(discovery, listOf(candidate)))
        assertEquals(CompetitorPlanBindingResult.EvidenceIneligible, CompetitorPlanBinding.bind(discovery, listOf(candidate, changed)))
        assertEquals(CompetitorPlanBindingResult.EvidenceIneligible, CompetitorPlanBinding.bind(discovery, listOf(candidate, stale)))
        assertEquals(CompetitorPlanBindingResult.EvidenceIneligible, CompetitorPlanBinding.bind(discovery, listOf(candidate, replacedReceipt)))
    }

    @Test fun everyTrackDifferenceRefusesEvenWhenLegacyFingerprintsMatch() {
        val base = input("b-root", "00000000-0000-0000-0000-000000000123")
        val peer = input("a-root", "00000000-0000-0000-0000-000000000124")
        val track = PlannedDescriptorTrack(0, 0, 1, "AUDIO", 0, "track-evidence")
        fun tracked(value: CompetitorPlanInput, tracks: List<PlannedDescriptorTrack>): CompetitorPlanInput {
            val relationship = value.plan.relationships.single().copy(tracks = tracks)
            val plan = value.plan.copy(relationships = listOf(relationship))
            val candidate = (UnclassifiedLocalGameIdentity.candidate(plan, 1) as UnclassifiedLocalGameIdentityResult.Candidate).value
            return value.copy(plan = plan, candidate = candidate, provenance = value.provenance.copy(planDigest = candidate.planDigest))
        }
        val candidate = tracked(base, listOf(track)); val matching = tracked(peer, listOf(track))
        val discovery = CurrentDocumentCompetitors(candidate.receipt, "cue", listOf(candidate.receipt, peer.receipt))
        assertEquals(CompetitorPlanBindingResult.Bound(listOf(BoundCompetitorPlan(matching.receipt, matching.plan.relationships.single()),
            BoundCompetitorPlan(candidate.receipt, candidate.plan.relationships.single()))), CompetitorPlanBinding.bind(discovery, listOf(candidate, matching)))
        for (tracks in listOf(emptyList(), listOf(track.copy(mode = "MODE1/2352")), listOf(track.copy(indexFrames = 150)),
            listOf(track.copy(trackNumber = 2)), listOf(track.copy(evidenceHash = "different")),
            listOf(track, track.copy(ordinal = 1, trackNumber = 2)))) {
            val changed = tracked(peer, tracks)
            assertEquals(RelationshipCompetitorAggregation.fingerprint(candidate.plan.relationships.single()),
                RelationshipCompetitorAggregation.fingerprint(changed.plan.relationships.single()))
            assertEquals(tracks.toString(), CompetitorPlanBindingResult.EvidenceIneligible, CompetitorPlanBinding.bind(discovery, listOf(candidate, changed)))
        }
    }

    @Test fun aCurrentScopedDigestCannotBeAttributedToAnotherDescriptor() {
        val candidate = input("b-root", "00000000-0000-0000-0000-000000000123")
        val peer = input("a-root", "00000000-0000-0000-0000-000000000124")
        val discovery = CurrentDocumentCompetitors(candidate.receipt, "cue", listOf(candidate.receipt, peer.receipt))
        for (wrong in listOf(candidate, peer)) {
            val inputs = listOf(candidate, peer).map { if (it == wrong) it.copy(provenance = it.provenance.copy(descriptorDocumentId = "different")) else it }
            assertEquals(CompetitorPlanBindingResult.EvidenceIneligible, CompetitorPlanBinding.bind(discovery, inputs))
        }
        val scoped = listOf(candidate, peer).map { it.copy(provenance = it.provenance.copy(descriptorDocumentId = "cue")) }
        assertEquals(CompetitorPlanBinding.bind(discovery, listOf(candidate, peer)), CompetitorPlanBinding.bind(discovery, scoped))
    }

    @Test fun legacyBindingConservativelyRefusesIndependentGenerationMemberHashes() {
        fun parsed(root: String, generation: String): CompetitorPlanInput {
            val receipt = ScanPublicationReceipt(root, UUID.fromString(generation), 1, 1)
            val observations = listOf(
                ScanObservationRow(generation, "cue", "folder", "application/octet-stream", "game.cue", 52, 7, 0),
                ScanObservationRow(generation, "bin", "folder", "application/octet-stream", "game.bin", 4096, 9, 0),
            )
            val bytes = "FILE \"game.bin\" BINARY\nTRACK 01 AUDIO\nINDEX 01 00:00:00\n".toByteArray()
            val declaration = (DescriptorRelationshipReader.read(DescriptorReadRequest(receipt, "cue", bytes, observations)) as DescriptorRelationshipReadResult.Parsed).declaration
            val plan = (DescriptorRelationshipPlanner(receipt, observations).plan(listOf(declaration)) as DescriptorRelationshipPlanResult.Planned).plan
            val candidate = (UnclassifiedLocalGameIdentity.candidate(plan, 1) as UnclassifiedLocalGameIdentityResult.Candidate).value
            return CompetitorPlanInput(receipt, RootReconciliationProvenance(root, receipt.generationId, 1, 1, candidate.planDigest, 1, "cue"), candidate, plan)
        }
        val first = parsed("a-root", "00000000-0000-0000-0000-000000000132")
        val second = parsed("b-root", "00000000-0000-0000-0000-000000000133")
        val discovery = CurrentDocumentCompetitors(first.receipt, "cue", listOf(first.receipt, second.receipt))
        org.junit.Assert.assertNotEquals(first.plan.relationships.single().members.single().evidenceHash, second.plan.relationships.single().members.single().evidenceHash)
        assertEquals(CompetitorPlanBindingResult.EvidenceIneligible, CompetitorPlanBinding.bind(discovery, listOf(first, second)))
    }

    private fun input(root: String, id: String): CompetitorPlanInput {
        val receipt = ScanPublicationReceipt(root, UUID.fromString(id), 1, 1)
        val plan = DescriptorRelationshipPlan(receipt, listOf(PlannedDescriptorRelationship("cue", "cue-hash", "track", listOf(PlannedDescriptorMember(0, "track", "tracks/one.bin", "track-hash")))))
        val candidate = (UnclassifiedLocalGameIdentity.candidate(plan, 1) as UnclassifiedLocalGameIdentityResult.Candidate).value
        return CompetitorPlanInput(receipt, RootReconciliationProvenance(root, receipt.generationId, 1, 1, candidate.planDigest, 1), candidate, plan)
    }
}
