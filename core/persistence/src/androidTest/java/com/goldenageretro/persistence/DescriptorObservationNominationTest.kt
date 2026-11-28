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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DescriptorObservationNominationTest {
    private val generation = UUID.fromString("00000000-0000-0000-0000-000000000271")
    private val receipt = ScanPublicationReceipt("root", generation, 1, 1)
    private val provenance = RootReconciliationProvenance("root", generation, 1, 1, "plan", 1)

    @Test fun currentReadIsOneRowAndNeverMutatesStore() = runBlocking {
        withStore { store ->
            seed(store); val source = StoreDescriptorObservationNominations.forStore(store)
            val result = source.current(request()) as DescriptorObservationNominationResult.Current
            assertEquals("playlist", result.observation.documentId)
            store.assetTransaction {
                assertEquals(1L, count("SELECT COUNT(*) FROM scan_descriptor_observation"))
                assertEquals(2L, count("SELECT COUNT(*) FROM scan_observation"))
            }
        }
    }

    @Test fun missingChangedOverflowAndDigestMismatchAreFinite() = runBlocking {
        withStore { store ->
            seed(store); val source = StoreDescriptorObservationNominations.forStore(store)
            assertEquals(DescriptorObservationNominationResult.Missing, source.current(request().copy(documentId = "missing")))
            store.assetTransaction { execSQL("UPDATE scan_descriptor_observation SET evidenceDigest='changed' WHERE documentId='playlist'") }
            assertEquals(DescriptorObservationNominationResult.Changed, source.current(request()))
        }
        withStore { store ->
            seed(store); val source = StoreDescriptorObservationNominations.forStore(store)
            store.assetTransaction { execSQL("UPDATE scan_descriptor_observation SET grammar='Gdi' WHERE documentId='playlist'") }
            assertEquals(DescriptorObservationNominationResult.Changed, source.current(request()))
        }
        withStore { store ->
            seed(store); val source = StoreDescriptorObservationNominations.forStore(store)
            store.assetTransaction { execSQL("UPDATE scan_descriptor_observation_state SET state='overflowed' WHERE generationId='$generation'") }
            assertEquals(DescriptorObservationNominationResult.Ineligible, source.current(request()))
        }
    }

    @Test fun rootAndProvenanceDriftAreChangedWithoutReadSideEffects() = runBlocking {
        withStore { store ->
            seed(store); val source = StoreDescriptorObservationNominations.forStore(store)
            store.assetTransaction { execSQL("UPDATE library_root SET availabilityRevision=2 WHERE rootId='root'") }
            assertEquals(DescriptorObservationNominationResult.Changed, source.current(request()))
        }
        withStore { store ->
            seed(store); val source = StoreDescriptorObservationNominations.forStore(store)
            store.assetTransaction { execSQL("UPDATE root_reconciliation_provenance SET planDigest='other' WHERE rootId='root'") }
            assertEquals(DescriptorObservationNominationResult.Changed, source.current(request()))
        }
    }

    @Test fun cancellationBeforeReadIsFiniteAndLeavesEvidenceUntouched() = runBlocking {
        withStore { store ->
            seed(store)
            val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
            val source = StoreDescriptorObservationNominations.forStoreWithCheckpoint(store, store.snapshot().generation) {
                entered.complete(Unit); release.await(); throw CancellationException("controlled")
            }
            val pending = async { source.current(request()) }
            entered.await(); release.complete(Unit)
            assertEquals(DescriptorObservationNominationResult.Cancelled, pending.await())
            store.assetTransaction {
                assertEquals(1L, count("SELECT COUNT(*) FROM scan_descriptor_observation"))
                assertEquals(2L, count("SELECT COUNT(*) FROM scan_observation"))
            }
        }
    }

    private fun request() = DescriptorObservationNominationRequest(receipt, provenance, "playlist")
    private suspend fun withStore(block: suspend (DurableStore) -> Unit) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "persistence-test-descriptor-nomination-${UUID.randomUUID()}.db"; val store = DurableStore.open(context, name)
        try { block(store) } finally { store.close(); deleteTestDatabase(context, name) }
    }
    private suspend fun seed(store: DurableStore) = store.assetTransaction {
        execSQL("INSERT INTO library_root VALUES ('root', NULL, 'content://example/tree/root', 'available', 1, 'profile', 'example', 'root')")
        execSQL("INSERT INTO scan_generation(generationId, rootId, rootAvailabilityRevision, state, attempt, cleanupRevision, cleanupCursor) VALUES ('$generation', 'root', 1, 'complete_staged', 1, 0, NULL)")
        execSQL("INSERT INTO scan_frontier VALUES ('$generation', 'folder', NULL, 0, 'complete', NULL)")
        execSQL("INSERT INTO scan_admission_checkpoint VALUES ('root', '$generation', 1, 1, 1, 0, 'terminal', 'completed_frontier')")
        execSQL("INSERT INTO scan_publication_receipt VALUES ('root', '$generation', 1, 1)")
        execSQL("INSERT INTO root_reconciliation_provenance VALUES ('root', '$generation', 1, 1, 'plan', 1)")
        execSQL("INSERT INTO scan_observation(generationId, documentId, parentDocumentId, mimeType, displayName, sizeBytes, lastModifiedMillis, flags) VALUES ('$generation', 'folder', NULL, 'vnd.android.document/directory', 'library', NULL, NULL, NULL)")
        execSQL("INSERT INTO scan_observation(generationId, documentId, parentDocumentId, mimeType, displayName, sizeBytes, lastModifiedMillis, flags) VALUES ('$generation', 'playlist', 'folder', 'audio/x-mpegurl', 'collection.m3u', 14, 1, 0)")
        val digest = descriptorObservationEvidenceDigest("playlist", "folder", "audio/x-mpegurl", "collection.m3u", 14, 1, 0)
        execSQL("INSERT INTO scan_descriptor_observation_state VALUES ('$generation', 'available')")
        usePrepared("INSERT INTO scan_descriptor_observation VALUES (?, ?, ?, ?)") { it.bindText(1, generation.toString()); it.bindText(2, "playlist"); it.bindText(3, digest); it.bindText(4, "Playlist"); it.step() }
    }
    private suspend fun androidx.room.PooledConnection.count(sql: String): Long = usePrepared(sql) { check(it.step()); it.getLong(0) }
}
