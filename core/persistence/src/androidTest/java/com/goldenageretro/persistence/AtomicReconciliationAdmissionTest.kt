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
import android.database.sqlite.SQLiteDatabase
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AtomicReconciliationAdmissionTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var name: String
    private lateinit var store: DurableStore
    private val generation = UUID.fromString("00000000-0000-0000-0000-000000000199")
    private val receipt = ScanPublicationReceipt("root", generation, 1, 1)

    @Before fun setup() = runBlocking {
        name = "persistence-test-atomic-reconciliation-${UUID.randomUUID()}.db"; store = DurableStore.open(context, name)
        store.assetTransaction {
            execSQL("INSERT INTO library_root(rootId, desiredPlatformId, grantUri, availability, availabilityRevision, androidProfile, providerAuthority, treeDocumentId) VALUES ('root', NULL, 'content://fixture/tree/root', 'available', 1, 'personal', 'fixture', 'root')")
            execSQL("INSERT INTO scan_generation(generationId, rootId, rootAvailabilityRevision, state, attempt, cleanupRevision, cleanupCursor) VALUES ('$generation', 'root', 1, 'complete_staged', 1, 0, NULL)")
            execSQL("INSERT INTO scan_publication_receipt VALUES ('root', '$generation', 1, 1)")
            execSQL("INSERT INTO scan_admission_checkpoint(rootId, generationId, sequence, checkpointRevision, attemptsStarted, retryDelayMillis, phase, terminalReason) VALUES ('root', '$generation', 1, 1, 1, 0, 'terminal', 'completed_frontier')")
        }
    }

    @After fun cleanup() = runBlocking { store.close(); deleteTestDatabase(context, name) }

    @Test fun freshPairAndExactRetryRetainOneCandidateAndOneOutcome() = runBlocking {
        val fixture = fixture(); val atomic = atomic()
        val first = atomic.admit(fixture.plan, fixture.provenance, fixture.candidate, fixture.layout, fixture.assembly)
        assertTrue(first is AtomicReconciliationAdmissionResult.Recorded)
        val retry = atomic.admit(fixture.plan, fixture.provenance, fixture.candidate, fixture.layout, fixture.assembly)
        assertEquals(AtomicReconciliationAdmissionResult.AlreadyRecorded((first as AtomicReconciliationAdmissionResult.Recorded).value), retry)
        assertCounts(fixture.candidate.gameId, 1, 1)
    }

    @Test fun insufficientSpaceRefusesBeforeCandidateMutationAndPreservesExistingOutcomes() = runBlocking {
        val fixture = fixture()
        store.assetTransaction {
            repeat(1024) { index ->
                val id = UUID(0, (9000 + index).toLong())
                execSQL("INSERT INTO game_identity VALUES ('$id', 'local_unclassified', NULL, 1, 0)")
                execSQL("INSERT INTO reconciliation_outcome(candidateGameId,rootId,generationId,rootAvailabilityRevision,receiptRevision,provenanceRevision,planDigest,assemblyFingerprint,outcomeKind,outcomeRevision) VALUES ('$id', 'root', '$generation', 1, 1, 1, 'plan-a', '${"0".repeat(64)}', 'Recorded', 1)")
            }
        }
        assertEquals(AtomicReconciliationAdmissionResult.CapacityRefused,
            atomic(ReconciliationGrowthBudget({ false })).admit(fixture.plan, fixture.provenance, fixture.candidate, fixture.layout, fixture.assembly))
        assertCounts(fixture.candidate.gameId, 0, 0)
    }

    @Test fun staleReceiptLeavesNeitherRecord() = runBlocking {
        val fixture = fixture()
        store.assetTransaction { execSQL("UPDATE library_root SET availabilityRevision=2 WHERE rootId='root'") }
        assertEquals(AtomicReconciliationAdmissionResult.EvidenceIneligible,
            atomic().admit(fixture.plan, fixture.provenance, fixture.candidate, fixture.layout, fixture.assembly))
        assertCounts(fixture.candidate.gameId, 0, 0)
    }

    @Test fun outcomeInsertFailureRollsBackTheCandidateInsertedEarlierInTheTransaction() = runBlocking {
        val fixture = fixture()
        store.assetTransaction { execSQL("CREATE TRIGGER reject_outcome_insert BEFORE INSERT ON reconciliation_outcome BEGIN SELECT RAISE(ABORT, 'fixture'); END") }
        assertEquals(AtomicReconciliationAdmissionResult.ConstraintRefused,
            atomic().admit(fixture.plan, fixture.provenance, fixture.candidate, fixture.layout, fixture.assembly))
        assertCounts(fixture.candidate.gameId, 0, 0)
    }

    @Test fun silentlyIgnoredMemberInsertCannotRecordAnIncompleteCandidate() = runBlocking {
        rejectInsertion("content_member", "IGNORE", tracked = false)
    }

    @Test fun silentlyIgnoredTrackInsertCannotRecordAnIncompleteCandidate() = runBlocking {
        rejectInsertion("content_track", "IGNORE")
    }

    @Test fun everyNewIdentityAndLayoutInsertIsAtomicOnAbortOrIgnore() = runBlocking {
        for (table in listOf("game_identity", "content_set", "content_member", "content_track")) {
            for (fault in listOf("ABORT,'fixture'", "IGNORE")) rejectInsertion(table, fault)
        }
    }

    @Test fun changedIdentityOrLayoutAfterInsertCannotBeAcknowledged() = runBlocking {
        for ((table, mutation) in listOf(
            "content_track" to "UPDATE content_track SET indexFrames=999 WHERE setId=NEW.setId AND ordinal=NEW.ordinal;",
            "game_identity" to "UPDATE game_identity SET tombstoned=1 WHERE gameId=NEW.gameId;",
            "content_set" to "UPDATE content_set SET relationshipVersion=99 WHERE setId=NEW.setId;",
            "content_member" to "UPDATE content_member SET evidenceHash='altered' WHERE setId=NEW.setId AND ordinal=NEW.ordinal;",
            "content_track" to "DELETE FROM content_track WHERE setId=NEW.setId AND ordinal=NEW.ordinal;",
        )) {
            val fixture = fixture("alter-$table", scoped = true, tracked = true)
            store.assetTransaction { execSQL("CREATE TRIGGER alter_candidate AFTER INSERT ON $table BEGIN $mutation END") }
            assertEquals(table, AtomicReconciliationAdmissionResult.ConstraintRefused,
                atomic().admit(fixture.plan, fixture.provenance, fixture.candidate, fixture.layout, fixture.assembly))
            assertNoCandidateRows(fixture)
            store.assetTransaction { execSQL("DROP TRIGGER alter_candidate") }
        }
    }

    @Test fun completeTrackedLayoutAndExactRetryStillCommitOnce() = runBlocking {
        val fixture = fixture(tracked = true); val atomic = atomic()
        val first = atomic.admit(fixture.plan, fixture.provenance, fixture.candidate, fixture.layout, fixture.assembly)
            as AtomicReconciliationAdmissionResult.Recorded
        assertEquals(AtomicReconciliationAdmissionResult.AlreadyRecorded(first.value),
            atomic.admit(fixture.plan, fixture.provenance, fixture.candidate, fixture.layout, fixture.assembly))
        assertCounts(fixture.candidate.gameId, 1, 1)
        store.assetTransaction { usePrepared("SELECT COUNT(*) FROM content_track") { check(it.step()); assertEquals(1L, it.getLong(0)) } }
    }

    @Test fun outcomeCompletionCannotAlterAnAlreadyVerifiedLayout() = runBlocking {
        val fixture = fixture(tracked = true)
        store.assetTransaction { execSQL("CREATE TRIGGER alter_completed AFTER INSERT ON reconciliation_outcome BEGIN UPDATE content_track SET indexFrames=999; END") }
        assertEquals(AtomicReconciliationAdmissionResult.ConstraintRefused,
            atomic().admit(fixture.plan, fixture.provenance, fixture.candidate, fixture.layout, fixture.assembly))
        assertNoCandidateRows(fixture)
    }

    @Test fun alteredOutcomeCannotBeAcknowledgedAsTheIntendedRecord() = runBlocking {
        val fixture = fixture(tracked = true)
        store.assetTransaction { execSQL("CREATE TRIGGER alter_outcome AFTER INSERT ON reconciliation_outcome BEGIN UPDATE reconciliation_outcome SET assemblyFingerprint='changed'; END") }
        assertEquals(AtomicReconciliationAdmissionResult.ConstraintRefused,
            atomic().admit(fixture.plan, fixture.provenance, fixture.candidate, fixture.layout, fixture.assembly))
        assertNoCandidateRows(fixture)
    }

    private suspend fun rejectInsertion(table: String, fault: String, tracked: Boolean = true) {
        val fixture = fixture("skip-$table", scoped = true, tracked = tracked)
        store.assetTransaction { execSQL("CREATE TRIGGER reject_candidate BEFORE INSERT ON $table BEGIN SELECT RAISE($fault); END") }
        assertEquals("$table/$fault", AtomicReconciliationAdmissionResult.ConstraintRefused,
            atomic().admit(fixture.plan, fixture.provenance, fixture.candidate, fixture.layout, fixture.assembly))
        assertNoCandidateRows(fixture)
        store.assetTransaction { execSQL("DROP TRIGGER reject_candidate") }
    }

    private suspend fun assertNoCandidateRows(fixture: Fixture) {
        assertCounts(fixture.candidate.gameId, 0, 0)
        store.assetTransaction {
            for (table in listOf("content_set", "content_member", "content_track"))
                usePrepared("SELECT COUNT(*) FROM $table") { check(it.step()); assertEquals(table, 0L, it.getLong(0)) }
        }
    }

    @Test fun candidateOnlyAndOutcomeOnlyStatesAreFiniteLifecycleInconsistencies() = runBlocking {
        val fixture = fixture()
        store.assetTransaction { execSQL("INSERT INTO game_identity VALUES ('${fixture.candidate.gameId}', 'local_unclassified', NULL, 1, 0)") }
        assertEquals(AtomicReconciliationAdmissionResult.LifecycleInconsistent,
            atomic().admit(fixture.plan, fixture.provenance, fixture.candidate, fixture.layout, fixture.assembly))
        store.assetTransaction { execSQL("INSERT INTO reconciliation_outcome(candidateGameId,rootId,generationId,rootAvailabilityRevision,receiptRevision,provenanceRevision,planDigest,assemblyFingerprint,outcomeKind,outcomeRevision) VALUES ('${fixture.candidate.gameId}', 'root', '$generation', 1, 1, 1, '${fixture.candidate.planDigest}', '${"0".repeat(64)}', 'Recorded', 1)") }
        store.close()
        SQLiteDatabase.openDatabase(DatabaseGenerations.activeFile(context, name).path, null, SQLiteDatabase.OPEN_READWRITE).use { database ->
            database.execSQL("PRAGMA foreign_keys=OFF")
            database.execSQL("DELETE FROM game_identity WHERE gameId='${fixture.candidate.gameId}'")
        }
        store = DurableStore.open(context, name)
        assertEquals(AtomicReconciliationAdmissionResult.LifecycleInconsistent,
            atomic().admit(fixture.plan, fixture.provenance, fixture.candidate, fixture.layout, fixture.assembly))
    }

    @Test fun changedPairConflictsAndPreservesTheFirstOutcome() = runBlocking {
        val fixture = fixture(); val atomic = atomic()
        val first = atomic.admit(fixture.plan, fixture.provenance, fixture.candidate, fixture.layout, fixture.assembly)
            as AtomicReconciliationAdmissionResult.Recorded
        val changed = atomic.admit(fixture.plan, fixture.provenance, fixture.candidate, fixture.layout, fixture.assembly,
            RetainedReconciliationOutcomeKind.Conflict)
        assertEquals(AtomicReconciliationAdmissionResult.Conflict(null), changed)
        assertCounts(fixture.candidate.gameId, 1, 1)
        store.assetTransaction { usePrepared("SELECT outcomeKind FROM reconciliation_outcome WHERE candidateGameId=?") {
            it.bindText(1, fixture.candidate.gameId.toString()); check(it.step()); assertEquals(first.value.kind.name, it.getText(0))
        } }
    }

    @Test fun spaceInspectionRunsOutsideWriterOwnership() = runBlocking {
        val fixture = fixture()
        val budget = ReconciliationGrowthBudget({
            store.assetTransaction { usePrepared("SELECT COUNT(*) FROM reconciliation_outcome") { check(it.step()); assertEquals(0L, it.getLong(0)) } }
            true
        })
        val result = kotlinx.coroutines.withTimeout(5000) {
            atomic(budget).admit(fixture.plan, fixture.provenance, fixture.candidate, fixture.layout, fixture.assembly)
        }
        assertTrue(result is AtomicReconciliationAdmissionResult.Recorded)
    }

    @Test fun exactRetrySurvivesSpaceDenial() = runBlocking {
        val fixture = fixture(); var allowed = true
        val atomic = atomic(ReconciliationGrowthBudget({ allowed }))
        val first = atomic.admit(fixture.plan, fixture.provenance, fixture.candidate, fixture.layout, fixture.assembly)
            as AtomicReconciliationAdmissionResult.Recorded
        allowed = false
        assertEquals(AtomicReconciliationAdmissionResult.AlreadyRecorded(first.value),
            atomic.admit(fixture.plan, fixture.provenance, fixture.candidate, fixture.layout, fixture.assembly))
        assertCounts(fixture.candidate.gameId, 1, 1)
    }

    @Test fun expiryAfterCandidateInsertionRollsBackTheEntirePair() = runBlocking {
        val fixture = fixture(); var reads = 0
        val atomic = atomic(ReconciliationGrowthBudget({ true }, { if (++reads <= 2) 0L else 30_000_000_001L }))
        assertEquals(AtomicReconciliationAdmissionResult.CapacityRefused,
            atomic.admit(fixture.plan, fixture.provenance, fixture.candidate, fixture.layout, fixture.assembly))
        assertCounts(fixture.candidate.gameId, 0, 0)
        store.assetTransaction {
            for (table in listOf("content_set", "content_member", "content_track")) {
                usePrepared("SELECT COUNT(*) FROM $table") { check(it.step()); assertEquals(0L, it.getLong(0)) }
            }
        }
    }

    @Test fun syntheticRetainedOutcomeScaleDoesNotImposeGlobalAdmissionQuota() = runBlocking {
        var inserted = 0
        for (target in listOf(1024, 10_000, 50_000, 100_000)) {
            while (inserted < target) {
                val end = minOf(inserted + 200, target)
                store.assetTransaction {
                    usePrepared("INSERT INTO game_identity VALUES (?, 'local_unclassified', NULL, 1, 0)") { game ->
                        for (index in inserted until end) {
                            game.bindText(1, UUID(0, 1_000_000L + index).toString()); game.step(); game.reset()
                        }
                    }
                    usePrepared("INSERT INTO reconciliation_outcome(candidateGameId,rootId,generationId,rootAvailabilityRevision,receiptRevision,provenanceRevision,planDigest,assemblyFingerprint,outcomeKind,outcomeRevision) VALUES (?, 'root', '$generation', 1, 1, 1, 'synthetic-scale', '${"0".repeat(64)}', 'Recorded', 1)") { outcome ->
                        for (index in inserted until end) {
                            outcome.bindText(1, UUID(0, 1_000_000L + index).toString()); outcome.step(); outcome.reset()
                        }
                    }
                }
                inserted = end
            }
            val fixture = fixture("scale-$target", scoped = true)
            val atomic = atomic()
            val start = android.os.SystemClock.elapsedRealtimeNanos()
            val result = atomic.admit(fixture.plan, fixture.provenance, fixture.candidate, fixture.layout, fixture.assembly)
            val admissionNanos = android.os.SystemClock.elapsedRealtimeNanos() - start
            assertTrue("scale=$target result=$result", result is AtomicReconciliationAdmissionResult.Recorded)
            val retryStart = android.os.SystemClock.elapsedRealtimeNanos()
            assertEquals(AtomicReconciliationAdmissionResult.AlreadyRecorded((result as AtomicReconciliationAdmissionResult.Recorded).value),
                atomic.admit(fixture.plan, fixture.provenance, fixture.candidate, fixture.layout, fixture.assembly))
            val retryNanos = android.os.SystemClock.elapsedRealtimeNanos() - retryStart
            val logicalBytes = store.assetTransaction {
                val pages = usePrepared("PRAGMA page_count") { check(it.step()); it.getLong(0) }
                val size = usePrepared("PRAGMA page_size") { check(it.step()); it.getLong(0) }
                usePrepared("SELECT COUNT(*) FROM reconciliation_outcome WHERE planDigest='synthetic-scale'") {
                    check(it.step()); assertEquals(target.toLong(), it.getLong(0))
                }
                pages * size
            }
            val database = DatabaseGenerations.activeFile(context, name)
            val wal = java.io.File(database.path + "-wal")
            InstrumentationRegistry.getInstrumentation().sendStatus(0, android.os.Bundle().apply {
                putString("stream", "\nSYNTHETIC_OUTCOME_SCALE rows=$target logicalBytes=$logicalBytes mainBytes=${database.length()} walBytes=${wal.length()} admissionNanos=$admissionNanos retryNanos=$retryNanos\n")
            })
        }
    }

    private suspend fun atomic(budget: ReconciliationGrowthBudget? = null) = AtomicReconciliationAdmissions(
        UnclassifiedCandidateAdmissions(store, store.snapshot().generation),
        if (budget == null) store.reconciliationOutcomes() else ReconciliationOutcomes(store, store.snapshot().generation, budget),
    )

    private suspend fun fixture(descriptor: String = "cue", scoped: Boolean = false,
        evidence: String = "cue-hash", expectedRevision: Long? = null, tracked: Boolean = false): Fixture {
        val member = "$descriptor-track"
        val plan = DescriptorRelationshipPlan(receipt, listOf(PlannedDescriptorRelationship(descriptor, evidence, member, listOf(
            PlannedDescriptorMember(0, member, "track.bin", "track-hash"),
        ), if (tracked) listOf(PlannedDescriptorTrack(0, 0, 1, "MODE1/2352", 0, "track-one-hash")) else emptyList())))
        val digest = (UnclassifiedLocalGameIdentity.candidate(plan, 1) as UnclassifiedLocalGameIdentityResult.Candidate).value.planDigest
        val writer = store.reconciliationProvenance()
        val recorded = if (scoped) writer.recordDescriptor(plan, expectedRevision) else writer.record(receipt, digest, expectedRevision)
        val provenance = (recorded as RootReconciliationProvenanceResult.Recorded).value
        val candidate = (UnclassifiedLocalGameIdentity.candidate(plan, provenance.provenanceRevision) as UnclassifiedLocalGameIdentityResult.Candidate).value
        val layout = UnclassifiedContentLayout.layout(candidate, plan, provenance.provenanceRevision) as UnclassifiedContentLayoutResult.Layout
        val set = RelationshipCompetitorSet(receipt, descriptor, RelationshipCompetitorAggregation.fingerprint(plan.relationships.single()), true, emptyList())
        return Fixture(plan, candidate, layout, provenance, MultiRelationshipEvidenceAssembly.assemble(plan, listOf(set)))
    }

    @Test fun independentDescriptorScopesKeepBothOutcomesCurrentAndReplaceOnlyTheirOwnPlan() = runBlocking {
        val a = fixture("a", scoped = true)
        val b = fixture("b", scoped = true)
        val atomic = atomic()
        val first = atomic.admit(a.plan, a.provenance, a.candidate, a.layout, a.assembly) as AtomicReconciliationAdmissionResult.Recorded
        val second = atomic.admit(b.plan, b.provenance, b.candidate, b.layout, b.assembly) as AtomicReconciliationAdmissionResult.Recorded
        assertEquals("a", first.value.provenanceDescriptorDocumentId)
        assertEquals("b", second.value.provenanceDescriptorDocumentId)
        val outcomes = store.currentReconciliationOutcomes()
        assertTrue(outcomes.read(a.candidate.gameId) is CurrentReconciliationOutcomeResult.Ready)
        assertTrue(outcomes.read(b.candidate.gameId) is CurrentReconciliationOutcomeResult.Ready)
        assertEquals(RootReconciliationProvenanceResult.Recorded(a.provenance), store.reconciliationProvenance().recordDescriptor(a.plan, null))
        assertEquals(AtomicReconciliationAdmissionResult.AlreadyRecorded(first.value), atomic.admit(a.plan, a.provenance, a.candidate, a.layout, a.assembly))

        val changedPlan = a.plan.copy(relationships = listOf(a.plan.relationships.single().copy(descriptorEvidenceHash = "changed")))
        assertEquals(RootReconciliationProvenanceResult.Changed(a.provenance), store.reconciliationProvenance().recordDescriptor(changedPlan, null))
        val replacement = fixture("a", scoped = true, evidence = "changed", expectedRevision = 1)
        assertEquals(2L, replacement.provenance.provenanceRevision)
        assertEquals(CurrentReconciliationOutcomeResult.ProvenanceChanged, outcomes.read(a.candidate.gameId))
        assertTrue(outcomes.read(b.candidate.gameId) is CurrentReconciliationOutcomeResult.Ready)
        assertTrue(atomic.admit(replacement.plan, replacement.provenance, replacement.candidate, replacement.layout, replacement.assembly) is AtomicReconciliationAdmissionResult.Recorded)
        assertCounts(a.candidate.gameId, 1, 1)
        assertCounts(b.candidate.gameId, 1, 1)
        store.assetTransaction { execSQL("UPDATE library_root SET availabilityRevision=2") }
        assertEquals(CurrentReconciliationOutcomeResult.EvidenceIneligible, outcomes.read(b.candidate.gameId))
        assertEquals(CurrentReconciliationOutcomeResult.EvidenceIneligible, outcomes.read(replacement.candidate.gameId))
    }

    @Test fun missingOrWrongScopeCannotFallBackToMatchingLegacyProvenance() = runBlocking {
        val value = fixture("a", scoped = true)
        val atomic = atomic()
        assertEquals(AtomicReconciliationAdmissionResult.ProvenanceChanged,
            atomic.admit(value.plan, value.provenance.copy(descriptorDocumentId = "other"), value.candidate, value.layout, value.assembly))
        val first = atomic.admit(value.plan, value.provenance, value.candidate, value.layout, value.assembly)
        assertTrue(first is AtomicReconciliationAdmissionResult.Recorded)
        store.reconciliationProvenance().record(receipt, value.candidate.planDigest, null)
        store.assetTransaction { execSQL("DELETE FROM descriptor_reconciliation_provenance") }
        assertEquals(CurrentReconciliationOutcomeResult.ProvenanceChanged, store.currentReconciliationOutcomes().read(value.candidate.gameId))
        assertEquals(AtomicReconciliationAdmissionResult.ProvenanceChanged,
            atomic.admit(value.plan, value.provenance, value.candidate, value.layout, value.assembly))
        assertCounts(value.candidate.gameId, 1, 1)
    }

    @Test fun classificationConsumersFollowStoredScopeAndPreserveSiblingEligibility() = runBlocking {
        val a = fixture("a", scoped = true); val b = fixture("b", scoped = true); val atomic = atomic()
        val first = (atomic.admit(a.plan, a.provenance, a.candidate, a.layout, a.assembly) as AtomicReconciliationAdmissionResult.Recorded).value
        val second = (atomic.admit(b.plan, b.provenance, b.candidate, b.layout, b.assembly) as AtomicReconciliationAdmissionResult.Recorded).value
        fun proposal(outcome: DurableReconciliationOutcome) = ClassificationProposal(UUID.randomUUID(), outcome.candidateGameId, 1, outcome.assemblyFingerprint,
            ClassificationEvidenceSource.ValidatedReader, "reader-v1", "c".repeat(64), null, ClassificationMappingScope.None,
            null, ClassificationProposalOutcome.Resolved, "nes", listOf("nes"))
        fun conflict(outcome: DurableReconciliationOutcome) = ClassificationConflict(UUID.randomUUID(), outcome.candidateGameId, 1, outcome.assemblyFingerprint,
            ClassificationConflictReason.ValidatedValidated, null, null, null,
            ConflictEvidenceSource.ValidatedReader, "reader-a", "1".repeat(64), listOf("nes"),
            ConflictEvidenceSource.ValidatedReader, "reader-b", "2".repeat(64), listOf("snes"))
        val proposals = store.classificationProposals(); val conflicts = store.classificationConflicts()
        assertTrue(proposals.record(proposal(first)) is ClassificationProposalResult.Recorded)
        assertTrue(conflicts.record(conflict(first)) is ClassificationConflictResult.Recorded)
        fixture("a", scoped = true, evidence = "changed", expectedRevision = 1)
        assertEquals(ClassificationProposalResult.EvidenceIneligible, proposals.record(proposal(first)))
        assertEquals(ClassificationConflictResult.EvidenceIneligible, conflicts.record(conflict(first)))
        assertTrue(proposals.record(proposal(second)) is ClassificationProposalResult.Recorded)
        assertTrue(conflicts.record(conflict(second)) is ClassificationConflictResult.Recorded)
    }

    @Test fun unsupportedOutcomeFormatsCannotUseLegacyReadRetryOrClassificationAuthority() = runBlocking {
        val fixture = fixture("format", scoped = true)
        val atomic = atomic()
        val saved = (atomic.admit(fixture.plan, fixture.provenance, fixture.candidate, fixture.layout, fixture.assembly) as AtomicReconciliationAdmissionResult.Recorded).value
        fun proposal() = ClassificationProposal(UUID.randomUUID(), saved.candidateGameId, 1, saved.assemblyFingerprint,
            ClassificationEvidenceSource.ValidatedReader, "reader-v1", "c".repeat(64), null, ClassificationMappingScope.None,
            null, ClassificationProposalOutcome.Resolved, "nes", listOf("nes"))
        fun conflict() = ClassificationConflict(UUID.randomUUID(), saved.candidateGameId, 1, saved.assemblyFingerprint,
            ClassificationConflictReason.ValidatedValidated, null, null, null,
            ConflictEvidenceSource.ValidatedReader, "reader-a", "1".repeat(64), listOf("nes"),
            ConflictEvidenceSource.ValidatedReader, "reader-b", "2".repeat(64), listOf("snes"))
        for (version in listOf("0", "2", "3", "1.5", "'1suffix'")) {
            store.assetTransaction { execSQL("UPDATE reconciliation_outcome SET evidenceVersion=$version") }
            assertEquals(CurrentReconciliationOutcomeResult.EvidenceIneligible, store.currentReconciliationOutcomes().read(saved.candidateGameId))
            assertEquals(AtomicReconciliationAdmissionResult.EvidenceIneligible,
                atomic.admit(fixture.plan, fixture.provenance, fixture.candidate, fixture.layout, fixture.assembly))
            assertEquals(ClassificationProposalResult.EvidenceIneligible, store.classificationProposals().record(proposal()))
            assertEquals(ClassificationConflictResult.EvidenceIneligible, store.classificationConflicts().record(conflict()))
            assertCounts(saved.candidateGameId, 1, 1)
        }
        store.assetTransaction {
            for (table in listOf("classification_proposal", "classification_conflict")) usePrepared("SELECT COUNT(*) FROM $table") {
                check(it.step()); assertEquals(0L, it.getLong(0))
            }
            execSQL("UPDATE reconciliation_outcome SET evidenceVersion=1")
        }
        assertEquals(AtomicReconciliationAdmissionResult.AlreadyRecorded(saved), atomic.admit(fixture.plan, fixture.provenance, fixture.candidate, fixture.layout, fixture.assembly))
        assertTrue(store.currentReconciliationOutcomes().read(saved.candidateGameId) is CurrentReconciliationOutcomeResult.Ready)
    }

    private suspend fun assertCounts(id: UUID, candidates: Long, outcomes: Long) = store.assetTransaction {
        usePrepared("SELECT COUNT(*) FROM game_identity WHERE gameId=?") { it.bindText(1, id.toString()); check(it.step()); assertEquals(candidates, it.getLong(0)) }
        usePrepared("SELECT COUNT(*) FROM reconciliation_outcome WHERE candidateGameId=?") { it.bindText(1, id.toString()); check(it.step()); assertEquals(outcomes, it.getLong(0)) }
    }

    private data class Fixture(
        val plan: DescriptorRelationshipPlan,
        val candidate: UnclassifiedLocalGameCandidate,
        val layout: UnclassifiedContentLayoutResult.Layout,
        val provenance: RootReconciliationProvenance,
        val assembly: MultiRelationshipEvidenceAssemblyResult,
    )
}
