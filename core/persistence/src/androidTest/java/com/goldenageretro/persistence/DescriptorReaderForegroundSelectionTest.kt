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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DescriptorReaderForegroundSelectionTest {
    private val generation = UUID.fromString("00000000-0000-0000-0000-000000000264")
    private val receipt = ScanPublicationReceipt("root", generation, 1, 1)
    private val provenance = RootReconciliationProvenance("root", generation, 1, 1, "plan", 1)

    @Test fun exactCurrentSelectionIsReadOnlyAndCarriesOnlyTheFrozenCallerRequest() = runBlocking {
        withStore { store ->
            seed(store)
            val selections = StoreDescriptorReaderForegroundSelections.forStore(store)
            val before = observations(store)

            val result = selections.select(request()) as DescriptorReaderForegroundSelectionResult.Selected

            assertEquals(request(), result.request.authorityRequest)
            assertEquals(receipt, result.request.readerRequest.receipt)
            assertEquals("playlist", result.request.readerRequest.descriptorDocumentId)
            assertTrue(result.request.readerRequest.bytes.isEmpty())
            assertEquals(listOf("playlist"), result.request.readerRequest.observations.map { it.documentId })
            assertEquals(before, observations(store))
        }
    }

    @Test fun missingAndChangedEvidenceRefuseWhileLargeGenerationsSelectOnlyTheExactDescriptor() = runBlocking {
        withStore { store ->
            seed(store)
            val selections = StoreDescriptorReaderForegroundSelections.forStore(store)
            assertEquals(DescriptorReaderForegroundSelectionResult.Missing,
                selections.select(request().copy(descriptorDocumentId = "missing")))

            store.assetTransaction { execSQL("UPDATE library_root SET availabilityRevision = 2 WHERE rootId = 'root'") }
            assertEquals(DescriptorReaderForegroundSelectionResult.Changed, selections.select(request()))
        }
        withStore { store ->
            seed(store, extras = 8_320)
            val selections = StoreDescriptorReaderForegroundSelections.forStore(store)
            val before = observations(store)

            val selected = selections.select(request()) as DescriptorReaderForegroundSelectionResult.Selected
            assertEquals(listOf("playlist"), selected.request.readerRequest.observations.map { it.documentId })
            assertEquals(before, observations(store))
        }
    }

    private fun request() = DescriptorReaderAndroidAuthorityRequest(receipt, provenance, "playlist")

    private suspend fun withStore(block: suspend (DurableStore) -> Unit) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "persistence-test-descriptor-selection-${UUID.randomUUID()}.db"
        val store = DurableStore.open(context, name)
        try {
            block(store)
        } finally {
            store.close()
            deleteTestDatabase(context, name)
        }
    }

    private suspend fun seed(store: DurableStore, extras: Int = 0) {
        store.assetTransaction {
            execSQL("INSERT INTO library_root VALUES ('root', NULL, 'content://example/tree/root', 'available', 1, 'android-user-1', 'example', 'root')")
            execSQL("INSERT INTO scan_generation(generationId, rootId, rootAvailabilityRevision, state, attempt, cleanupRevision, cleanupCursor) VALUES ('$generation', 'root', 1, 'complete_staged', 1, 0, NULL)")
            execSQL("INSERT INTO scan_frontier VALUES ('$generation', 'folder', NULL, 0, 'complete', NULL)")
            execSQL("INSERT INTO scan_admission_checkpoint VALUES ('root', '$generation', 1, 1, 1, 0, 'terminal', 'completed_frontier')")
            execSQL("INSERT INTO scan_publication_receipt VALUES ('root', '$generation', 1, 1)")
            execSQL("INSERT INTO root_reconciliation_provenance VALUES ('root', '$generation', 1, 1, 'plan', 1)")
            execSQL("INSERT INTO scan_observation(generationId, documentId, parentDocumentId, mimeType, displayName, sizeBytes, lastModifiedMillis, flags) VALUES ('$generation', 'folder', NULL, 'vnd.android.document/directory', 'library', NULL, NULL, NULL)")
            execSQL("INSERT INTO scan_observation(generationId, documentId, parentDocumentId, mimeType, displayName, sizeBytes, lastModifiedMillis, flags) VALUES ('$generation', 'playlist', 'folder', 'audio/x-mpegurl', 'collection.m3u', 14, 1, 0)")
            execSQL("INSERT INTO scan_descriptor_observation_state VALUES ('$generation','available')")
            val digest = descriptorObservationEvidenceDigest("playlist", "folder", "audio/x-mpegurl", "collection.m3u", 14, 1, 0)
            execSQL("INSERT INTO scan_descriptor_observation VALUES ('$generation','playlist','$digest','Playlist')")
            repeat(extras) { index ->
                execSQL("INSERT INTO scan_observation(generationId, documentId, parentDocumentId, mimeType, displayName, sizeBytes, lastModifiedMillis, flags) VALUES ('$generation', 'extra-$index', 'folder', NULL, 'extra-$index', NULL, NULL, NULL)")
            }
        }
    }

    private suspend fun observations(store: DurableStore): Long = store.assetTransaction {
        usePrepared("SELECT COUNT(*) FROM scan_observation") { cursor ->
            check(cursor.step())
            cursor.getLong(0)
        }
    }
}
