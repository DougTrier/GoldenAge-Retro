/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.room.execSQL
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ObservedReconciliationAdmissionTest {
    @Test fun currentProjectionReadsExactNestedAndChildShapesWithoutPublishingOrChangingRows() = runBlocking {
        fixture { f ->
            val childPlan = f.plan.copy(relationships = listOf(f.plan.relationships.first { it.descriptorDocumentId == "cue" }), entryDescriptorDocumentId = null)
            val child = (ObservedReconciliationAdmissions.forStore(f.store).admit(childPlan, null,
                f.inputs.filter { it.scope.discovery.documentId == "cue" }, f.proofs) as ObservedReconciliationAdmissionResult.Recorded).value
            val parent = (f.admit() as ObservedReconciliationAdmissionResult.Recorded).value
            val before = f.counts(contentTables + dependencyTables)
            val reader = f.store.currentReconciliationOutcomes()
            val parentRead = reader.readProjection(parent.candidateGameId) as DescriptorProjectionReadResult.Ready
            val childRead = reader.readProjection(child.candidateGameId) as DescriptorProjectionReadResult.Ready
            assertEquals(parent, parentRead.outcome); assertEquals(child, childRead.outcome)
            assertEquals(LocalLibrarySourceKey("0", "fixture", "playlist"), parentRead.shape.key)
            assertEquals(setOf("playlist", "cue", "bin"), parentRead.shape.coveredDocumentIds())
            assertEquals(DescriptorProjectionRelation.Subordinate, parentRead.shape.relationTo(childRead.shape))
            assertEquals(before, f.counts(contentTables + dependencyTables))
        }
    }

    @Test fun projectionReadRefusesStaleOrAlteredDependenciesAndNeverReturnsPartialShape() = runBlocking {
        val changes = listOf(
            "DELETE FROM reconciliation_observed_descriptor WHERE documentId='cue'",
            "UPDATE content_member SET evidenceHash='altered' WHERE role='primary_member'",
            "UPDATE root_scope_relation SET proofRevision=proofRevision+1",
            "UPDATE scan_publication_receipt SET receiptRevision=receiptRevision+1 WHERE rootId='a'",
        )
        for (change in changes) fixture { f ->
            val outcome = (f.admit() as ObservedReconciliationAdmissionResult.Recorded).value
            val reader = f.store.currentReconciliationOutcomes()
            assertTrue(reader.readProjection(outcome.candidateGameId) is DescriptorProjectionReadResult.Ready)
            f.sql(change)
            val before = f.counts(contentTables + dependencyTables)
            assertTrue(reader.readProjection(outcome.candidateGameId) is DescriptorProjectionReadResult.Refused)
            assertEquals(before, f.counts(contentTables + dependencyTables))
        }
    }

    @Test fun projectionSnapshotCannotRemainCurrentAfterStopOrCrossStoreGeneration() = runBlocking {
        fixture { f ->
            val outcome = (f.admit() as ObservedReconciliationAdmissionResult.Recorded).value
            val reader = f.store.currentReconciliationOutcomes()
            val snapshot = reader.readProjection(outcome.candidateGameId) as DescriptorProjectionReadResult.Ready
            assertEquals(DescriptorProjectionReadResult.Refused(CurrentReconciliationOutcomeResult.StoreChanged),
                CurrentReconciliationOutcomes(f.store, UUID.randomUUID()).readProjection(outcome.candidateGameId))
            ScanActionMembership.forStore(f.store).stop(f.action.actionId, f.action.revision)
            assertTrue(reader.readProjection(outcome.candidateGameId) is DescriptorProjectionReadResult.Refused)
            assertEquals(setOf("playlist", "cue", "bin"), snapshot.shape.coveredDocumentIds())
            assertEquals(1L, f.count("reconciliation_outcome"))
        }
    }

    @Test fun nestedGraphCommitsOnceWithExactDependenciesAndCurrentReader() = runBlocking {
        fixture { f ->
            val writer = ObservedReconciliationAdmissions.forStore(f.store)
            val outcome = (writer.admit(f.plan, null, f.inputs, f.proofs) as ObservedReconciliationAdmissionResult.Recorded).value
            assertEquals(2L, outcome.evidenceVersion)
            assertEquals("playlist", outcome.provenanceDescriptorDocumentId)
            assertEquals(listOf(1L, 2L, 4L, 1L), f.counts(dependencyTables))
            assertEquals(listOf(1L, 2L, 4L, 1L, 1L, 1L), f.counts(contentTables))
            assertEquals(ObservedReconciliationAdmissionResult.AlreadyRecorded(outcome), writer.admit(f.plan, null, f.inputs, f.proofs))
            assertEquals(CurrentReconciliationOutcomeResult.Ready(CurrentReconciliationOutcome(outcome)),
                CurrentReconciliationOutcomes(f.store, f.store.snapshot().generation).read(outcome.candidateGameId))
        }
    }

    @Test fun explicitReopenWithNewDiscoveryOwnersRetainsTheExactPair() = runBlocking {
        fixture { f ->
            val first = (f.admit() as ObservedReconciliationAdmissionResult.Recorded).value
            f.store.close()
            val reopened = DurableStore.open(context, f.name)
            try {
                val inputs = inputs(reopened, f.action, f.sides)
                val result = ObservedReconciliationAdmissions.forStore(reopened).admit(f.plan, null, inputs, f.proofs)
                assertEquals(ObservedReconciliationAdmissionResult.AlreadyRecorded(first), result)
            } finally { reopened.close() }
        }
    }

    @Test fun childAndEntryScopesRemainIndependent() = runBlocking {
        fixture { f ->
            val childPlan = f.plan.copy(relationships = listOf(f.plan.relationships.first { it.descriptorDocumentId == "cue" }), entryDescriptorDocumentId = null)
            val child = ObservedReconciliationAdmissions.forStore(f.store).admit(childPlan, null,
                f.inputs.filter { it.scope.discovery.documentId == "cue" }, f.proofs)
            assertTrue(child is ObservedReconciliationAdmissionResult.Recorded)
            assertTrue(f.admit() is ObservedReconciliationAdmissionResult.Recorded)
            assertEquals(2L, f.count("descriptor_reconciliation_provenance"))
            assertEquals(2L, f.count("game_identity"))
        }
    }

    @Test fun ignoredAndAbortedWritesRollBackEveryPartOfNewAdmission() = runBlocking {
        for (table in contentTables + dependencyTables) for (mode in listOf("IGNORE", "ABORT, 'injected'")) fixture { f ->
            f.sql("CREATE TRIGGER fail_write BEFORE INSERT ON $table BEGIN SELECT RAISE($mode); END")
            refused(f.admit())
            assertEmpty(f)
        }
    }

    @Test fun alteredDependencyOutcomeAndProvenanceWritesRollBack() = runBlocking {
        val mutations = listOf("descriptor_reconciliation_provenance" to "planDigest='changed'",
            "descriptor_reconciliation_provenance" to "provenanceRevision=1.5",
            "reconciliation_outcome" to "evidenceVersion=1.5", "reconciliation_observed_scope" to "relationshipCount=99",
            "reconciliation_observed_root" to "receiptRevision=99", "reconciliation_observed_descriptor" to "relationshipFingerprint='changed'",
            "reconciliation_observed_proof" to "proofRevision=99")
        for ((table, change) in mutations) fixture { f ->
            f.sql("CREATE TRIGGER alter_write AFTER INSERT ON $table BEGIN UPDATE $table SET $change; END")
            refused(f.admit()); assertEmpty(f)
        }
    }

    @Test fun zeroExpectedProofRowsDoesNotPermitAnExtraSelfProof() = runBlocking {
        fixture(peers = false) { f ->
            f.sql("CREATE TRIGGER extra_proof AFTER INSERT ON reconciliation_observed_root BEGIN INSERT INTO reconciliation_observed_proof VALUES (NEW.candidateGameId,NEW.rootId,NEW.rootId,'Equal','ProviderValidated',1,1,1); END")
            refused(f.admit()); assertEmpty(f)
        }
    }

    @Test fun postWriteSourceProofStampAndStoreChangesRollBackTheWholeAttempt() = runBlocking {
        val mutations = listOf("UPDATE scan_observation SET sizeBytes=999 WHERE documentId='bin'",
            "UPDATE root_scope_relation SET proofRevision=2", "UPDATE root_scope_relation SET firstTreeDocumentId='changed'",
            "UPDATE scan_descriptor_observation SET evidenceDigest='changed'", "UPDATE scan_admission_meta SET nextSequence=nextSequence+1",
            "UPDATE scan_action SET actionRevision=actionRevision+1", "UPDATE store_meta SET generation='${UUID.randomUUID()}'",
            "UPDATE library_root SET grantUri='content://changed' WHERE rootId='b'")
        for (mutation in mutations) fixture { f ->
            val generation = f.store.snapshot().generation
            f.sql("CREATE TRIGGER alter_source AFTER INSERT ON reconciliation_observed_proof BEGIN $mutation; END")
            refused(f.admit()); assertEmpty(f)
            assertEquals(generation, f.store.snapshot().generation)
            assertEquals(4096L, f.store.assetTransaction { usePrepared("SELECT sizeBytes FROM scan_observation WHERE documentId='bin' LIMIT 1") { check(it.step()); it.getLong(0) } })
        }
    }

    @Test fun staleOrMalformedSourceAndProofCannotPassWriterRevalidation() = runBlocking {
        val mutations = listOf("UPDATE scan_observation SET sizeBytes=4096.5 WHERE documentId='bin'",
            "UPDATE scan_observation SET sizeBytes=999 WHERE documentId='bin'", "UPDATE root_scope_relation SET proofRevision=1.5",
            "UPDATE root_scope_relation SET secondTreeDocumentId='changed'", "UPDATE scan_descriptor_observation SET evidenceDigest='changed'",
            "UPDATE scan_action SET actionRevision=actionRevision+1", "UPDATE scan_admission_meta SET nextSequence=nextSequence+1")
        for (mutation in mutations) fixture { f -> f.sql(mutation); refused(f.admit()); assertEmpty(f) }
    }

    @Test fun copiedCoverageCannotOmitARealPeerOrReplaceOriginalDiscovery() = runBlocking {
        for (mode in listOf("edited", "fresh", "closed")) fixture { f ->
            val modified = f.inputs.map { input -> when (mode) {
                "edited" -> input.copy(scope = input.scope.copy(discovery = input.scope.discovery.copy(entries = input.scope.discovery.entries.take(1)), evidence = input.scope.evidence.take(1)))
                "fresh" -> input.copy(discovery = ActionDocumentDiscovery.forStore(f.store))
                else -> { input.discovery.close(); input }
            } }
            refused(ObservedReconciliationAdmissions.forStore(f.store).admit(f.plan, null, modified, if (mode == "edited") emptyList() else f.proofs))
            assertEmpty(f)
        }
        fixture { first -> fixture { second ->
            val result = ObservedReconciliationAdmissions.forStore(second.store).admit(first.plan, null, first.inputs, first.proofs)
            assertEquals(ObservedReconciliationAdmissionResult.Refused(ObservedReconciliationFailure.StoreChanged), result)
            assertEmpty(first); assertEmpty(second)
        } }
    }

    @Test fun exactRetryRefusesDeletedAlteredOrLegacyDependenciesWithoutRepair() = runBlocking {
        val mutations = listOf("DELETE FROM reconciliation_observed_proof", "UPDATE reconciliation_observed_scope SET proofCount=0",
            "UPDATE reconciliation_observed_descriptor SET relationshipFingerprint='changed'", "UPDATE reconciliation_outcome SET evidenceVersion=1")
        for (mutation in mutations) fixture { f ->
            assertTrue(f.admit() is ObservedReconciliationAdmissionResult.Recorded)
            f.sql(mutation)
            val before = f.counts(contentTables + dependencyTables)
            refused(f.admit())
            assertEquals(before, f.counts(contentTables + dependencyTables))
        }
    }

    @Test fun candidateWithoutOutcomeNeverGetsBackfilled() = runBlocking {
        fixture { f ->
            val candidate = (UnclassifiedLocalGameIdentity.candidate(f.plan, 1) as UnclassifiedLocalGameIdentityResult.Candidate).value
            f.sql("INSERT INTO game_identity VALUES ('${candidate.gameId}','local_unclassified',NULL,1,0)")
            assertEquals(ObservedReconciliationAdmissionResult.Refused(ObservedReconciliationFailure.LifecycleInconsistent), f.admit())
            assertEquals(1L, f.count("game_identity")); assertEquals(0L, f.count("reconciliation_outcome"))
            assertEquals(0L, f.count("descriptor_reconciliation_provenance"))
        }
    }

    @Test fun originalCallerCancellationAtEveryTransactionCutRollsBack() = runBlocking {
        val cuts = listOf("evidence", "provenance", "content_row", "content", "complete") + dependencyTables + "reconciliation_outcome"
        for (cut in cuts) fixture { f ->
            val job = Job()
            val writer = ObservedReconciliationAdmissions.forTesting(f.store, checkpoint = { if (it == cut) job.cancel() })
            var result: ObservedReconciliationAdmissionResult? = null
            try { withContext(job) { result = writer.admit(f.plan, null, f.inputs, f.proofs) } } catch (_: CancellationException) { }
            assertEquals(cut, ObservedReconciliationAdmissionResult.Refused(ObservedReconciliationFailure.Cancelled), result)
            assertEmpty(f); job.cancel()
        }
    }

    @Test fun deniedGrowthAndExpiredAllowancePreserveEvidenceWhileExactRetryNeedsNoGrowth() = runBlocking {
        fixture { f ->
            val denied = ObservedReconciliationAdmissions.forTesting(f.store, ReconciliationGrowthBudget({ false }))
            assertEquals(ObservedReconciliationAdmissionResult.Refused(ObservedReconciliationFailure.CapacityRefused), denied.admit(f.plan, null, f.inputs, f.proofs))
            assertEmpty(f)
            val first = (f.admit() as ObservedReconciliationAdmissionResult.Recorded).value
            assertEquals(ObservedReconciliationAdmissionResult.AlreadyRecorded(first), denied.admit(f.plan, null, f.inputs, f.proofs))
        }
        fixture { f ->
            var now = 1L
            val writer = ObservedReconciliationAdmissions.forTesting(f.store, ReconciliationGrowthBudget({ true }, { now }),
                checkpoint = { if (it == "complete") now += 30_000_000_001L })
            assertEquals(ObservedReconciliationAdmissionResult.Refused(ObservedReconciliationFailure.CapacityRefused), writer.admit(f.plan, null, f.inputs, f.proofs))
            assertEmpty(f)
        }
    }

    @Test fun changedEntryProvenanceRequiresCasAndNeverWraps() = runBlocking {
        for (revision in listOf(1L, Long.MAX_VALUE)) fixture { f ->
            val receipt = f.plan.receipt
            f.sql("INSERT INTO descriptor_reconciliation_provenance VALUES ('a','playlist','${receipt.generationId}',1,1,'old',$revision)")
            assertEquals(ObservedReconciliationAdmissionResult.Refused(ObservedReconciliationFailure.ProvenanceChanged), f.admit())
            val result = ObservedReconciliationAdmissions.forStore(f.store).admit(f.plan, revision, f.inputs, f.proofs)
            if (revision == Long.MAX_VALUE) {
                assertEquals(ObservedReconciliationAdmissionResult.Refused(ObservedReconciliationFailure.ProvenanceChanged), result)
                assertEquals(0L, f.count("game_identity"))
            } else assertEquals(2L, (result as ObservedReconciliationAdmissionResult.Recorded).value.provenanceRevision)
        }
    }

    @Test fun currentReaderRejectsEveryChangedDependencySourceAndContentWithoutRepair() = runBlocking {
        val changes = listOf(
            "UPDATE scan_action SET actionRevision=actionRevision+1", "UPDATE scan_action SET afterRootId='different'",
            "UPDATE scan_action SET phase='partial'", "UPDATE scan_admission_meta SET nextSequence=nextSequence+1",
            "INSERT INTO scan_admission_meta VALUES (2,999)", "UPDATE library_root SET availability='unavailable' WHERE rootId='b'",
            "UPDATE scan_publication_receipt SET receiptRevision=2 WHERE rootId='b'",
            "UPDATE scan_admission_checkpoint SET terminalReason='cancelled' WHERE rootId='b'",
            "UPDATE scan_descriptor_observation SET evidenceDigest='changed'", "UPDATE scan_descriptor_observation SET grammar='Gdi'",
            "UPDATE scan_observation SET sizeBytes=999 WHERE documentId='bin' AND generationId=(SELECT generationId FROM scan_publication_receipt WHERE rootId='b')",
            "UPDATE scan_observation SET sizeBytes=4096.5 WHERE documentId='bin'", "UPDATE root_scope_relation SET proofRevision=2",
            "UPDATE root_scope_relation SET firstTreeDocumentId='changed'", "UPDATE root_scope_relation SET relation='Unknown'",
            "DELETE FROM reconciliation_observed_proof", "DELETE FROM reconciliation_observed_descriptor WHERE rootId='b'",
            "UPDATE reconciliation_observed_descriptor SET relationshipFingerprint='changed'", "UPDATE reconciliation_observed_root SET treeDocumentId='changed'",
            "UPDATE content_track SET indexFrames=150", "UPDATE content_track SET indexFrames=0.5",
            "UPDATE content_member SET relativeLocator='other.bin' WHERE role='primary_member'",
            "UPDATE content_member SET role='member' WHERE role='primary_member'", "UPDATE content_member SET evidenceHash='changed' WHERE role='descriptor'",
            "UPDATE content_set SET relationshipVersion=99", "UPDATE game_identity SET linkRevision=2",
            "UPDATE reconciliation_outcome SET evidenceVersion=1", "UPDATE reconciliation_outcome SET evidenceVersion=2.5",
            "UPDATE reconciliation_outcome SET evidenceVersion=99", "UPDATE reconciliation_outcome SET assemblyFingerprint='changed'",
            "UPDATE descriptor_reconciliation_provenance SET provenanceRevision=1.5"
        )
        for (change in changes) fixture { f ->
            val outcome = (f.admit() as ObservedReconciliationAdmissionResult.Recorded).value
            val reader = CurrentReconciliationOutcomes(f.store, f.store.snapshot().generation)
            assertTrue(reader.read(outcome.candidateGameId) is CurrentReconciliationOutcomeResult.Ready)
            f.sql(change)
            val before = f.counts(contentTables + dependencyTables)
            val result = reader.read(outcome.candidateGameId)
            assertTrue("$change: $result", result !is CurrentReconciliationOutcomeResult.Ready)
            assertEquals(before, f.counts(contentTables + dependencyTables))
        }
    }

    @Test fun currentReaderRefusesMalformedCountsOversizedFieldsAndExtraDependencies() = runBlocking {
        val changes = listOf("UPDATE reconciliation_observed_scope SET relationshipCount=129",
            "UPDATE reconciliation_observed_scope SET rootCount=0", "UPDATE reconciliation_observed_scope SET descriptorCount=2177",
            "UPDATE reconciliation_observed_scope SET proofCount=0", "UPDATE reconciliation_observed_scope SET rootCount=2.5",
            "UPDATE reconciliation_observed_scope SET actionRevision='3suffix'",
            "UPDATE reconciliation_observed_root SET treeDocumentId='" + "x".repeat(4097) + "'",
            "UPDATE reconciliation_observed_descriptor SET grammar='Unknown'",
            "INSERT INTO reconciliation_observed_descriptor SELECT candidateGameId,rootId,'extra',observationDigest,grammar,descriptorEvidenceHash,relationshipFingerprint FROM reconciliation_observed_descriptor WHERE rootId='a' AND documentId='cue'",
            "INSERT INTO content_track SELECT setId,999,memberOrdinal,trackNumber,mode,indexFrames,evidenceHash FROM content_track LIMIT 1")
        for (change in changes) fixture { f ->
            val outcome = (f.admit() as ObservedReconciliationAdmissionResult.Recorded).value
            f.sql(change)
            assertEquals(change.take(100), CurrentReconciliationOutcomeResult.EvidenceIneligible,
                CurrentReconciliationOutcomes(f.store, f.store.snapshot().generation).read(outcome.candidateGameId))
            assertEquals(1L, f.count("reconciliation_outcome"))
        }
    }

    @Test fun currentReaderSupportsSingletonAndReopenAndHonorsOriginalCancellation() = runBlocking {
        fixture { f ->
            val plan = f.plan.copy(relationships = listOf(f.plan.relationships.first()), entryDescriptorDocumentId = null)
            val outcome = (ObservedReconciliationAdmissions.forStore(f.store).admit(plan, null, f.inputs.take(1), f.proofs)
                as ObservedReconciliationAdmissionResult.Recorded).value
            assertTrue(CurrentReconciliationOutcomes(f.store, f.store.snapshot().generation).read(outcome.candidateGameId) is CurrentReconciliationOutcomeResult.Ready)
            f.store.close()
            val reopened = DurableStore.open(context, f.name)
            try {
                val reader = CurrentReconciliationOutcomes(reopened, reopened.snapshot().generation)
                assertTrue(reader.read(outcome.candidateGameId) is CurrentReconciliationOutcomeResult.Ready)
                val job = Job(); job.cancel()
                var cancelled = false
                try { reopened.assetTransaction { meta -> reader.readInTransaction(this, meta, outcome.candidateGameId, job) } }
                catch (_: CancellationException) { cancelled = true }
                assertTrue(cancelled)
            } finally { reopened.close() }
        }
    }

    @Test fun classificationConsumersUseCompleteObservedCurrentnessOnSameWriter() = runBlocking {
        fixture { f ->
            val outcome = (f.admit() as ObservedReconciliationAdmissionResult.Recorded).value
            val proposal = ClassificationProposal(UUID.randomUUID(), outcome.candidateGameId, 1, outcome.assemblyFingerprint,
                ClassificationEvidenceSource.ValidatedReader, "reader-v1", "c".repeat(64), null, ClassificationMappingScope.None,
                null, ClassificationProposalOutcome.Resolved, "nes", listOf("nes"))
            val conflict = ClassificationConflict(UUID.randomUUID(), outcome.candidateGameId, 1, outcome.assemblyFingerprint,
                ClassificationConflictReason.ValidatedValidated, null, null, null, ConflictEvidenceSource.ValidatedReader,
                "a", "4".repeat(64), listOf("nes"), ConflictEvidenceSource.ValidatedReader, "b", "5".repeat(64), listOf("snes"))
            assertEquals(ClassificationProposalResult.Recorded(proposal), f.store.classificationProposals().record(proposal))
            assertEquals(ClassificationConflictResult.Recorded(conflict), f.store.classificationConflicts().record(conflict))
            assertEquals(CurrentClassificationConflictResult.Current(conflict), f.store.classificationConflicts().current(conflict.conflictId))
            f.sql("UPDATE root_scope_relation SET proofRevision=2")
            assertEquals(ClassificationProposalResult.EvidenceIneligible, f.store.classificationProposals().record(proposal.copy(proposalId = UUID.randomUUID())))
            assertEquals(ClassificationConflictResult.EvidenceIneligible, f.store.classificationConflicts().record(conflict.copy(conflictId = UUID.randomUUID())))
            assertEquals(CurrentClassificationConflictResult.EvidenceIneligible, f.store.classificationConflicts().current(conflict.conflictId))
            assertEquals(1L, f.count("classification_proposal")); assertEquals(1L, f.count("classification_conflict"))
        }
    }

    @Test fun classificationWritesRollBackIfTheirTriggerInvalidatesObservedProof() = runBlocking {
        for (conflicts in listOf(false, true)) fixture { f ->
            val outcome = (f.admit() as ObservedReconciliationAdmissionResult.Recorded).value
            val table = if (conflicts) "classification_conflict" else "classification_proposal"
            f.sql("CREATE TRIGGER invalidate AFTER INSERT ON $table BEGIN UPDATE root_scope_relation SET proofRevision=2; END")
            if (conflicts) {
                val value = ClassificationConflict(UUID.randomUUID(), outcome.candidateGameId, 1, outcome.assemblyFingerprint,
                    ClassificationConflictReason.ValidatedValidated, null, null, null, ConflictEvidenceSource.ValidatedReader,
                    "a", "4".repeat(64), listOf("nes"), ConflictEvidenceSource.ValidatedReader, "b", "5".repeat(64), listOf("snes"))
                assertEquals(ClassificationConflictResult.ConstraintRefused, f.store.classificationConflicts().record(value))
            } else {
                val value = ClassificationProposal(UUID.randomUUID(), outcome.candidateGameId, 1, outcome.assemblyFingerprint,
                    ClassificationEvidenceSource.ValidatedReader, "reader-v1", "c".repeat(64), null, ClassificationMappingScope.None,
                    null, ClassificationProposalOutcome.Resolved, "nes", listOf("nes"))
                assertEquals(ClassificationProposalResult.ConstraintRefused, f.store.classificationProposals().record(value))
            }
            assertEquals(0L, f.count(table))
            assertTrue(CurrentReconciliationOutcomes(f.store, f.store.snapshot().generation).read(outcome.candidateGameId) is CurrentReconciliationOutcomeResult.Ready)
        }
    }

    @Test fun observedBatchCommitsNestedEntryAndOldRetryNeverRewindsLaterCursor() = runBlocking {
        fixture(entryFirst = true) { f ->
            val (progress, token) = batchStart(f)
            val owner = ObservedDescriptorBatchAdmissions.forStore(f.store)
            val saved = (owner.admit(token, f.plan, null, f.inputs, f.proofs) as ObservedDescriptorBatchResult.Progress).value as DescriptorBatchResult.Recorded
            assertEquals(f.plan.entryDescriptorDocumentId, saved.batch.afterDocumentId)
            assertEquals(1L, f.count("descriptor_batch_item"))
            assertEquals(listOf(1L, 2L, 4L, 1L), f.counts(dependencyTables))
            val item = saved.item as DescriptorBatchItem.Admitted
            assertTrue(CurrentReconciliationOutcomes(f.store, f.store.snapshot().generation).read(item.candidateGameId) is CurrentReconciliationOutcomeResult.Ready)
            val next = (progress.next(saved.batch) as DescriptorBatchResult.Next).token
            val later = progress.unresolved(next, DescriptorUnresolvedReason.OwnershipUnresolved) as DescriptorBatchResult.Recorded
            assertEquals(ObservedDescriptorBatchResult.Progress(DescriptorBatchResult.AlreadyRecorded(later.batch, item)),
                owner.admit(token, f.plan, null, f.inputs, f.proofs))
            assertEquals(2L, f.count("descriptor_batch_item")); assertEquals(1L, f.count("game_identity"))
        }
    }

    @Test fun observedStandalonePairNeedsGrowthOnlyForMissingBatchAcknowledgment() = runBlocking {
        fixture(entryFirst = true) { f ->
            val (_, token) = batchStart(f)
            val outcome = (f.admit() as ObservedReconciliationAdmissionResult.Recorded).value
            var allowed = false; var captures = 0; var peak = 0L
            val owner = ObservedDescriptorBatchAdmissions.forTesting(f.store, ReconciliationGrowthBudget({ captures++; peak = it; allowed }))
            assertEquals(ObservedDescriptorBatchResult.Progress(DescriptorBatchResult.CapacityRefused), owner.admit(token, f.plan, null, f.inputs, f.proofs))
            assertEquals(1, captures); assertEquals(0L, f.count("descriptor_batch_item"))
            val candidate = UnclassifiedLocalGameCandidate(outcome.candidateGameId, outcome.planDigest)
            val layout = UnclassifiedContentLayout.layout(candidate, f.plan, outcome.provenanceRevision) as UnclassifiedContentLayoutResult.Layout
            val assembly = (ObservedEvidenceAssemblies.assemble(f.plan, f.inputs.map { it.scope }, f.proofs) as ObservedEvidenceAssemblyResult.Accepted).value
            assertEquals(ReconciliationGrowthBudget.estimate(layout, ObservedReconciliationRows.additionalPeak(assembly) + 1_048_576), peak)
            allowed = true
            val saved = (owner.admit(token, f.plan, null, f.inputs, f.proofs) as ObservedDescriptorBatchResult.Progress).value as DescriptorBatchResult.Recorded
            allowed = false
            assertEquals(ObservedDescriptorBatchResult.Progress(DescriptorBatchResult.AlreadyRecorded(saved.batch, saved.item)), owner.admit(token, f.plan, null, f.inputs, f.proofs))
            assertEquals(3, captures); assertEquals(1L, f.count("game_identity")); assertEquals(1L, f.count("descriptor_batch_item"))
        }
    }

    @Test fun observedBatchItemAndCursorFaultsRollBackEveryNewRow() = runBlocking {
        val faults = listOf("CREATE TRIGGER fail_batch BEFORE INSERT ON descriptor_batch_item BEGIN SELECT RAISE(IGNORE); END",
            "CREATE TRIGGER fail_batch BEFORE INSERT ON descriptor_batch_item BEGIN SELECT RAISE(ABORT,'injected'); END",
            "CREATE TRIGGER fail_batch BEFORE UPDATE ON descriptor_batch_root BEGIN SELECT RAISE(IGNORE); END",
            "CREATE TRIGGER fail_batch BEFORE UPDATE ON descriptor_batch_root BEGIN SELECT RAISE(ABORT,'injected'); END",
            "CREATE TRIGGER fail_batch AFTER INSERT ON descriptor_batch_item BEGIN UPDATE descriptor_batch_item SET observationDigest='${"a".repeat(64)}'; END",
            "CREATE TRIGGER fail_batch AFTER UPDATE ON descriptor_batch_root BEGIN UPDATE descriptor_batch_root SET batchRevision=99; END",
            "CREATE TRIGGER fail_batch AFTER INSERT ON descriptor_batch_item BEGIN UPDATE reconciliation_observed_descriptor SET relationshipFingerprint='changed'; END",
            "CREATE TRIGGER fail_batch AFTER UPDATE ON descriptor_batch_root BEGIN UPDATE root_scope_relation SET proofRevision=2; END")
        for (sql in faults) fixture(entryFirst = true) { f ->
            val (progress, token) = batchStart(f)
            f.sql(sql)
            batchRefused(ObservedDescriptorBatchAdmissions.forStore(f.store).admit(token, f.plan, null, f.inputs, f.proofs))
            assertEmpty(f); assertEquals(0L, f.count("descriptor_batch_item"))
            assertEquals(DescriptorBatchResult.Found(token.batch), progress.read(f.action.actionId, "a"))
        }
    }

    @Test fun observedBatchCompletionFailurePreservesExistingStandalonePair() = runBlocking {
        fixture(entryFirst = true) { f ->
            val (progress, token) = batchStart(f)
            val outcome = (f.admit() as ObservedReconciliationAdmissionResult.Recorded).value
            f.sql("CREATE TRIGGER fail_batch AFTER INSERT ON descriptor_batch_item BEGIN UPDATE reconciliation_outcome SET evidenceVersion=1.5; END")
            batchRefused(ObservedDescriptorBatchAdmissions.forStore(f.store).admit(token, f.plan, null, f.inputs, f.proofs))
            assertEquals(0L, f.count("descriptor_batch_item")); assertEquals(1L, f.count("game_identity"))
            assertEquals(DescriptorBatchResult.Found(token.batch), progress.read(f.action.actionId, "a"))
            assertEquals(CurrentReconciliationOutcomeResult.Ready(CurrentReconciliationOutcome(outcome)),
                CurrentReconciliationOutcomes(f.store, f.store.snapshot().generation).read(outcome.candidateGameId))
        }
    }

    @Test fun observedBatchRejectsWrongEntryScopeOrJournalAndNeverPromotesUnresolved() = runBlocking {
        fixture(entryFirst = true) { f ->
            val (progress, token) = batchStart(f)
            val owner = ObservedDescriptorBatchAdmissions.forStore(f.store)
            val invalid = listOf(token.copy(documentId = "cue"), token.copy(observationDigest = "a".repeat(64)),
                token.copy(batch = token.batch.copy(receipt = token.batch.receipt.copy(receiptRevision = 99))),
                token.copy(batch = token.batch.copy(action = token.batch.action.copy(phase = "partial"))))
            for (changed in invalid) {
                batchRefused(owner.admit(changed, f.plan, null, f.inputs, f.proofs))
                assertEmpty(f); assertEquals(0L, f.count("descriptor_batch_item"))
            }
            val unresolved = progress.unresolved(token, DescriptorUnresolvedReason.OwnershipUnresolved) as DescriptorBatchResult.Recorded
            assertEquals(ObservedDescriptorBatchResult.Progress(DescriptorBatchResult.Conflict), owner.admit(token, f.plan, null, f.inputs, f.proofs))
            assertEmpty(f); assertEquals(1L, f.count("descriptor_batch_item"))
            assertEquals(DescriptorBatchResult.Found(unresolved.batch), progress.read(f.action.actionId, "a"))
        }
    }

    @Test fun observedBatchOriginalCancellationAndLateExpiryRollBackItemAndCursor() = runBlocking {
        for (cut in listOf("outcome", "item", "cursor", "complete")) fixture(entryFirst = true) { f ->
            val (progress, token) = batchStart(f); val job = Job()
            val owner = ObservedDescriptorBatchAdmissions.forTesting(f.store, checkpoint = { if (it == cut) job.cancel() })
            var result: ObservedDescriptorBatchResult? = null
            try { withContext(job) { result = owner.admit(token, f.plan, null, f.inputs, f.proofs) } } catch (_: CancellationException) { }
            assertEquals(cut, ObservedDescriptorBatchResult.Progress(DescriptorBatchResult.Cancelled), result)
            assertEmpty(f); assertEquals(0L, f.count("descriptor_batch_item"))
            assertEquals(DescriptorBatchResult.Found(token.batch), progress.read(f.action.actionId, "a")); job.cancel()
        }
        for (existing in listOf(false, true)) fixture(entryFirst = true) { f ->
            val (progress, token) = batchStart(f)
            if (existing) assertTrue(f.admit() is ObservedReconciliationAdmissionResult.Recorded)
            var now = 1L
            val owner = ObservedDescriptorBatchAdmissions.forTesting(f.store, ReconciliationGrowthBudget({ true }, { now }),
                checkpoint = { if (it == "cursor") now += 30_000_000_001 })
            assertEquals(ObservedDescriptorBatchResult.Progress(DescriptorBatchResult.CapacityRefused), owner.admit(token, f.plan, null, f.inputs, f.proofs))
            assertEquals(if (existing) 1L else 0L, f.count("game_identity")); assertEquals(0L, f.count("descriptor_batch_item"))
            assertEquals(DescriptorBatchResult.Found(token.batch), progress.read(f.action.actionId, "a"))
        }
    }

    private suspend fun batchStart(f: Fixture): Pair<DescriptorBatchProgress, DescriptorBatchToken> {
        val progress = DescriptorBatchProgress.forStore(f.store)
        val batch = (progress.start(f.action, f.plan.receipt) as DescriptorBatchResult.Found).batch
        val token = (progress.next(batch) as DescriptorBatchResult.Next).token
        assertEquals(f.plan.entryDescriptorDocumentId, token.documentId)
        return progress to token
    }
    private fun batchRefused(result: ObservedDescriptorBatchResult) {
        assertTrue(result.toString(), result is ObservedDescriptorBatchResult.AdmissionRefused ||
            result is ObservedDescriptorBatchResult.Progress && result.value !is DescriptorBatchResult.Recorded && result.value !is DescriptorBatchResult.AlreadyRecorded)
    }

    private data class Fixture(val store: DurableStore, val name: String, val action: ScanActionSnapshot,
        val sides: List<List<ObservedRelationshipEvidence>>, val plan: DescriptorRelationshipPlan,
        val inputs: List<ObservedAdmissionInput>, val proofs: List<RootScopeCurrentProof>) {
        suspend fun admit() = ObservedReconciliationAdmissions.forStore(store).admit(plan, null, inputs, proofs)
        suspend fun sql(sql: String) { store.assetTransaction { execSQL(sql) } }
        suspend fun count(table: String): Long = store.assetTransaction { usePrepared("SELECT COUNT(*) FROM $table") { check(it.step()); it.getLong(0) } }
        suspend fun counts(tables: List<String>) = tables.map { count(it) }
    }
    private fun refused(result: ObservedReconciliationAdmissionResult) { assertTrue(result.toString(), result is ObservedReconciliationAdmissionResult.Refused) }
    private suspend fun assertEmpty(f: Fixture) { assertEquals(List(contentTables.size + dependencyTables.size) { 0L }, f.counts(contentTables + dependencyTables)) }

    private suspend fun fixture(peers: Boolean = true, entryFirst: Boolean = false, test: suspend (Fixture) -> Unit) {
        val name = "persistence-test-observed-admission-${UUID.randomUUID()}.db"
        val store = DurableStore.open(context, name)
        try {
            val sides = (if (peers) listOf("a", "b") else listOf("a")).map { root -> evidence(ScanPublicationReceipt(root, UUID.randomUUID(), 1, 1), if (entryFirst) "0-playlist" else "playlist") }
            store.assetTransaction {
                for ((index, side) in sides.withIndex()) {
                    val receipt = side.first().receipt; val root = receipt.rootId; val generation = receipt.generationId
                    execSQL("INSERT INTO library_root VALUES ('$root',NULL,'content://fixture/tree/$root','available',1,'0','fixture','$root')")
                    execSQL("INSERT INTO scan_generation(generationId,rootId,rootAvailabilityRevision,state,attempt,cleanupRevision,rootGrantUri,rootAndroidProfile,rootProviderAuthority,rootTreeDocumentId) VALUES ('$generation','$root',1,'complete_staged',1,0,'content://fixture/tree/$root','0','fixture','$root')")
                    execSQL("INSERT INTO scan_publication_receipt VALUES ('$root','$generation',1,1)")
                    execSQL("INSERT INTO scan_admission_checkpoint(rootId,generationId,sequence,checkpointRevision,attemptsStarted,retryDelayMillis,phase,terminalReason) VALUES ('$root','$generation',${index + 1},1,1,0,'terminal','completed_frontier')")
                    execSQL("INSERT INTO scan_descriptor_observation_state VALUES ('$generation','available')")
                    for (row in side.flatMap { it.observations }.distinctBy { it.documentId }) {
                        execSQL("INSERT INTO scan_observation(generationId,documentId,parentDocumentId,mimeType,displayName,sizeBytes,lastModifiedMillis,flags) VALUES ('$generation','${row.documentId}','folder','application/octet-stream','${row.displayName}',${row.sizeBytes},${row.lastModifiedMillis},0)")
                        val grammar = DescriptorEligibility.grammarForDisplayName(row.displayName!!) ?: continue
                        val digest = descriptorObservationEvidenceDigest(row.documentId, row.parentDocumentId, row.mimeType, row.displayName, row.sizeBytes, row.lastModifiedMillis, row.flags)
                        execSQL("INSERT INTO scan_descriptor_observation VALUES ('$generation','${row.documentId}','$digest','${grammar.name}')")
                    }
                }
                execSQL("INSERT OR REPLACE INTO scan_admission_meta VALUES (1,${sides.size + 1})")
            }
            val membership = ScanActionMembership.forStore(store)
            var action = (membership.begin(UUID.randomUUID()) as ScanActionMembershipResult.Found).action
            while (action.phase == "collecting") action = (membership.captureNext(action.actionId, action.revision) as ScanActionMembershipResult.Found).action
            store.assetTransaction {
                for (side in sides) { val receipt = side.first().receipt
                    execSQL("UPDATE scan_action_root SET phase='completed',requestedGenerationId='${receipt.generationId}',receiptRevision=1 WHERE actionId='${action.actionId}' AND rootId='${receipt.rootId}'")
                }
            }
            action = (ScanActionProgress.forStore(store).barrier(action.actionId, action.revision) as ScanActionProgressResult.Barrier).action
            val proofs = if (!peers) emptyList() else {
                val relation = RootScopeRelations(store, store.snapshot().generation).record("a", "b", RootScopeRelation.Equal, RootScopeProofKind.ProviderValidated, null)
                assertTrue(relation is RootScopeRelationResult.Recorded)
                listOf(store.assetTransaction { RootScopeRelationTransactions.currentProof(this, "a", "b")!! })
            }
            val plan = DescriptorRelationshipPlan(sides.first().first().receipt, sides.first().map { it.relationship }, sides.first().last().relationship.descriptorDocumentId)
            test(Fixture(store, name, action, sides, plan, inputs(store, action, sides), proofs))
        } finally { store.close(); deleteTestDatabase(context, name) }
    }

    private suspend fun inputs(store: DurableStore, action: ScanActionSnapshot, sides: List<List<ObservedRelationshipEvidence>>): List<ObservedAdmissionInput> =
        sides.first().indices.map { index ->
            val owner = ActionDocumentDiscovery.forStore(store)
            val discovery = (owner.begin(action, sides.first()[index].receipt, sides.first()[index].relationship.descriptorDocumentId) as ActionDocumentDiscoveryResult.Found).value
            ObservedAdmissionInput(owner, ObservedDescriptorScope(discovery, sides.map { it[index] }))
        }

    private fun evidence(receipt: ScanPublicationReceipt, entryId: String = "playlist"): List<ObservedRelationshipEvidence> {
        val cueBytes = "FILE \"game.bin\" BINARY\nTRACK 01 AUDIO\nINDEX 01 00:00:00\n".toByteArray()
        val playlistBytes = "game.cue\n".toByteArray()
        val cue = ScanObservationRow(receipt.generationId.toString(), "cue", "folder", "application/octet-stream", "game.cue", cueBytes.size.toLong(), 7, 0)
        val bin = cue.copy(documentId = "bin", displayName = "game.bin", sizeBytes = 4096, lastModifiedMillis = 9)
        val playlist = cue.copy(documentId = entryId, displayName = "game.m3u", sizeBytes = playlistBytes.size.toLong())
        val root = RootScopeObservation(receipt.rootId, 1, RootScopeDescriptor("0", "fixture", receipt.rootId))
        return listOf(cueBytes to listOf(cue, bin), playlistBytes to listOf(playlist, cue)).map { (bytes, rows) ->
            val declaration = (DescriptorRelationshipReader.read(DescriptorReadRequest(receipt, rows.first().documentId, bytes, rows)) as DescriptorRelationshipReadResult.Parsed).declaration
            val plan = (DescriptorRelationshipPlanner(receipt, rows).plan(listOf(declaration)) as DescriptorRelationshipPlanResult.Planned).plan
            ObservedRelationshipEvidence(receipt, root, plan.relationships.single(), rows)
        }
    }

    companion object {
        private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
        private val dependencyTables = listOf("reconciliation_observed_scope", "reconciliation_observed_root", "reconciliation_observed_descriptor", "reconciliation_observed_proof")
        private val contentTables = listOf("game_identity", "content_set", "content_member", "content_track", "descriptor_reconciliation_provenance", "reconciliation_outcome")
    }
}
