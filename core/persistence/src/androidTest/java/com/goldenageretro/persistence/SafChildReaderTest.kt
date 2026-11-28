/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import android.database.Cursor
import android.database.CursorWrapper
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Looper
import android.os.OperationCanceledException
import android.provider.DocumentsContract
import androidx.room.execSQL
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SafChildReaderTest {
    private val tree = Uri.parse("content://fixture/tree/tree-document")

    @Test fun wideDirectoryStreamsIntoRealTransactionsWithoutProviderCallsInsideThem() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "persistence-test-child-reader-${UUID.randomUUID()}.db"
        val store = DurableStore.open(context, name)
        var inTransaction = false
        var calls = 0
        val cursor = CheckedCursor(rows(1_003, DocumentsContract.Document.MIME_TYPE_DIR)) {
            assertFalse("Provider call during writer transaction", inTransaction)
        }
        try {
            store.assetTransaction {
                execSQL("INSERT INTO library_root(rootId, desiredPlatformId, grantUri, availability, " +
                    "availabilityRevision, androidProfile, providerAuthority, treeDocumentId) " +
                    "VALUES ('root', NULL, 'content://fixture/tree/tree-document', 'available', " +
                    "1, 'personal', 'fixture', 'tree-document')")
            }
            val generation = UUID.randomUUID()
            val staging = store.scans()
            assertEquals(ScanStageBeginResult.Staged,
                staging.begin(ScanGenerationRequest(generation, "root", 1, "tree-document", 1)))
            val lease = staging.claim(generation, 1).also {
                assertEquals(ScanFrontierClaimResult.Claimed, it.result)
            }.entries.single()
            val reader = SafChildReader { uri, projection, _ ->
                assertFalse(inTransaction)
                assertFalse(Looper.myLooper() == Looper.getMainLooper())
                assertEquals(Uri.parse("content://fixture/tree/tree-document/document/tree-document/children"), uri)
                assertTrue(SafChildReader.projection().contentEquals(projection))
                calls++
                cursor
            }
            val batches = mutableListOf<Int>()
            val result = reader.read(tree, "tree-document", CancellationSignal()) { batch ->
                assertFalse(cursor.isClosed)
                batches.add(batch.size)
                assertTrue(batch.all { it.sizeBytes == null && it.lastModifiedMillis == null })
                store.assetTransaction {
                    inTransaction = true
                    try {
                        assertEquals(ScanObservationResult.Recorded,
                            ScanStagingTransactions.record(this, generation, lease, batch))
                    } finally {
                        inTransaction = false
                    }
                }
            }
            assertEquals(SafChildReadResult.Complete, result)
            assertEquals(listOf(200, 200, 200, 200, 200, 3), batches)
            assertEquals(1, calls)
            assertTrue(cursor.closed)
            store.assetTransaction {
                usePrepared("SELECT COUNT(*) FROM scan_observation") {
                    assertTrue(it.step()); assertEquals(1_003L, it.getLong(0))
                }
                usePrepared("SELECT COUNT(*) FROM content_set") {
                    assertTrue(it.step()); assertEquals(0L, it.getLong(0))
                }
                usePrepared("SELECT state FROM scan_frontier") {
                    assertTrue(it.step()); assertEquals("leased", it.getText(0))
                }
            }
        } finally {
            store.close()
            deleteTestDatabase(context, name)
        }
    }

    @Test fun maximumLengthMetadataSplitsOnPayloadBoundWithoutTruncation() = runBlocking {
        val parent = "p".repeat(4_096)
        val cursor = MatrixCursor(SafChildReader.projection())
        repeat(100) {
            cursor.addRow(arrayOf("d".repeat(4_096), "m".repeat(512), "n".repeat(4_096), null, null, null))
        }
        val sizes = mutableListOf<Int>()
        val result = SafChildReader { _, _, _ -> cursor }.read(tree, parent, CancellationSignal()) { batch ->
            assertTrue(batch.sumOf(SafChildReader::payloadBytes) <= SafChildReader.MAX_BATCH_PAYLOAD_BYTES)
            assertTrue(batch.all { it.displayName?.length == 4_096 })
            sizes.add(batch.size)
        }
        assertEquals(SafChildReadResult.Complete, result)
        assertEquals(listOf(40, 40, 20), sizes)
        assertTrue(cursor.isClosed)
    }

    @Test fun batchesAreImmutableAndNotClearedBehindConsumer() = runBlocking {
        val retained = mutableListOf<List<ScanObservation>>()
        SafChildReader { _, _, _ -> rows(201) }.read(tree, "parent", CancellationSignal()) { batch ->
            retained.add(batch)
            expectFailure<UnsupportedOperationException> { (batch as MutableList<ScanObservation>).clear() }
        }
        assertEquals(listOf(200, 1), retained.map { it.size })
        assertEquals("document-0", retained.first().first().documentId)
    }

    @Test fun emptyNullAndLoadingHaveDifferentOutcomes() = runBlocking {
        var deliveries = 0
        val empty = CheckedCursor(rows(0))
        assertEquals(SafChildReadResult.Complete,
            SafChildReader { _, _, _ -> empty }.read(tree, "parent", CancellationSignal()) { deliveries++ })
        assertTrue(empty.closed)
        assertEquals(SafChildReadResult.Unavailable,
            SafChildReader { _, _, _ -> null }.read(tree, "parent", CancellationSignal()) { deliveries++ })
        val loading = CheckedCursor(rows(0), loading = { true })
        assertEquals(SafChildReadResult.Loading,
            SafChildReader { _, _, _ -> loading }.read(tree, "parent", CancellationSignal()) { deliveries++ })
        assertEquals(0, deliveries)
        assertTrue(loading.closed)
    }

    @Test fun loadingAfterPartialDeliveryCannotBecomeComplete() = runBlocking {
        var delivered = 0
        val cursor = CheckedCursor(rows(201), loading = { delivered > 0 })
        assertEquals(SafChildReadResult.Loading,
            SafChildReader { _, _, _ -> cursor }.read(tree, "parent", CancellationSignal()) { delivered += it.size })
        assertEquals(200, delivered)
        assertTrue(cursor.closed)
    }

    @Test fun loadingDuringFinalSinkCannotBecomeComplete() = runBlocking {
        var delivered = false
        val cursor = CheckedCursor(rows(1), loading = { delivered })
        assertEquals(SafChildReadResult.Loading,
            SafChildReader { _, _, _ -> cursor }.read(tree, "parent", CancellationSignal()) { delivered = true })
        assertTrue(cursor.closed)
    }

    @Test fun deniedAndBrokenQueriesPropagateInsteadOfEmptySuccess() = runBlocking {
        expectFailure<SecurityException> {
            SafChildReader { _, _, _ -> throw SecurityException("fixture") }
                .read(tree, "parent", CancellationSignal()) { error("No delivery") }
        }
        expectFailure<IllegalStateException> {
            SafChildReader { _, _, _ -> error("fixture") }
                .read(tree, "parent", CancellationSignal()) { error("No delivery") }
        }
    }

    @Test fun providerErrorAndInformationalPartialResultNeverBecomeComplete() = runBlocking {
        for (key in listOf(DocumentsContract.EXTRA_ERROR, DocumentsContract.EXTRA_INFO)) {
            for (afterDelivery in listOf(false, true)) {
                var delivered = 0
                val cursor = object : CheckedCursor(rows(201)) {
                    override fun getExtras(): Bundle = Bundle().apply {
                        if (!afterDelivery || delivered > 0) putString(key, "fixture notice")
                    }
                }
                val reader = SafChildReader { _, _, _ -> cursor }
                if (key == DocumentsContract.EXTRA_ERROR) {
                    expectFailure<IllegalStateException> {
                        reader.read(tree, "parent", CancellationSignal()) { delivered += it.size }
                    }
                } else {
                    assertEquals(SafChildReadResult.ProviderNotice,
                        reader.read(tree, "parent", CancellationSignal()) { delivered += it.size })
                }
                assertEquals(if (afterDelivery) 200 else 0, delivered)
                assertTrue(cursor.closed)
            }
        }
    }

    @Test fun malformedLoadingFlagIsNotDefaultedToComplete() = runBlocking {
        val cursor = object : CheckedCursor(rows(0)) {
            override fun getExtras(): Bundle = Bundle().apply {
                putString(DocumentsContract.EXTRA_LOADING, "true")
            }
        }
        expectFailure<IllegalArgumentException> {
            SafChildReader { _, _, _ -> cursor }.read(tree, "parent", CancellationSignal()) { error("No delivery") }
        }
        assertTrue(cursor.closed)
    }

    @Test fun cursorFailureAfterBatchClosesAndDoesNotComplete() = runBlocking {
        var delivered = 0
        val cursor = object : CheckedCursor(rows(201)) {
            override fun moveToNext(): Boolean {
                if (delivered > 0) error("fixture cursor failure")
                return super.moveToNext()
            }
        }
        expectFailure<IllegalStateException> {
            SafChildReader { _, _, _ -> cursor }.read(tree, "parent", CancellationSignal()) { delivered += it.size }
        }
        assertEquals(200, delivered)
        assertTrue(cursor.closed)
    }

    @Test fun closeFailureCannotReturnComplete() = runBlocking {
        val cursor = object : CheckedCursor(rows(0)) {
            override fun close() { super.close(); error("fixture close failure") }
        }
        expectFailure<IllegalStateException> {
            SafChildReader { _, _, _ -> cursor }.read(tree, "parent", CancellationSignal()) { error("No delivery") }
        }
        assertTrue(cursor.closed)
    }

    @Test fun signalCancellationBeforeQueryAndDuringDeliveryStopsAndCloses() = runBlocking {
        val cancelled = CancellationSignal().apply { cancel() }
        expectFailure<OperationCanceledException> {
            SafChildReader { _, _, _ -> error("Cancelled query must not start") }
                .read(tree, "parent", cancelled) { error("No delivery") }
        }
        val signal = CancellationSignal()
        val cursor = CheckedCursor(rows(201))
        var delivered = 0
        expectFailure<OperationCanceledException> {
            SafChildReader { _, _, _ -> cursor }.read(tree, "parent", signal) { delivered += it.size; signal.cancel() }
        }
        assertEquals(200, delivered)
        assertTrue(cursor.closed)
    }

    @Test fun coroutineCancellationClosesWithoutSwallowingCancellation() {
        val cursor = CheckedCursor(rows(201))
        expectFailure<CancellationException> {
            runBlocking {
                SafChildReader { _, _, _ -> cursor }.read(tree, "parent", CancellationSignal()) {
                    currentCoroutineContext().cancel()
                }
            }
        }
        assertTrue(cursor.closed)
    }

    @Test fun cancellationDuringQueryClosesReturnedCursorOrPreservesCancellationOverNull() = runBlocking {
        for (returnsCursor in listOf(true, false)) {
            val signal = CancellationSignal()
            val cursor = CheckedCursor(rows(1))
            expectFailure<OperationCanceledException> {
                SafChildReader { _, _, _ -> signal.cancel(); if (returnsCursor) cursor else null }
                    .read(tree, "parent", signal) { error("No delivery") }
            }
            assertEquals(returnsCursor, cursor.closed)
            if (!returnsCursor) cursor.close() // The query never transferred ownership of this fixture.
        }
    }

    @Test fun cancellationDuringCloseCannotReturnComplete() = runBlocking {
        val signal = CancellationSignal()
        val cursor = object : CheckedCursor(rows(0)) {
            override fun close() { super.close(); signal.cancel() }
        }
        expectFailure<OperationCanceledException> {
            SafChildReader { _, _, _ -> cursor }.read(tree, "parent", signal) { error("No delivery") }
        }
        assertTrue(cursor.closed)
    }

    @Test fun consumerFailureRemainsAConsumerFailureAndCloses() = runBlocking {
        val cursor = CheckedCursor(rows(1))
        val failure = IllegalStateException("fixture writer failure")
        try {
            SafChildReader { _, _, _ -> cursor }.read(tree, "parent", CancellationSignal()) { throw failure }
            error("Expected writer failure")
        } catch (caught: IllegalStateException) {
            assertTrue(caught === failure)
        }
        assertTrue(cursor.closed)
    }

    @Test fun malformedTypesBoundsAndMissingColumnsFailClosed() = runBlocking {
        val invalidRows = listOf(
            arrayOf<Any?>(null, null, null, null, null, null),
            arrayOf<Any?>("", null, null, null, null, null),
            arrayOf<Any?>("d".repeat(4_097), null, null, null, null, null),
            arrayOf<Any?>("d", null, "n".repeat(4_097), null, null, null),
            arrayOf<Any?>("d", "m".repeat(513), null, null, null, null),
            arrayOf<Any?>("d", null, null, -1L, null, null),
            arrayOf<Any?>("d", null, null, "12", null, null),
            arrayOf<Any?>("d", null, null, null, -1L, null),
            arrayOf<Any?>("d", null, null, null, null, -1L),
        )
        for (row in invalidRows) {
            val cursor = MatrixCursor(SafChildReader.projection()).apply { addRow(row) }
            expectFailure<IllegalArgumentException> {
                SafChildReader { _, _, _ -> cursor }.read(tree, "parent", CancellationSignal()) { error("No delivery") }
            }
            assertTrue(cursor.isClosed)
        }
        val missing = MatrixCursor(arrayOf("unrelated"))
        expectFailure<IllegalArgumentException> {
            SafChildReader { _, _, _ -> missing }.read(tree, "parent", CancellationSignal()) { error("No delivery") }
        }
        assertTrue(missing.isClosed)
    }

    @Test fun invalidTreeAndParentRefuseBeforeQuery() = runBlocking {
        val reader = SafChildReader { _, _, _ -> error("Invalid request must not query") }
        for (uri in listOf("file:///tree/anything", "content://fixture/document/id", "content://fixture/tree/",
            "content://fixture/tree/${"p".repeat(4_097)}")) {
            expectFailure<IllegalArgumentException> {
                reader.read(Uri.parse(uri), "parent", CancellationSignal()) { error("No delivery") }
            }
        }
        expectFailure<IllegalArgumentException> {
            reader.read(tree, "p".repeat(4_097), CancellationSignal()) { error("No delivery") }
        }
    }

    private fun rows(count: Int, mime: String? = null): MatrixCursor = MatrixCursor(SafChildReader.projection()).apply {
        repeat(count) { addRow(arrayOf<Any?>("document-$it", mime, "Name $it", null, null, 0L)) }
    }

    private inline fun <reified T : Throwable> expectFailure(block: () -> Unit) {
        try { block() } catch (failure: Throwable) {
            if (failure is T) return
            throw failure
        }
        throw AssertionError("Expected ${T::class.java.simpleName}")
    }

    private open class CheckedCursor(
        cursor: Cursor,
        private val loading: () -> Boolean = { false },
        private val beforeRead: () -> Unit = {},
    ) : CursorWrapper(cursor) {
        var closed = false
        override fun getColumnIndexOrThrow(name: String): Int { beforeRead(); return super.getColumnIndexOrThrow(name) }
        override fun moveToNext(): Boolean { beforeRead(); return super.moveToNext() }
        override fun getType(column: Int): Int { beforeRead(); return super.getType(column) }
        override fun isNull(column: Int): Boolean { beforeRead(); return super.isNull(column) }
        override fun getString(column: Int): String { beforeRead(); return super.getString(column) }
        override fun getLong(column: Int): Long { beforeRead(); return super.getLong(column) }
        override fun getExtras(): Bundle { beforeRead(); return Bundle().apply { putBoolean(DocumentsContract.EXTRA_LOADING, loading()) } }
        override fun close() { beforeRead(); closed = true; super.close() }
    }
}
