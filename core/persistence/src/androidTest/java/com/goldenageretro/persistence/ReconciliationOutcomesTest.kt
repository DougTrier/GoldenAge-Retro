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
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ReconciliationOutcomesTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var name: String
    private lateinit var store: DurableStore
    private val generation = UUID.fromString("00000000-0000-0000-0000-000000000161")
    private val receipt = ScanPublicationReceipt("root", generation, 1, 1)

    @Before fun setup() = runBlocking {
        name = "persistence-test-reconciliation-outcome-${UUID.randomUUID()}.db"; store = DurableStore.open(context, name)
        store.assetTransaction {
            execSQL("INSERT INTO library_root(rootId, desiredPlatformId, grantUri, availability, availabilityRevision, androidProfile, providerAuthority, treeDocumentId) VALUES ('root', NULL, 'content://fixture/tree/root', 'available', 1, 'personal', 'fixture', 'root')")
            execSQL("INSERT INTO scan_generation(generationId, rootId, rootAvailabilityRevision, state, attempt, cleanupRevision, cleanupCursor) VALUES ('$generation', 'root', 1, 'complete_staged', 1, 0, NULL)")
            execSQL("INSERT INTO scan_publication_receipt VALUES ('root', '$generation', 1, 1)")
            execSQL("INSERT INTO scan_admission_checkpoint(rootId, generationId, sequence, checkpointRevision, attemptsStarted, retryDelayMillis, phase, terminalReason) VALUES ('root', '$generation', 1, 1, 1, 0, 'terminal', 'completed_frontier')")
        }
    }

    @After fun cleanup() = runBlocking { store.close(); deleteTestDatabase(context, name) }

    @Test fun recordsExactOutcomeAndReturnsAlreadyRecordedForExactRetry() = runBlocking {
        val retained = retained(); val outcomes = store.reconciliationOutcomes()
        assertEquals(ReconciliationOutcomeResult.Recorded(expected(retained)), outcomes.record(retained, null))
        assertEquals(ReconciliationOutcomeResult.AlreadyRecorded(expected(retained)), outcomes.record(retained, null))
        store.assetTransaction {
            usePrepared("SELECT COUNT(*) FROM reconciliation_outcome") { check(it.step()); assertEquals(1L, it.getLong(0)) }
        }
    }

    @Test fun standaloneOutcomeRefusesIgnoredAbortedAlteredAndDeletedWrites() = runBlocking {
        val retained = retained()
        for (body in listOf("BEFORE INSERT ON reconciliation_outcome BEGIN SELECT RAISE(IGNORE)",
            "BEFORE INSERT ON reconciliation_outcome BEGIN SELECT RAISE(ABORT,'fixture')",
            "AFTER INSERT ON reconciliation_outcome BEGIN UPDATE reconciliation_outcome SET outcomeKind='invalid'",
            "AFTER INSERT ON reconciliation_outcome BEGIN DELETE FROM reconciliation_outcome")) {
            store.assetTransaction { execSQL("CREATE TRIGGER refuse_outcome $body; END") }
            assertEquals(ReconciliationOutcomeResult.ConstraintRefused, store.reconciliationOutcomes().record(retained, null))
            store.assetTransaction {
                usePrepared("SELECT COUNT(*) FROM reconciliation_outcome") { check(it.step()); assertEquals(0L, it.getLong(0)) }
                execSQL("DROP TRIGGER refuse_outcome")
            }
        }
        assertEquals(ReconciliationOutcomeResult.Recorded(expected(retained)), store.reconciliationOutcomes().record(retained, null))
    }

    @Test fun changedAssemblyEvidenceConflictsWithoutReplacingTheRetainedRow() = runBlocking {
        val retained = retained(); val outcomes = store.reconciliationOutcomes()
        val first = expected(retained)
        assertEquals(ReconciliationOutcomeResult.Recorded(first), outcomes.record(retained, null))
        val changed = retained.copy(competitorSets = retained.competitorSets.map {
            it.copy(relationshipFingerprint = "0".repeat(64))
        })
        assertEquals(ReconciliationOutcomeResult.Conflict(first), outcomes.record(changed, null))
        store.assetTransaction {
            usePrepared("SELECT assemblyFingerprint FROM reconciliation_outcome") {
                check(it.step()); assertEquals(first.assemblyFingerprint, it.getText(0))
            }
        }
    }

    @Test fun staleCurrentReceiptRefusesWithoutAnOutcomeRow() = runBlocking {
        val retained = retained()
        store.assetTransaction { execSQL("UPDATE library_root SET availabilityRevision=2 WHERE rootId='root'") }
        assertEquals(ReconciliationOutcomeResult.EvidenceIneligible, store.reconciliationOutcomes().record(retained, null))
        store.assetTransaction {
            usePrepared("SELECT COUNT(*) FROM reconciliation_outcome") { check(it.step()); assertEquals(0L, it.getLong(0)) }
        }
    }

    @Test fun capacityAndExpectedRevisionRefuseWithoutMutation() = runBlocking {
        val retained = retained()
        val outcomes = ReconciliationOutcomes(store, store.snapshot().generation, ReconciliationGrowthBudget({ false }))
        assertEquals(ReconciliationOutcomeResult.Conflict(null), outcomes.record(retained, 1))
        store.assetTransaction {
            repeat(1024) { index ->
                val id = UUID(0, (index + 1000).toLong())
                execSQL("INSERT INTO game_identity VALUES ('$id', 'local_unclassified', NULL, 1, 0)")
                execSQL("INSERT INTO reconciliation_outcome(candidateGameId,rootId,generationId,rootAvailabilityRevision,receiptRevision,provenanceRevision,planDigest,assemblyFingerprint,outcomeKind,outcomeRevision) VALUES ('$id', 'root', '$generation', 1, 1, 1, 'plan-a', '${"0".repeat(64)}', 'Recorded', 1)")
            }
        }
        assertEquals(ReconciliationOutcomeResult.CapacityRefused, outcomes.record(retained, null))
        store.assetTransaction {
            usePrepared("SELECT COUNT(*) FROM reconciliation_outcome") { check(it.step()); assertEquals(1024L, it.getLong(0)) }
        }
    }

    private suspend fun retained(): RetainedReconciliationOutcome {
        val plan = DescriptorRelationshipPlan(receipt, listOf(
            PlannedDescriptorRelationship("cue", "cue-hash", "track", listOf(
                PlannedDescriptorMember(0, "track", "track.bin", "track-hash"),
            )),
        ))
        val candidate = (UnclassifiedLocalGameIdentity.candidate(plan, 1) as UnclassifiedLocalGameIdentityResult.Candidate).value
        val provenance = RootReconciliationProvenance("root", generation, 1, 1, candidate.planDigest, 1)
        store.assetTransaction {
            execSQL("INSERT INTO root_reconciliation_provenance VALUES ('root', '$generation', 1, 1, '${candidate.planDigest}', 1)")
            execSQL("INSERT INTO game_identity VALUES ('${candidate.gameId}', 'local_unclassified', NULL, 1, 0)")
        }
        val set = RelationshipCompetitorSet(receipt, "cue", RelationshipCompetitorAggregation.fingerprint(plan.relationships.single()), true, emptyList())
        val assembly = MultiRelationshipEvidenceAssembly.assemble(plan, listOf(set))
        return (RetainedReconciliationOutcomes.retain(RetainedReconciliationOutcomeKind.Recorded, plan, provenance, candidate, assembly)
            as RetainedReconciliationOutcomeResult.Retained).value
    }

    private fun expected(retained: RetainedReconciliationOutcome): DurableReconciliationOutcome = DurableReconciliationOutcome(
        retained.candidate.gameId, retained.receipt.rootId, retained.receipt.generationId,
        retained.receipt.rootAvailabilityRevision, retained.receipt.receiptRevision,
        retained.provenance.provenanceRevision, retained.candidate.planDigest,
        requireNotNull(ReconciliationOutcomeFingerprint.of(retained)), retained.kind, 1,
    )
}
