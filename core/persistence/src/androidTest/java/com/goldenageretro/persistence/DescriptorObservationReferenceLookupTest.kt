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
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DescriptorObservationReferenceLookupTest {
    @Test fun exactGraphIgnoresThousandsOfUnrelatedObservationsAndNeverWrites() = runBlocking {
        fixture { f ->
            f.add(listOf(f.row("sub", "parent", "sub", DIRECTORY), f.row("disc", "sub", "disc.bin")) +
                (0 until 8_330).map { f.row("other-$it", "parent", "other-$it.bin") })
            val before = f.store.snapshot()
            val source = StoreDescriptorObservationReferenceLookup.forStore(f.store)
            val result = source.resolve(f.request("sub/disc.bin")) as DescriptorObservationReferenceLookupResult.Graph
            assertEquals(listOf("descriptor", "sub", "disc"), result.observations.map { it.documentId })
            assertEquals(2, result.fetchedRows)
            assertEquals(before, f.store.snapshot())
            assertEquals(8_333L, f.count())
            assertTrue(DescriptorRelationshipReader.read(DescriptorReadRequest(f.receipt, "descriptor",
                "sub/disc.bin".toByteArray(), result.observations)) is DescriptorRelationshipReadResult.Parsed)
        }
    }

    @Test fun caseUnicodeAndDuplicateNameCollisionsRefuseEvenWithAnExactSpelling() = runBlocking {
        for ((first, second) in listOf("game.bin" to "GAME.BIN", "Café.bin" to "Cafe\u0301.BIN", "Straße.bin" to "STRASSE.BIN", "game.bin" to "game.bin")) fixture { f ->
            f.add(listOf(f.row("a", "parent", first), f.row("b", "parent", second)))
            assertEquals(DescriptorObservationReferenceLookupResult.Ambiguous,
                StoreDescriptorObservationReferenceLookup.forStore(f.store).resolve(f.request(first)))
        }
    }

    @Test fun missingUnsafeWrongCaseAndDirectoryEdgesDoNotReturnPartialGraphs() = runBlocking {
        fixture { f ->
            f.add(listOf(f.row("file", "parent", "game.bin"), f.row("folder", "parent", "folder", DIRECTORY),
                f.row("child", "file", "child.bin")))
            val source = StoreDescriptorObservationReferenceLookup.forStore(f.store)
            assertEquals(DescriptorObservationReferenceLookupResult.Missing, source.resolve(f.request("absent.bin")))
            for (path in listOf("GAME.BIN", "../game.bin", "/game.bin", "https://host/game.bin", "a/b/c/d/e/f/g/h/i", "folder", "game.bin/child.bin", "set.m3u")) {
                assertEquals(path, DescriptorObservationReferenceLookupResult.ReferenceIneligible, source.resolve(f.request(path)))
            }
            assertEquals(DescriptorObservationReferenceLookupResult.Ineligible, source.resolve(f.request("game.bin", "game.bin")))
            assertEquals(DescriptorObservationReferenceLookupResult.Ineligible, source.resolve(f.request().copy(locators = (0..64).map { "$it.bin" })))
        }
    }

    @Test fun changedRootReceiptProvenanceDescriptorJournalAndIndexAreFenced() = runBlocking {
        val changes = listOf(
            "UPDATE library_root SET availability='offline'" to DescriptorObservationReferenceLookupResult.Changed,
            "UPDATE scan_publication_receipt SET receiptRevision=2" to DescriptorObservationReferenceLookupResult.Changed,
            "UPDATE root_reconciliation_provenance SET provenanceRevision=2" to DescriptorObservationReferenceLookupResult.Changed,
            "UPDATE scan_descriptor_observation SET evidenceDigest='wrong'" to DescriptorObservationReferenceLookupResult.Changed,
            "UPDATE scan_descriptor_observation_state SET state='overflowed'" to DescriptorObservationReferenceLookupResult.Ineligible,
            "UPDATE scan_observation SET referenceKeyVersion='old' WHERE documentId='disc'" to DescriptorObservationReferenceLookupResult.Ineligible,
            "DELETE FROM scan_descriptor_observation" to DescriptorObservationReferenceLookupResult.Missing,
        )
        for ((sql, expected) in changes) fixture { f ->
            f.add(listOf(f.row("disc", "parent", "game.bin")))
            val source = StoreDescriptorObservationReferenceLookup.forStore(f.store)
            f.store.assetTransaction { execSQL(sql) }
            assertEquals(sql, expected, source.resolve(f.request("game.bin")))
        }
        fixture { f ->
            f.add(listOf(f.row("disc", "parent", "game.bin")))
            val source = StoreDescriptorObservationReferenceLookup.forStore(f.store)
            assertEquals(DescriptorObservationReferenceLookupResult.Changed,
                source.resolve(f.request("game.bin").copy(descriptor = f.descriptor.copy(sizeBytes = 21))))
            f.store.assetTransaction { execSQL("UPDATE store_meta SET generation='${UUID.randomUUID()}'") }
            assertEquals(DescriptorObservationReferenceLookupResult.Changed, source.resolve(f.request("game.bin")))
        }
    }

    @Test fun repeatedPrefixesReuseRowsAndCyclesRefuse() = runBlocking {
        fixture { f ->
            f.add(listOf(f.row("folder", "parent", "folder", DIRECTORY), f.row("a", "folder", "a.bin"), f.row("b", "folder", "b.bin")))
            val result = StoreDescriptorObservationReferenceLookup.forStore(f.store).resolve(f.request("folder/a.bin", "folder/b.bin")) as DescriptorObservationReferenceLookupResult.Graph
            assertEquals(3, result.fetchedRows)
            assertEquals(4, result.observations.size)
        }
        fixture { f ->
            f.add(listOf(f.row("parent", "b", "a", DIRECTORY), f.row("b", "parent", "b", DIRECTORY)))
            assertEquals(DescriptorObservationReferenceLookupResult.ReferenceIneligible,
                StoreDescriptorObservationReferenceLookup.forStore(f.store).resolve(f.request("b/a/leaf.bin")))
        }
    }

    @Test fun callerCancellationDuringTheReadDiscardsThePartialGraph() = runBlocking {
        fixture { f ->
            f.add(listOf(f.row("sub", "parent", "sub", DIRECTORY), f.row("disc", "sub", "disc.bin")))
            val caller = Job()
            var steps = 0
            val source = StoreDescriptorObservationReferenceLookup.forStoreWithCheckpoint(f.store) {
                if (++steps == 2) caller.cancel()
            }
            var result: DescriptorObservationReferenceLookupResult? = null
            try { withContext(caller) { result = source.resolve(f.request("sub/disc.bin")) } }
            catch (_: CancellationException) { /* Original caller cancellation is preserved. */ }
            assertEquals(DescriptorObservationReferenceLookupResult.Cancelled, result)
            assertEquals(2, steps)
            assertEquals(3L, f.count())
        }
    }

    @Test fun graphBudgetReservesAmbiguityLookaheadAndNeverReturnsATruncatedGraph() = runBlocking {
        fixture { f ->
            val paths = (0 until 64).map { branch -> (0 until 8).joinToString("/") { depth -> "n-$branch-$depth" } }
            val rows = (0 until 64).flatMap { branch -> (0 until 8).map { depth ->
                f.row("id-$branch-$depth", if (depth == 0) "parent" else "id-$branch-${depth - 1}", "n-$branch-$depth", if (depth == 7) null else DIRECTORY)
            } }
            f.add(rows)
            val source = StoreDescriptorObservationReferenceLookup.forStore(f.store)
            val within = source.resolve(f.request().copy(locators = paths.take(63))) as DescriptorObservationReferenceLookupResult.Graph
            assertEquals(504, within.fetchedRows)
            assertEquals(505, within.observations.size)
            assertEquals(DescriptorObservationReferenceLookupResult.LimitReached, source.resolve(f.request().copy(locators = paths)))
            assertEquals(513L, f.count())
        }
    }

    private class Fixture(val store: DurableStore) {
        val generation = UUID.randomUUID()
        val receipt = ScanPublicationReceipt("root", generation, 1, 1)
        val provenance = RootReconciliationProvenance("root", generation, 1, 1, "plan", 1)
        val descriptor = row("descriptor", "parent", "set.m3u")
        fun row(id: String, parent: String?, name: String, mime: String? = null) =
            ScanObservationRow(generation.toString(), id, parent, mime, name, 20, 1, 0)
        fun request(vararg locators: String) = DescriptorObservationReferenceLookupRequest(receipt, provenance, descriptor, locators.toList())
        suspend fun count() = store.assetTransaction { usePrepared("SELECT COUNT(*) FROM scan_observation") { it.step(); it.getLong(0) } }
        suspend fun add(rows: List<ScanObservationRow>) = store.assetTransaction {
            usePrepared("INSERT INTO scan_observation(generationId,documentId,parentDocumentId,mimeType,displayName,sizeBytes,lastModifiedMillis,flags,referenceNameKey,referenceKeyVersion) VALUES (?,?,?,?,?,?,?,?,?,?)") { statement ->
                for (row in rows) {
                    statement.bindText(1, row.generationId); statement.bindText(2, row.documentId)
                    if (row.parentDocumentId == null) statement.bindNull(3) else statement.bindText(3, row.parentDocumentId)
                    if (row.mimeType == null) statement.bindNull(4) else statement.bindText(4, row.mimeType)
                    statement.bindText(5, requireNotNull(row.displayName)); statement.bindLong(6, 20); statement.bindLong(7, 1); statement.bindLong(8, 0)
                    statement.bindText(9, requireNotNull(ReferenceNameKeys.key(row.displayName))); statement.bindText(10, ReferenceNameKeys.version)
                    statement.step(); statement.reset()
                }
            }
        }
    }

    private suspend fun fixture(block: suspend (Fixture) -> Unit) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "persistence-test-reference-lookup-${UUID.randomUUID()}.db"
        val store = DurableStore.open(context, name)
        try {
            val f = Fixture(store)
            store.assetTransaction {
                execSQL("INSERT INTO library_root VALUES ('root',NULL,'content://example/tree/parent','available',1,'profile','example','parent')")
                execSQL("INSERT INTO scan_generation(generationId,rootId,rootAvailabilityRevision,state,attempt,cleanupRevision) VALUES ('${f.generation}','root',1,'complete_staged',1,0)")
                execSQL("INSERT INTO scan_admission_checkpoint VALUES ('root','${f.generation}',1,1,1,0,'terminal','completed_frontier')")
                execSQL("INSERT INTO scan_publication_receipt VALUES ('root','${f.generation}',1,1)")
                execSQL("INSERT INTO root_reconciliation_provenance VALUES ('root','${f.generation}',1,1,'plan',1)")
                execSQL("INSERT INTO scan_descriptor_observation_state VALUES ('${f.generation}','available')")
                val digest = descriptorObservationEvidenceDigest("descriptor", "parent", null, "set.m3u", 20, 1, 0)
                execSQL("INSERT INTO scan_descriptor_observation VALUES ('${f.generation}','descriptor','$digest','Playlist')")
            }
            f.add(listOf(f.descriptor))
            block(f)
        } finally { store.close(); deleteTestDatabase(context, name) }
    }

    private companion object { const val DIRECTORY = "vnd.android.document/directory" }
}
