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
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ReferenceNameIndexTest {
    @Test fun unicodeComparisonFindsCollisionsWithoutRewritingNames() {
        assertEquals(ReferenceNameKeys.key("Café.bin"), ReferenceNameKeys.key("Cafe\u0301.BIN"))
        assertEquals(ReferenceNameKeys.key("Straße.bin"), ReferenceNameKeys.key("STRASSE.BIN"))
        assertEquals(ReferenceNameKeys.key("Σ.bin"), ReferenceNameKeys.key("ς.BIN"))
        assertNotEquals(ReferenceNameKeys.key("a.bin"), ReferenceNameKeys.key("b.bin"))
        for (name in listOf(null, "bad\u0000name", "\uD800", "\uDC00", "x".repeat(4097))) assertNull(ReferenceNameKeys.key(name))
        assertNotNull(ReferenceNameKeys.key("\uD83C\uDFAE.bin"))
        assertTrue(ReferenceNameKeys.version.contains("/icu-") && ReferenceNameKeys.version.contains("/unicode-"))
    }

    @Test fun stagingKeysAreAtomicRetryStableAndRemovedWithTheirObservations() = runBlocking {
        withStore { store ->
            val generation = seedRoot(store)
            val scans = store.scans()
            assertEquals(ScanStageBeginResult.Staged, scans.begin(ScanGenerationRequest(generation, "root", 1, "parent", 1)))
            val lease = scans.claim(generation, 1).entries.single()
            val observation = ScanObservation("a", "parent", null, "Café.bin", 7, 1, 0)
            assertEquals(ScanObservationResult.Recorded, scans.record(generation, lease, listOf(observation)))
            val original = keyRows(store)
            assertEquals(listOf(listOf("a", "Café.bin", ReferenceNameKeys.key("Café.bin"), ReferenceNameKeys.version)), original)
            assertEquals(ScanObservationResult.Recorded, scans.record(generation, lease, listOf(observation)))
            assertEquals(original, keyRows(store))
            var refused = false
            try {
                scans.record(generation, lease, listOf(observation.copy(documentId = "b"), observation.copy(displayName = "different")))
            } catch (_: IllegalStateException) { refused = true }
            assertTrue(refused)
            assertEquals(original, keyRows(store))
            assertEquals(ScanRequeueResult.CleanupStarted, scans.requeueClaimed(generation))
            repeat(3) { scans.requeueClaimed(generation) }
            assertTrue(keyRows(store).isEmpty())
        }
    }

    @Test fun largeSiblingQueriesSeekNameAndVersionRanges() = runBlocking {
        withStore { store ->
            val generation = seedRoot(store)
            val scans = store.scans()
            scans.begin(ScanGenerationRequest(generation, "root", 1, "parent", 1))
            val lease = scans.claim(generation, 1).entries.single()
            repeat(50) { page ->
                val rows = (0 until 200).map { offset ->
                    val index = page * 200 + offset
                    ScanObservation("doc-$index", "parent", null, if (index == 0) "Café.bin" else if (index == 9999) "Cafe\u0301.BIN" else "game-$index.bin", 1, 1, 0)
                }
                assertEquals(ScanObservationResult.Recorded, scans.record(generation, lease, rows))
            }
            store.assetTransaction {
                val query = "SELECT documentId, displayName FROM scan_observation WHERE generationId=? AND parentDocumentId IS ? AND referenceNameKey=? ORDER BY documentId LIMIT 2"
                val plan = usePrepared("EXPLAIN QUERY PLAN $query") {
                    it.bindText(1, generation.toString()); it.bindText(2, "parent"); it.bindText(3, requireNotNull(ReferenceNameKeys.key("Café.bin")))
                    buildList { while (it.step()) add(it.getText(3)) }.joinToString("\n")
                }
                assertTrue(plan, plan.contains("index_scan_observation_generationId_parentDocumentId_referenceNameKey_documentId"))
                assertTrue(plan, plan.contains("referenceNameKey=?"))
                assertFalse(plan, plan.contains("SCAN scan_observation") || plan.contains("TEMP B-TREE"))
                val rows = usePrepared(query) {
                    it.bindText(1, generation.toString()); it.bindText(2, "parent"); it.bindText(3, requireNotNull(ReferenceNameKeys.key("Café.bin")))
                    buildList { while (it.step()) add(it.getText(0)) }
                }
                assertEquals(listOf("doc-0", "doc-9999"), rows)
                for (order in listOf("ASC", "DESC")) {
                    val versionQuery = "SELECT referenceKeyVersion FROM scan_observation WHERE generationId=? ORDER BY referenceKeyVersion $order LIMIT 1"
                    val versionPlan = usePrepared("EXPLAIN QUERY PLAN $versionQuery") {
                        it.bindText(1, generation.toString()); buildList { while (it.step()) add(it.getText(3)) }.joinToString("\n")
                    }
                    assertTrue(versionPlan, versionPlan.contains("index_scan_observation_generationId_referenceKeyVersion"))
                    assertFalse(versionPlan, versionPlan.contains("TEMP B-TREE"))
                    assertEquals(ReferenceNameKeys.version, usePrepared(versionQuery) { it.bindText(1, generation.toString()); check(it.step()); it.getText(0) })
                }
            }
        }
    }

    private suspend fun seedRoot(store: DurableStore): UUID {
        store.assetTransaction { execSQL("INSERT INTO library_root VALUES ('root', NULL, 'content://example/tree/parent', 'available', 1, 'profile', 'example', 'parent')") }
        return UUID.randomUUID()
    }

    private suspend fun keyRows(store: DurableStore): List<List<String?>> = store.assetTransaction {
        usePrepared("SELECT documentId, displayName, referenceNameKey, referenceKeyVersion FROM scan_observation ORDER BY documentId") {
            buildList { while (it.step()) add((0..3).map { column -> if (it.isNull(column)) null else it.getText(column) }) }
        }
    }

    private suspend fun withStore(block: suspend (DurableStore) -> Unit) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "persistence-test-reference-index-${UUID.randomUUID()}.db"
        val store = DurableStore.open(context, name)
        try { block(store) } finally { store.close(); deleteTestDatabase(context, name) }
    }
}
