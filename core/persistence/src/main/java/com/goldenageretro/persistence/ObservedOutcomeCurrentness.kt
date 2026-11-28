/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.room.PooledConnection
import com.goldenageretro.persistence.ObservedOutcomeRows.Companion.invalid
import com.goldenageretro.persistence.ObservedOutcomeRows.Companion.number
import com.goldenageretro.persistence.ObservedOutcomeRows.Companion.text
import java.util.UUID
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.ensureActive

/** Read-only v2 authority: retained coverage plus the exact current stamp, sources, layout and proofs. */
internal object ObservedOutcomeCurrentness {
    suspend fun valid(db: PooledConnection, meta: StoreMeta, outcome: DurableReconciliationOutcome,
        caller: CoroutineContext, projection: ((DescriptorProjectionShape) -> Unit)? = null): Boolean = try {
        validate(db, meta, outcome, caller, projection)
        true
    } catch (_: ObservedOutcomeInvalid) { false
    } catch (_: ObservedAdmissionRefusal) { false
    } catch (_: CandidateAdmissionRollback) { false
    } catch (_: ScanSequenceRejected) { false
    } catch (_: DescriptorBatchRejected) { false
    } catch (_: IllegalArgumentException) { false }

    private suspend fun validate(db: PooledConnection, meta: StoreMeta, outcome: DurableReconciliationOutcome, caller: CoroutineContext,
        projection: ((DescriptorProjectionShape) -> Unit)?) {
        caller.ensureActive()
        if (outcome.evidenceVersion != 2L || outcome.outcomeRevision != 1L || outcome.kind != RetainedReconciliationOutcomeKind.Recorded ||
            outcome.provenanceDescriptorDocumentId == null) invalid()
        val rows = ObservedOutcomeRows(db, caller)
        val id = listOf(outcome.candidateGameId.toString())
        val scope = rows.read("reconciliation_observed_scope", listOf(text("actionId", 36), number("actionRevision"),
            number("registryRevision"), number("nextScanSequence"), text("entryDescriptorDocumentId"), number("relationshipCount"),
            number("rootCount"), number("descriptorCount"), number("proofCount")), "candidateGameId=?", id, 1).singleOrNull() ?: invalid()
        val count = scope.int(5)
        if (count !in 1..128 || scope.int(6) !in 1..129 || scope.int(7) !in 1..2_176 || scope.int(8) !in 0..128 ||
            scope.text(4) != outcome.provenanceDescriptorDocumentId) invalid()
        val stamp = stamp(db, rows, meta, scope)
        val roots = roots(rows, id)
        if (roots.size != scope.int(6)) invalid()
        val byRoot = roots.associateBy { it.receipt.rootId }
        val descriptors = rows.read("reconciliation_observed_descriptor", listOf(text("rootId"), text("documentId"), text("observationDigest", 64),
            text("grammar", 32), text("descriptorEvidenceHash", 64), text("relationshipFingerprint", 64)), "candidateGameId=?", id, 2_176).map {
            ObservedDescriptorDependency(it.text(0), it.text(1), it.text(2), it.text(3), it.text(4), it.text(5))
        }.sortedWith(compareBy({ it.rootId }, { it.documentId }))
        if (descriptors.size != scope.int(7) || descriptors.count { it.rootId == outcome.rootId } != count) invalid()
        val proofs = rows.read("reconciliation_observed_proof", listOf(text("firstRootId"), text("secondRootId"), text("relation", 32),
            text("proofKind", 32), number("proofRevision"), number("firstAvailabilityRevision"), number("secondAvailabilityRevision")),
            "candidateGameId=?", id, 128).map {
            RootScopeCurrentProof(RootScopeProof(it.text(0), it.text(1), RootScopeRelation.valueOf(it.text(2)), RootScopeProofKind.valueOf(it.text(3)),
                it.number(4)), it.number(5), it.number(6))
        }.sortedWith(compareBy({ it.proof.firstRootId }, { it.proof.secondRootId }))
        if (proofs.size != scope.int(8)) invalid()
        for (root in roots) {
            caller.ensureActive()
            DescriptorBatchTransactions.fence(db, stamp.action, root.receipt)
            val actual = rows.read("library_root", listOf(number("availabilityRevision"), text("androidProfile", 256),
                text("providerAuthority", 256), text("treeDocumentId")), "rootId=? AND availability='available'", listOf(root.receipt.rootId), 1).singleOrNull() ?: invalid()
            if (RootScopeObservation(root.receipt.rootId, actual.number(0), RootScopeDescriptor(actual.text(1), actual.text(2), actual.text(3))) != root.root) invalid()
        }
        for (proof in proofs) {
            caller.ensureActive()
            if (RootScopeRelationTransactions.currentProof(db, proof.proof.firstRootId, proof.proof.secondRootId) != proof) invalid()
        }
        val (plan, layout) = ObservedContentEvidence.plan(rows, outcome, scope.text(4), count)
        if (byRoot[outcome.rootId]?.receipt != plan.receipt) invalid()
        val scopes = ArrayList<ObservedDescriptorScope>(count)
        for (template in plan.relationships) {
            caller.ensureActive()
            val dependencies = descriptors.filter { it.documentId == template.descriptorDocumentId }
            if (dependencies.size !in 1..17) invalid()
            val evidence = dependencies.map { dependency ->
                val root = byRoot[dependency.rootId] ?: invalid()
                val journal = rows.read("scan_descriptor_observation", listOf(text("evidenceDigest", 64), text("grammar", 32)),
                    "generationId=? AND documentId=?", listOf(root.receipt.generationId.toString(), dependency.documentId), 1).singleOrNull() ?: invalid()
                if (journal.text(0) != dependency.observationDigest || journal.text(1) != dependency.grammar) invalid()
                val side = ObservedContentEvidence.side(rows, root, template)
                if (dependency.descriptorEvidenceHash != template.descriptorEvidenceHash ||
                    ObservedEvidenceDigests.relationship(side) != dependency.relationshipFingerprint) invalid()
                side
            }
            val entries = evidence.map { side -> ActionDocumentEntry(side.receipt, side.root,
                side.observations.singleOrNull { it.documentId == template.descriptorDocumentId } ?: invalid()) }
            scopes += ObservedDescriptorScope(ActionDocumentCompetitors(stamp, plan.receipt, template.descriptorDocumentId, entries), evidence)
        }
        val assembly = (ObservedEvidenceAssemblies.assemble(plan, scopes, proofs) as? ObservedEvidenceAssemblyResult.Accepted)?.value ?: invalid()
        if (assembly.fingerprint != outcome.assemblyFingerprint || assembly.roots != roots || assembly.descriptors != descriptors || assembly.proofs != proofs) invalid()
        ObservedReconciliationRows.requireExact(db, outcome, assembly, caller)
        CandidateContentTransactions.requireNewLayout(db, plan, UnclassifiedLocalGameCandidate(outcome.candidateGameId, outcome.planDigest), layout)
        caller.ensureActive()
        if (projection != null) {
            val observations = linkedMapOf<String, ScanObservationRow>()
            for (scope in scopes) {
                val own = scope.evidence.singleOrNull { it.receipt.rootId == outcome.rootId } ?: invalid()
                for (row in own.observations) {
                    val previous = observations.put(row.documentId, row)
                    if (previous != null && previous != row) invalid()
                }
            }
            val root = byRoot[outcome.rootId]?.root ?: invalid()
            val built = DescriptorProjectionShape.build(root, plan, observations.values.toList()) as? DescriptorProjectionShapeResult.Ready ?: invalid()
            caller.ensureActive()
            projection(built.shape)
        }
    }

    private suspend fun stamp(db: PooledConnection, rows: ObservedOutcomeRows, meta: StoreMeta, scope: ObservedOutcomeRows.Row): ActionDiscoveryStamp {
        val action = rows.read("scan_action", listOf(number("registryRevision"), text("phase", 32), text("afterRootId", 256, true),
            number("actionRevision"), number("activeSlot", true)), "actionId=?", listOf(scope.text(0)), 1).singleOrNull() ?: invalid()
        if (action.text(1) !in setOf("ready", "partial") || action.optionalNumber(4) != 1L || action.number(0) != scope.number(2) || action.number(3) != scope.number(1)) invalid()
        val epoch = RootRegistryEpoch.current(db) ?: invalid()
        val next = ScanAdmissionSequence.observe(db)
        if (epoch != scope.number(2) || next != scope.number(3)) invalid()
        val snapshot = ScanActionSnapshot(UUID.fromString(scope.text(0)), action.number(0), action.text(1), action.optionalText(2), action.number(3))
        ScanActionScopeQueries.requireTerminalPhase(db, snapshot)
        return ActionDiscoveryStamp(UUID.fromString(meta.generation), snapshot, next)
    }

    private suspend fun roots(rows: ObservedOutcomeRows, id: List<String>): List<ObservedRootDependency> =
        rows.read("reconciliation_observed_root", listOf(text("rootId"), text("generationId", 36), number("rootAvailabilityRevision"),
            number("receiptRevision"), text("androidProfile", 256), text("providerAuthority", 256), text("treeDocumentId")), "candidateGameId=?", id, 129).map {
            val receipt = ScanPublicationReceipt(it.text(0), UUID.fromString(it.text(1)), it.number(2), it.number(3))
            ObservedRootDependency(receipt, RootScopeObservation(receipt.rootId, receipt.rootAvailabilityRevision, RootScopeDescriptor(it.text(4), it.text(5), it.text(6))))
        }.sortedBy { it.receipt.rootId }
}
