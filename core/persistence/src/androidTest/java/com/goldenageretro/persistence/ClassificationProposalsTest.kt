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
class ClassificationProposalsTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var name: String
    private lateinit var store: DurableStore
    private val generation = UUID.fromString("00000000-0000-0000-0000-000000000171")
    private val candidate = UUID.fromString("00000000-0000-0000-0000-000000000172")
    private val fingerprint = "a".repeat(64)

    @Before fun setup() = runBlocking {
        name = "persistence-test-classification-proposal-${UUID.randomUUID()}.db"; store = DurableStore.open(context, name)
        store.assetTransaction {
            execSQL("INSERT INTO library_root VALUES ('root', NULL, 'content://fixture/tree/root', 'available', 1, 'personal', 'fixture', 'root')")
            execSQL("INSERT INTO scan_generation(generationId, rootId, rootAvailabilityRevision, state, attempt, cleanupRevision, cleanupCursor) VALUES ('$generation', 'root', 1, 'complete_staged', 1, 0, NULL)")
            execSQL("INSERT INTO scan_publication_receipt VALUES ('root', '$generation', 1, 1)")
            execSQL("INSERT INTO scan_admission_checkpoint VALUES ('root', '$generation', 1, 1, 1, 0, 'terminal', 'completed_frontier')")
            execSQL("INSERT INTO root_reconciliation_provenance VALUES ('root', '$generation', 1, 1, '${"b".repeat(64)}', 1)")
            execSQL("INSERT INTO game_identity VALUES ('$candidate', 'local_unclassified', NULL, 1, 0)")
            execSQL("INSERT INTO reconciliation_outcome(candidateGameId,rootId,generationId,rootAvailabilityRevision,receiptRevision,provenanceRevision,planDigest,assemblyFingerprint,outcomeKind,outcomeRevision) VALUES ('$candidate', 'root', '$generation', 1, 1, 1, '${"b".repeat(64)}', '$fingerprint', 'Recorded', 1)")
        }
    }
    @After fun cleanup() = runBlocking { store.close(); deleteTestDatabase(context, name) }

    @Test fun exactRetryConflictAndStaleCurrentAreFiniteWithoutAssignment() = runBlocking {
        val writer = store.classificationProposals(); val proposal = proposal()
        assertEquals(ClassificationProposalResult.Recorded(proposal), writer.record(proposal))
        assertEquals(ClassificationProposalResult.AlreadyRecorded(proposal), writer.record(proposal))
        assertEquals(ClassificationProposalResult.Conflict(proposal), writer.record(proposal.copy(sourceVersion = "changed")))
        store.assetTransaction { execSQL("UPDATE library_root SET availabilityRevision=2 WHERE rootId='root'") }
        assertEquals(ClassificationProposalResult.EvidenceIneligible, writer.record(proposal.copy(proposalId = UUID.fromString("00000000-0000-0000-0000-000000000173"))))
        store.assetTransaction { usePrepared("SELECT COUNT(*) FROM classification_proposal") { check(it.step()); assertEquals(1L, it.getLong(0)) } }
    }

    @Test fun capacityRefusalCreatesNoAdditionalProposal() = runBlocking {
        store.assetTransaction {
            repeat(1024) { index ->
                val id = UUID(0, (index + 2000).toLong())
                execSQL("INSERT INTO game_identity VALUES ('$id', 'local_unclassified', NULL, 1, 0)")
                execSQL("INSERT INTO classification_proposal VALUES ('$id', '$id', 1, '$fingerprint', 'ValidatedReader', 'v1', '${"c".repeat(64)}', NULL, 'None', NULL, 'NeedsPlatform', NULL, 1, NULL)")
            }
        }
        assertEquals(ClassificationProposalResult.CapacityRefused, store.classificationProposals().record(proposal()))
        store.assetTransaction { usePrepared("SELECT COUNT(*) FROM classification_proposal") { check(it.step()); assertEquals(1024L, it.getLong(0)) } }
    }

    @Test fun childConstraintFailureRollsBackTheParentProposal() = runBlocking {
        store.assetTransaction { execSQL("CREATE TRIGGER reject_classification_child BEFORE INSERT ON classification_proposal_candidate BEGIN SELECT RAISE(ABORT, 'fixture'); END") }
        assertEquals(ClassificationProposalResult.ConstraintRefused, store.classificationProposals().record(proposal()))
        store.assetTransaction {
            usePrepared("SELECT COUNT(*) FROM classification_proposal") { check(it.step()); assertEquals(0L, it.getLong(0)) }
            usePrepared("SELECT COUNT(*) FROM classification_proposal_candidate") { check(it.step()); assertEquals(0L, it.getLong(0)) }
        }
    }

    @Test fun ignoredChildInsertCannotAcknowledgeProposal() = runBlocking {
        store.assetTransaction { execSQL("CREATE TRIGGER ignore_classification_child BEFORE INSERT ON classification_proposal_candidate BEGIN SELECT RAISE(IGNORE); END") }
        assertEquals(ClassificationProposalResult.ConstraintRefused, store.classificationProposals().record(proposal()))
        store.assetTransaction {
            usePrepared("SELECT COUNT(*) FROM classification_proposal") { check(it.step()); assertEquals(0L, it.getLong(0)) }
            usePrepared("SELECT COUNT(*) FROM classification_proposal_candidate") { check(it.step()); assertEquals(0L, it.getLong(0)) }
        }
    }

    @Test fun alteredChildInsertCannotAcknowledgeProposal() = runBlocking {
        store.assetTransaction { execSQL("CREATE TRIGGER alter_classification_child AFTER INSERT ON classification_proposal_candidate BEGIN UPDATE classification_proposal_candidate SET platformId='altered' WHERE proposalId=NEW.proposalId AND ordinal=NEW.ordinal; END") }
        assertEquals(ClassificationProposalResult.ConstraintRefused, store.classificationProposals().record(proposal()))
        store.assetTransaction {
            usePrepared("SELECT COUNT(*) FROM classification_proposal") { check(it.step()); assertEquals(0L, it.getLong(0)) }
        }
    }

    @Test fun explicitMappingBindsOnlyTheCurrentRevisionAndNeverAssigns() = runBlocking {
        val mapping = UUID.fromString("00000000-0000-0000-0000-000000000175")
        store.assetTransaction {
            execSQL("INSERT INTO manual_mapping(mappingId,sourceRootId,scopeKind,scopeTargetDigest,contentSetId,ancestorDocumentId,origin) VALUES ('$mapping', 'root', 'Root', '${"d".repeat(64)}', NULL, NULL, 'User')")
            execSQL("INSERT INTO manual_mapping_revision VALUES ('$mapping', 1, '${UUID.fromString("00000000-0000-0000-0000-000000000176")}', '${"e".repeat(64)}', 'nes', 0)")
        }
        val value = proposal().copy(source = ClassificationEvidenceSource.ExplicitMapping, mappingScope = ClassificationMappingScope.Root,
            expectedMappingRevision = 1, selectedPlatformId = "nes", platformIds = listOf("nes"), mappingId = mapping)
        val writer = store.classificationProposals()
        assertEquals(ClassificationProposalResult.Recorded(value), writer.record(value))
        assertEquals(ClassificationProposalResult.AlreadyRecorded(value), writer.record(value))
        store.assetTransaction { execSQL("INSERT INTO manual_mapping_revision VALUES ('$mapping', 2, '${UUID.fromString("00000000-0000-0000-0000-000000000177")}', '${"f".repeat(64)}', NULL, 1)") }
        assertEquals(ClassificationProposalResult.MappingChanged, writer.record(value))
        store.assetTransaction { usePrepared("SELECT COUNT(*) FROM classification_proposal") { check(it.step()); assertEquals(1L, it.getLong(0)) } }
    }

    private fun proposal() = ClassificationProposal(UUID.fromString("00000000-0000-0000-0000-000000000174"), candidate, 1, fingerprint,
        ClassificationEvidenceSource.ValidatedReader, "reader-v1", "c".repeat(64), null, ClassificationMappingScope.None,
        null, ClassificationProposalOutcome.Resolved, "nes", listOf("nes"))
}
