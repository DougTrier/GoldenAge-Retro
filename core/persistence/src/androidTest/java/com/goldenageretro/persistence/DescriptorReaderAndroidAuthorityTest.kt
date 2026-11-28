/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import android.net.Uri
import android.content.ContentProvider
import android.content.ContentResolver
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.os.CancellationSignal
import androidx.room.execSQL
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DescriptorReaderAndroidAuthorityTest {
    private val generation = UUID.fromString("00000000-0000-0000-0000-000000000262")
    private val receipt = ScanPublicationReceipt("root", generation, 1, 1)
    private val provenance = RootReconciliationProvenance("root", generation, 1, 1, "plan", 1)
    private val bytes = "discs/one.cue\n".toByteArray()

    @Test fun concreteResolverReadsTheOnlyRowAndClosesEveryCursor() {
        val expected = snapshot().readerRequest.observations.single { it.documentId == "playlist" }
        var rowCount = 1
        var lastCursor: MatrixCursor? = null
        val provider = object : ContentProvider() {
            override fun onCreate() = true
            override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
                selectionArgs: Array<out String>?, sortOrder: String?): Cursor =
                MatrixCursor(requireNotNull(projection)).also { cursor ->
                    repeat(rowCount) {
                        cursor.addRow(arrayOf<Any?>(expected.documentId, expected.mimeType, expected.displayName,
                            expected.sizeBytes, expected.lastModifiedMillis, expected.flags))
                    }
                    lastCursor = cursor
                }
            override fun getType(uri: Uri): String? = null
            override fun insert(uri: Uri, values: ContentValues?): Uri? = error("Read-only fixture")
            override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = error("Read-only fixture")
            override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = error("Read-only fixture")
        }
        val calls = AndroidDescriptorReaderAndroidDocumentCalls(ContentResolver.wrap(provider))
        val uri = Uri.parse("content://example/document/playlist")
        assertEquals(expected, calls.currentDescriptor(uri, expected, CancellationSignal()))
        assertTrue(requireNotNull(lastCursor).isClosed)
        for (count in listOf(0, 2)) {
            rowCount = count
            assertEquals(null, calls.currentDescriptor(uri, expected, CancellationSignal()))
            assertTrue(requireNotNull(lastCursor).isClosed)
        }
    }

    @Test fun exactPersistedTreeMetadataAndOneDescriptorOpenReachThePureReader() = runBlocking {
        val source = SnapshotSource(snapshot())
        val calls = Calls(snapshot().readerRequest.observations.single { it.documentId == "playlist" })
        val result = authority(source, calls).bind(request())

        assertTrue((result as DescriptorReaderStreamBindingResult.ReaderResult).result is DescriptorRelationshipReadResult.Parsed)
        assertEquals(3, source.reads)
        assertEquals(2, calls.queries)
        assertEquals(1, calls.opens)
        assertEquals("content://example/tree/root/document/playlist", calls.lastDocumentUri.toString())
    }

    @Test fun missingGrantOrWrongProfileRefusesBeforeAnyDescriptorOpen() = runBlocking {
        val noGrant = Calls(snapshot().readerRequest.observations.single { it.documentId == "playlist" }).also { it.persisted = false }
        assertEquals(DescriptorReaderStreamBindingResult.DescriptorMetadataChanged, authority(SnapshotSource(snapshot()), noGrant).bind(request()))
        assertEquals(0, noGrant.opens)

        val wrongProfile = Calls(snapshot().readerRequest.observations.single { it.documentId == "playlist" })
        assertEquals(DescriptorReaderStreamBindingResult.DescriptorMetadataChanged,
            authority(SnapshotSource(snapshot()), wrongProfile, "other").bind(request()))
        assertEquals(0, wrongProfile.opens)
    }

    @Test fun postreadSnapshotOrMetadataChangeIsFiniteAndDoesNotRetryTheProvider() = runBlocking {
        val changedSnapshot = SnapshotSource(snapshot()).also { it.changedAfter = 2 }
        val calls = Calls(snapshot().readerRequest.observations.single { it.documentId == "playlist" })
        assertEquals(DescriptorReaderStreamBindingResult.DurableFenceChanged, authority(changedSnapshot, calls).bind(request()))
        assertEquals(1, calls.opens)

        val metadata = Calls(snapshot().readerRequest.observations.single { it.documentId == "playlist" }).also { it.current = it.current!!.copy(lastModifiedMillis = 2) }
        assertEquals(DescriptorReaderStreamBindingResult.DescriptorMetadataChanged, authority(SnapshotSource(snapshot()), metadata).bind(request()))
        assertEquals(0, metadata.opens)
    }

    @Test fun storeSnapshotReadsOnlyOneExactCompleteReceiptProvenanceAndObservationSet() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "persistence-test-descriptor-snapshot-${UUID.randomUUID()}.db"
        val store = DurableStore.open(context, name)
        try {
            val owner = store.snapshot().generation
            store.assetTransaction {
                execSQL("INSERT INTO library_root VALUES ('root', NULL, 'content://example/tree/root', 'available', 1, 'android-user-1', 'example', 'root')")
                execSQL("INSERT INTO scan_generation(generationId, rootId, rootAvailabilityRevision, state, attempt, cleanupRevision, cleanupCursor) VALUES ('$generation', 'root', 1, 'complete_staged', 1, 0, NULL)")
                execSQL("INSERT INTO scan_frontier VALUES ('$generation', 'folder', NULL, 0, 'complete', NULL)")
                execSQL("INSERT INTO scan_admission_checkpoint VALUES ('root', '$generation', 1, 1, 1, 0, 'terminal', 'completed_frontier')")
                execSQL("INSERT INTO scan_publication_receipt VALUES ('root', '$generation', 1, 1)")
                execSQL("INSERT INTO root_reconciliation_provenance VALUES ('root', '$generation', 1, 1, 'plan', 1)")
                execSQL("INSERT INTO scan_observation(generationId, documentId, parentDocumentId, mimeType, displayName, sizeBytes, lastModifiedMillis, flags) VALUES ('$generation', 'playlist', 'folder', 'audio/x-mpegurl', 'collection.m3u', ${bytes.size}, 1, 0)")
                execSQL("INSERT INTO scan_descriptor_observation_state VALUES ('$generation','available')")
                val digest = descriptorObservationEvidenceDigest("playlist", "folder", "audio/x-mpegurl", "collection.m3u", bytes.size.toLong(), 1, 0)
                execSQL("INSERT INTO scan_descriptor_observation VALUES ('$generation','playlist','$digest','Playlist')")
                execSQL("INSERT INTO scan_observation(generationId, documentId, parentDocumentId, mimeType, displayName, sizeBytes, lastModifiedMillis, flags) VALUES ('$generation', 'folder', NULL, 'vnd.android.document/directory', 'library', NULL, NULL, NULL)")
            }
            val source = StoreDescriptorReaderAndroidAuthoritySnapshots(store, owner)
            val result = source.current(request()) as DescriptorReaderAndroidAuthoritySnapshotResult.Current
            assertEquals(listOf("playlist"), result.snapshot.readerRequest.observations.map { it.documentId })
            store.assetTransaction { execSQL("UPDATE library_root SET availabilityRevision = 2 WHERE rootId = 'root'") }
            assertEquals(DescriptorReaderAndroidAuthoritySnapshotResult.Changed, source.current(request()))
        } finally {
            store.close(); deleteTestDatabase(context, name)
        }
    }

    private fun request() = DescriptorReaderAndroidAuthorityRequest(receipt, provenance, "playlist")

    private fun authority(source: SnapshotSource, calls: Calls, profile: String = "android-user-1") =
        DescriptorReaderAndroidAuthority(source, calls, { profile }, DescriptorReaderStreamBinding { 0L }) {
            DescriptorObservationReferenceLookupResult.Graph(graph(), 2)
        }

    private fun graph() = listOf(
            ScanObservationRow(generation.toString(), "folder", null, "vnd.android.document/directory", "library", null, null, null),
            ScanObservationRow(generation.toString(), "playlist", "folder", "audio/x-mpegurl", "collection.m3u", bytes.size.toLong(), 1, 0),
            ScanObservationRow(generation.toString(), "discs", "folder", "vnd.android.document/directory", "discs", null, null, null),
            ScanObservationRow(generation.toString(), "disc-one", "discs", null, "one.cue", 20, 1, 0),
        )

    private fun snapshot(): DescriptorReaderAndroidAuthoritySnapshot {
        return DescriptorReaderAndroidAuthoritySnapshot(
            DescriptorReaderAndroidRoot(Uri.parse("content://example/tree/root"), "android-user-1", "example", "root"),
            DescriptorReadRequest(receipt, "playlist", ByteArray(0), graph().filter { it.documentId == "playlist" }),
            DescriptorReaderStreamFence(receipt, provenance),
        )
    }

    private class SnapshotSource(private val snapshot: DescriptorReaderAndroidAuthoritySnapshot) : DescriptorReaderAndroidAuthoritySnapshots {
        var reads = 0
        var changedAfter: Int? = null
        override suspend fun current(request: DescriptorReaderAndroidAuthorityRequest): DescriptorReaderAndroidAuthoritySnapshotResult {
            reads++
            return if (changedAfter != null && reads > changedAfter!!) DescriptorReaderAndroidAuthoritySnapshotResult.Changed
            else DescriptorReaderAndroidAuthoritySnapshotResult.Current(snapshot)
        }
    }

    private class Calls(expected: ScanObservationRow) : DescriptorReaderAndroidDocumentCalls {
        var persisted = true
        var current: ScanObservationRow? = expected
        var queries = 0
        var opens = 0
        lateinit var lastDocumentUri: Uri
        override fun hasPersistedRead(treeUri: Uri): Boolean = persisted
        override fun isChildDocument(rootDocumentUri: Uri, documentUri: Uri): Boolean = true
        override fun currentDescriptor(documentUri: Uri, expected: ScanObservationRow, cancellation: CancellationSignal): ScanObservationRow? {
            queries++
            lastDocumentUri = documentUri
            return current
        }
        override fun openDescriptor(documentUri: Uri, cancellation: CancellationSignal): InputStream? {
            opens++
            lastDocumentUri = documentUri
            return ByteArrayInputStream("discs/one.cue\n".toByteArray())
        }
    }
}
