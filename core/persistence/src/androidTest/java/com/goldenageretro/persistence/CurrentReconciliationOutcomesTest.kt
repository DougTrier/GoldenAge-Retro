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
class CurrentReconciliationOutcomesTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var name: String
    private lateinit var store: DurableStore
    private val generation = UUID.fromString("00000000-0000-0000-0000-000000000162")
    private val candidate = UUID.fromString("00000000-0000-0000-0000-000000000163")
    private val expected = DurableReconciliationOutcome(candidate, "root", generation, 1, 1, 1,
        "a".repeat(64), "b".repeat(64), RetainedReconciliationOutcomeKind.Recorded, 1)

    @Before fun setup() = runBlocking {
        name = "persistence-test-current-outcome-${UUID.randomUUID()}.db"; store = DurableStore.open(context, name)
        store.assetTransaction {
            execSQL("INSERT INTO library_root VALUES ('root', NULL, 'content://fixture/tree/root', 'available', 1, 'personal', 'fixture', 'root')")
            execSQL("INSERT INTO scan_generation(generationId, rootId, rootAvailabilityRevision, state, attempt, cleanupRevision, cleanupCursor) VALUES ('$generation', 'root', 1, 'complete_staged', 1, 0, NULL)")
            execSQL("INSERT INTO scan_publication_receipt VALUES ('root', '$generation', 1, 1)")
            execSQL("INSERT INTO scan_admission_checkpoint VALUES ('root', '$generation', 1, 1, 1, 0, 'terminal', 'completed_frontier')")
            execSQL("INSERT INTO root_reconciliation_provenance VALUES ('root', '$generation', 1, 1, '${expected.planDigest}', 1)")
            execSQL("INSERT INTO game_identity VALUES ('$candidate', 'local_unclassified', NULL, 1, 0)")
            execSQL("INSERT INTO reconciliation_outcome(candidateGameId,rootId,generationId,rootAvailabilityRevision,receiptRevision,provenanceRevision,planDigest,assemblyFingerprint,outcomeKind,outcomeRevision) VALUES ('$candidate', 'root', '$generation', 1, 1, 1, '${expected.planDigest}', '${expected.assemblyFingerprint}', 'Recorded', 1)")
        }
    }
    @After fun cleanup() = runBlocking { store.close(); deleteTestDatabase(context, name) }

    @Test fun readyConflictAndEveryStaleFenceRemainReadOnly() = runBlocking {
        val reader = store.currentReconciliationOutcomes()
        assertEquals(CurrentReconciliationOutcomeResult.Ready(CurrentReconciliationOutcome(expected)), reader.read(candidate))
        assertEquals(DescriptorProjectionReadResult.Refused(CurrentReconciliationOutcomeResult.EvidenceIneligible), reader.readProjection(candidate))
        assertEquals(DescriptorProjectionReadResult.Refused(CurrentReconciliationOutcomeResult.Missing), reader.readProjection(UUID.randomUUID()))
        store.assetTransaction { execSQL("UPDATE library_root SET availabilityRevision=2 WHERE rootId='root'") }
        assertEquals(CurrentReconciliationOutcomeResult.EvidenceIneligible, reader.read(candidate))
        store.assetTransaction {
            execSQL("UPDATE library_root SET availabilityRevision=1 WHERE rootId='root'")
            execSQL("UPDATE root_reconciliation_provenance SET provenanceRevision=2 WHERE rootId='root'")
        }
        assertEquals(CurrentReconciliationOutcomeResult.ProvenanceChanged, reader.read(candidate))
        store.assetTransaction {
            execSQL("UPDATE root_reconciliation_provenance SET provenanceRevision=1 WHERE rootId='root'")
            execSQL("UPDATE game_identity SET tombstoned=1 WHERE gameId='$candidate'")
        }
        assertEquals(CurrentReconciliationOutcomeResult.EvidenceIneligible, reader.read(candidate))
        store.assetTransaction {
            execSQL("UPDATE game_identity SET tombstoned=0 WHERE gameId='$candidate'")
            execSQL("UPDATE reconciliation_outcome SET outcomeKind='Conflict' WHERE candidateGameId='$candidate'")
        }
        assertEquals(CurrentReconciliationOutcomeResult.Conflict(expected.copy(kind = RetainedReconciliationOutcomeKind.Conflict)), reader.read(candidate))
        store.assetTransaction { usePrepared("SELECT COUNT(*) FROM reconciliation_outcome") { check(it.step()); assertEquals(1L, it.getLong(0)) } }
    }
}
