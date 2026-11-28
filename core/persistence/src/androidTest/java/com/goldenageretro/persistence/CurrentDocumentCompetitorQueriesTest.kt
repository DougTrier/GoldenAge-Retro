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
class CurrentDocumentCompetitorQueriesTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var name: String
    private lateinit var store: DurableStore
    private val first = ScanPublicationReceipt("a-root", UUID.fromString("00000000-0000-0000-0000-000000000121"), 1, 1)
    private val second = ScanPublicationReceipt("b-root", UUID.fromString("00000000-0000-0000-0000-000000000122"), 1, 1)

    @Before fun setup() = runBlocking {
        name = "persistence-test-current-document-${UUID.randomUUID()}.db"; store = DurableStore.open(context, name)
        store.assetTransaction {
            for (receipt in listOf(first, second)) {
                execSQL("INSERT INTO library_root(rootId, desiredPlatformId, grantUri, availability, availabilityRevision, androidProfile, providerAuthority, treeDocumentId) VALUES ('${receipt.rootId}', NULL, 'content://fixture/tree/${receipt.rootId}', 'available', 1, 'personal', 'fixture', '${receipt.rootId}')")
                execSQL("INSERT INTO scan_generation(generationId, rootId, rootAvailabilityRevision, state, attempt, cleanupRevision, cleanupCursor) VALUES ('${receipt.generationId}', '${receipt.rootId}', 1, 'complete_staged', 1, 0, NULL)")
                execSQL("INSERT INTO scan_publication_receipt VALUES ('${receipt.rootId}', '${receipt.generationId}', 1, 1)")
                execSQL("INSERT INTO scan_observation(generationId, documentId, parentDocumentId, mimeType, displayName, sizeBytes, lastModifiedMillis, flags) VALUES ('${receipt.generationId}', 'shared-doc', NULL, NULL, NULL, NULL, NULL, NULL)")
            }
        }
    }
    @After fun cleanup() = runBlocking { store.close(); deleteTestDatabase(context, name) }

    @Test fun currentSameDocumentReceiptsAreCanonicalAndUnavailableRootRefuses() = runBlocking {
        val query = CurrentDocumentCompetitorQueries(store, store.snapshot().generation)
        assertEquals(CurrentDocumentCompetitorsResult.Found(CurrentDocumentCompetitors(first, "shared-doc", listOf(first, second))), query.find(first, "shared-doc"))
        store.assetTransaction { execSQL("UPDATE library_root SET availability='permission_lost', availabilityRevision=2 WHERE rootId='b-root'") }
        assertEquals(CurrentDocumentCompetitorsResult.EvidenceIneligible, query.find(first, "shared-doc"))
    }

    @Test fun seventeenthCompetitorRefusesRatherThanReturningPartialCoverage() = runBlocking {
        store.assetTransaction {
            repeat(16) { index ->
                val rootId = "extra-$index"
                val generationId = UUID.nameUUIDFromBytes(rootId.toByteArray())
                execSQL("INSERT INTO library_root(rootId, desiredPlatformId, grantUri, availability, availabilityRevision, androidProfile, providerAuthority, treeDocumentId) VALUES ('$rootId', NULL, 'content://fixture/tree/$rootId', 'available', 1, 'personal', 'fixture', '$rootId')")
                execSQL("INSERT INTO scan_generation(generationId, rootId, rootAvailabilityRevision, state, attempt, cleanupRevision, cleanupCursor) VALUES ('$generationId', '$rootId', 1, 'complete_staged', 1, 0, NULL)")
                execSQL("INSERT INTO scan_publication_receipt VALUES ('$rootId', '$generationId', 1, 1)")
                execSQL("INSERT INTO scan_observation(generationId, documentId, parentDocumentId, mimeType, displayName, sizeBytes, lastModifiedMillis, flags) VALUES ('$generationId', 'shared-doc', NULL, NULL, NULL, NULL, NULL, NULL)")
            }
        }
        val query = CurrentDocumentCompetitorQueries(store, store.snapshot().generation)
        assertEquals(CurrentDocumentCompetitorsResult.CapacityRefused, query.find(first, "shared-doc"))
    }
}
