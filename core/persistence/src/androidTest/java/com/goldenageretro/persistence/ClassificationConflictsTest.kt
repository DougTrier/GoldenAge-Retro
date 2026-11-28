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
class ClassificationConflictsTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var name: String
    private lateinit var store: DurableStore
    private val generation = UUID.fromString("00000000-0000-0000-0000-000000000251")
    private val candidate = UUID.fromString("00000000-0000-0000-0000-000000000252")
    private val mapping = UUID.fromString("00000000-0000-0000-0000-000000000253")
    private val fingerprint = "a".repeat(64)

    @Before fun setup() = runBlocking {
        name = "persistence-test-conflicts-${UUID.randomUUID()}.db"; store = DurableStore.open(context, name); store.snapshot()
        store.assetTransaction {
            execSQL("INSERT INTO library_root VALUES ('root', NULL, 'grant', 'available', 1, 'profile', 'provider', 'tree')")
            execSQL("INSERT INTO scan_generation VALUES ('$generation', 'root', 1, 'complete_staged', 1, NULL, NULL, NULL, NULL, 0, NULL)")
            execSQL("INSERT INTO scan_admission_checkpoint VALUES ('root', '$generation', 1, 1, 1, 0, 'terminal', 'completed_frontier')")
            execSQL("INSERT INTO scan_publication_receipt VALUES ('root', '$generation', 1, 1)")
            execSQL("INSERT INTO root_reconciliation_provenance VALUES ('root', '$generation', 1, 1, '${"b".repeat(64)}', 1)")
            execSQL("INSERT INTO game_identity VALUES ('$candidate', 'local_unclassified', NULL, 1, 0)")
            execSQL("INSERT INTO reconciliation_outcome(candidateGameId,rootId,generationId,rootAvailabilityRevision,receiptRevision,provenanceRevision,planDigest,assemblyFingerprint,outcomeKind,outcomeRevision) VALUES ('$candidate', 'root', '$generation', 1, 1, 1, '${"b".repeat(64)}', '$fingerprint', 'Recorded', 1)")
            execSQL("INSERT INTO manual_mapping(mappingId,sourceRootId,scopeKind,scopeTargetDigest,contentSetId,ancestorDocumentId,origin) VALUES ('$mapping', 'root', 'Root', '${"c".repeat(64)}', NULL, NULL, 'User')")
            execSQL("INSERT INTO manual_mapping_revision VALUES ('$mapping', 1, '${UUID.fromString("00000000-0000-0000-0000-000000000254")}', '${"d".repeat(64)}', 'nes', 0)")
        }
    }
    @After fun cleanup() = runBlocking { store.close(); deleteTestDatabase(context, name) }

    @Test fun exactConflictRetryAndClearedMappingAreFiniteWithoutAssignment() = runBlocking {
        val value = ClassificationConflict(UUID.fromString("00000000-0000-0000-0000-000000000255"), candidate, 1, fingerprint,
            ClassificationConflictReason.ManualValidated, mapping, ClassificationMappingScope.Root, 1,
            ConflictEvidenceSource.ExplicitMapping, "mapping-v1", "e".repeat(64), listOf("nes"),
            ConflictEvidenceSource.ValidatedReader, "reader-v1", "f".repeat(64), listOf("snes"))
        val writer = store.classificationConflicts()
        assertEquals(ClassificationConflictResult.Recorded(value), writer.record(value))
        assertEquals(ClassificationConflictResult.AlreadyRecorded(value), writer.record(value))
        assertEquals(CurrentClassificationConflictResult.Current(value), writer.current(value.conflictId))
        store.assetTransaction { execSQL("INSERT INTO manual_mapping_revision VALUES ('$mapping', 2, '${UUID.fromString("00000000-0000-0000-0000-000000000256")}', '${"0".repeat(64)}', NULL, 1)") }
        assertEquals(ClassificationConflictResult.MappingChanged, writer.record(value))
        assertEquals(CurrentClassificationConflictResult.MappingChanged, writer.current(value.conflictId))
        store.assetTransaction { usePrepared("SELECT COUNT(*) FROM classification_conflict") { check(it.step()); assertEquals(1L, it.getLong(0)) } }
    }

    @Test fun validatedReaderConflictRetriesExactlyAndRejectsChangedSameId() = runBlocking {
        val value = ClassificationConflict(UUID.fromString("00000000-0000-0000-0000-000000000257"), candidate, 1, fingerprint,
            ClassificationConflictReason.ValidatedValidated, null, null, null,
            ConflictEvidenceSource.ValidatedReader, "reader-a", "1".repeat(64), listOf("nes"),
            ConflictEvidenceSource.ValidatedReader, "reader-b", "2".repeat(64), listOf("snes"))
        val writer = store.classificationConflicts()
        assertEquals(ClassificationConflictResult.Recorded(value), writer.record(value))
        assertEquals(ClassificationConflictResult.AlreadyRecorded(value), writer.record(value))
        assertEquals(ClassificationConflictResult.Conflict(value), writer.record(value.copy(secondDigest = "3".repeat(64))))
    }

    @Test fun capacityAndChildConstraintFailureLeaveNoAdditionalConflict() = runBlocking {
        store.assetTransaction {
            repeat(1024) { index ->
                val id = UUID(0, (3000 + index).toLong())
                execSQL("INSERT INTO classification_conflict VALUES ('$id', '$candidate', 1, '$fingerprint', 'ValidatedValidated', NULL, NULL, NULL, 'ValidatedReader', 'a', '${"1".repeat(64)}', 'ValidatedReader', 'b', '${"2".repeat(64)}', 1)")
            }
        }
        val value = ClassificationConflict(UUID.fromString("00000000-0000-0000-0000-000000000258"), candidate, 1, fingerprint, ClassificationConflictReason.ValidatedValidated, null, null, null, ConflictEvidenceSource.ValidatedReader, "a", "4".repeat(64), listOf("nes"), ConflictEvidenceSource.ValidatedReader, "b", "5".repeat(64), listOf("snes"))
        assertEquals(ClassificationConflictResult.CapacityRefused, store.classificationConflicts().record(value))
    }

    @Test fun ignoredChildInsertCannotAcknowledgeConflict() = runBlocking {
        store.assetTransaction { execSQL("CREATE TRIGGER ignore_conflict_child BEFORE INSERT ON classification_conflict_candidate BEGIN SELECT RAISE(IGNORE); END") }
        val value = ClassificationConflict(UUID.fromString("00000000-0000-0000-0000-000000000260"), candidate, 1, fingerprint,
            ClassificationConflictReason.ValidatedValidated, null, null, null,
            ConflictEvidenceSource.ValidatedReader, "reader-a", "1".repeat(64), listOf("nes"),
            ConflictEvidenceSource.ValidatedReader, "reader-b", "2".repeat(64), listOf("snes"))
        assertEquals(ClassificationConflictResult.ConstraintRefused, store.classificationConflicts().record(value))
        store.assetTransaction {
            usePrepared("SELECT COUNT(*) FROM classification_conflict") { check(it.step()); assertEquals(0L, it.getLong(0)) }
            usePrepared("SELECT COUNT(*) FROM classification_conflict_candidate") { check(it.step()); assertEquals(0L, it.getLong(0)) }
        }
    }

    @Test fun alteredChildInsertCannotAcknowledgeConflict() = runBlocking {
        store.assetTransaction { execSQL("CREATE TRIGGER alter_conflict_child AFTER INSERT ON classification_conflict_candidate BEGIN UPDATE classification_conflict_candidate SET platformId='altered' WHERE conflictId=NEW.conflictId AND side=NEW.side AND ordinal=NEW.ordinal; END") }
        val value = ClassificationConflict(UUID.fromString("00000000-0000-0000-0000-000000000261"), candidate, 1, fingerprint,
            ClassificationConflictReason.ValidatedValidated, null, null, null,
            ConflictEvidenceSource.ValidatedReader, "reader-a", "1".repeat(64), listOf("nes"),
            ConflictEvidenceSource.ValidatedReader, "reader-b", "2".repeat(64), listOf("snes"))
        assertEquals(ClassificationConflictResult.ConstraintRefused, store.classificationConflicts().record(value))
        store.assetTransaction {
            usePrepared("SELECT COUNT(*) FROM classification_conflict") { check(it.step()); assertEquals(0L, it.getLong(0)) }
        }
    }

    @Test fun childConstraintRollsBackConflictParent() = runBlocking {
        store.assetTransaction { execSQL("CREATE TRIGGER reject_conflict_child BEFORE INSERT ON classification_conflict_candidate BEGIN SELECT RAISE(ABORT, 'fixture'); END") }
        val value = ClassificationConflict(UUID.fromString("00000000-0000-0000-0000-000000000259"), candidate, 1, fingerprint, ClassificationConflictReason.ValidatedValidated, null, null, null, ConflictEvidenceSource.ValidatedReader, "a", "6".repeat(64), listOf("nes"), ConflictEvidenceSource.ValidatedReader, "b", "7".repeat(64), listOf("snes"))
        assertEquals(ClassificationConflictResult.ConstraintRefused, store.classificationConflicts().record(value))
        store.assetTransaction { usePrepared("SELECT COUNT(*) FROM classification_conflict") { check(it.step()); assertEquals(0L, it.getLong(0)) } }
    }
}
