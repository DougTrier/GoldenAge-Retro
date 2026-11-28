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
import android.os.CancellationSignal
import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.io.IOException
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DescriptorProviderLifetimeTest {
    @Test fun mainCallerKeepsProviderOperationAndFinalStreamCloseOffMain() = runBlocking {
        val closes = AtomicInteger()
        val watcherEnded = CountDownLatch(1)
        val lifetime = ForegroundProviderLifetime { try { awaitCancellation() } finally { watcherEnded.countDown() } }
        val result = withContext(Dispatchers.Main) {
            lifetime.run {
                assertFalse(Looper.myLooper() == Looper.getMainLooper())
                register(object : ByteArrayInputStream(byteArrayOf()) {
                    override fun close() {
                        assertFalse(Looper.myLooper() == Looper.getMainLooper())
                        closes.incrementAndGet()
                        super.close()
                    }
                })
                42
            }
        }
        assertEquals(42, result)
        assertEquals(1, closes.get())
        assertEquals(0L, watcherEnded.count)
    }

    @Test fun expiredBeforeDispatchMakesNoProviderCall() = runBlocking {
        val f = Fixture()
        assertEquals(DescriptorReaderStreamBindingResult.DeadlineExceeded, f.authority { }.bind(f.request))
        assertEquals(0, f.opens.get()); assertEquals(0, f.queries.get())
    }

    @Test fun cancelClosesBlockedReadExactlyOnceAndDiscardsLateBytes() = runBlocking {
        val f = Fixture(); val entered = CountDownLatch(1); val release = CountDownLatch(1); val closes = AtomicInteger()
        f.open = { object : ByteArrayInputStream(f.data) {
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                entered.countDown(); check(release.await(5, TimeUnit.SECONDS)); return super.read(buffer, offset, length)
            }
            override fun close() { closes.incrementAndGet(); release.countDown(); super.close() }
        } }
        val pending = async(Dispatchers.IO) { f.authority().bind(f.request) }
        try { assertTrue(entered.await(2, TimeUnit.SECONDS)); pending.cancel() }
        finally { withContext(NonCancellable) { pending.join() }; release.countDown() }
        assertEquals(1, closes.get()); assertEquals(1, f.opens.get()); assertEquals(1, f.queries.get())
    }

    @Test fun lateOpenIsClosedOnReturnAndCancellationKeepsOwnershipUntilThen() = runBlocking {
        val f = Fixture(); val entered = CountDownLatch(1); val release = CountDownLatch(1); val signalled = CountDownLatch(1); val closes = AtomicInteger()
        f.open = { signal ->
            signal.setOnCancelListener { signalled.countDown() }; entered.countDown(); check(release.await(5, TimeUnit.SECONDS))
            object : ByteArrayInputStream(f.data) { override fun close() { closes.incrementAndGet(); super.close() } }
        }
        val pending = async(Dispatchers.IO) { f.authority().bind(f.request) }
        try {
            assertTrue(entered.await(2, TimeUnit.SECONDS)); pending.cancel()
            assertTrue(signalled.await(1, TimeUnit.SECONDS)); assertFalse(pending.isCompleted); assertEquals(0, closes.get())
        } finally { release.countDown(); withContext(NonCancellable) { pending.join() } }
        assertEquals(1, closes.get()); assertEquals(1, f.opens.get())
    }

    @Test fun deadlineSignalsHeldQueryButWaitsForItsLateReturn() = runBlocking {
        val f = Fixture(); val deadline = CompletableDeferred<Unit>()
        val entered = CountDownLatch(1); val release = CountDownLatch(1); val signalled = CountDownLatch(1)
        f.query = { signal -> signal.setOnCancelListener { signalled.countDown() }; entered.countDown(); check(release.await(5, TimeUnit.SECONDS)); f.descriptor }
        val pending = async(Dispatchers.IO) { f.authority { deadline.await() }.bind(f.request) }
        try {
            assertTrue(entered.await(2, TimeUnit.SECONDS)); deadline.complete(Unit)
            assertTrue(signalled.await(1, TimeUnit.SECONDS)); assertFalse(pending.isCompleted)
        } finally { release.countDown() }
        assertEquals(DescriptorReaderStreamBindingResult.DeadlineExceeded, pending.await()); assertEquals(0, f.opens.get())
    }

    @Test fun normalCompletionClosesOnceStopsWatcherAndCloseFailureCannotYieldParsedData() = runBlocking {
        for (failClose in listOf(false, true)) {
            val f = Fixture(); val watcherEnded = CountDownLatch(1); val closes = AtomicInteger()
            f.open = { object : ByteArrayInputStream(f.data) {
                override fun close() { closes.incrementAndGet(); if (failClose) throw IOException("Fixture close failure"); super.close() }
            } }
            val result = f.authority { try { awaitCancellation() } finally { watcherEnded.countDown() } }.bind(f.request)
            if (failClose) assertEquals(DescriptorReaderStreamBindingResult.ResourceCloseFailed, result)
            else assertTrue(result is DescriptorReaderStreamBindingResult.ReaderResult)
            assertEquals(1, closes.get()); assertEquals(0L, watcherEnded.count)
        }
    }

    @Test fun originalCancellationSignalsHeldQueryButDoesNotReturnBeforeProviderQuiescence() = runBlocking {
        val f = Fixture()
        val entered = CountDownLatch(1); val release = CountDownLatch(1); val signalled = CountDownLatch(1)
        f.query = { signal ->
            signal.setOnCancelListener { signalled.countDown() }
            entered.countDown(); check(release.await(5, TimeUnit.SECONDS)); f.descriptor
        }
        val pending = async(Dispatchers.IO) { f.authority().bind(f.request) }
        try {
            assertTrue(entered.await(2, TimeUnit.SECONDS))
            pending.cancel()
            assertTrue("Cancellation must reach the provider while its query is held", signalled.await(1, TimeUnit.SECONDS))
            assertFalse("Operation must remain draining until provider returns", pending.isCompleted)
        } finally { release.countDown(); withContext(NonCancellable) { pending.join() } }
        assertEquals(0, f.opens.get())
    }

    @Test fun containmentUsesThePersistedTreeForBothRootAndTarget() = runBlocking {
        val f = Fixture()
        f.requireScopedRoot = true
        val result = f.authority().bind(f.request)
        assertTrue(result.toString(), result is DescriptorReaderStreamBindingResult.ReaderResult)
        assertEquals("content://fixture/tree/root/document/root", f.rootUri.toString())
        assertEquals("content://fixture/tree/root/document/entry", f.documentUri.toString())
        assertEquals(1, f.opens.get())
    }

    private class Fixture {
        val receipt = ScanPublicationReceipt("root", UUID.randomUUID(), 1, 1)
        val data = "game.bin\n".toByteArray()
        val descriptor = ScanObservationRow(receipt.generationId.toString(), "entry", "folder", "text/plain", "game.m3u", data.size.toLong(), 1, 0)
        val member = descriptor.copy(documentId = "bin", displayName = "game.bin", sizeBytes = 4096)
        val request = DescriptorReaderAndroidAuthorityRequest(receipt, null, "entry")
        val opens = AtomicInteger()
        val queries = AtomicInteger()
        var requireScopedRoot = false
        var rootUri: Uri? = null
        var documentUri: Uri? = null
        var query: (CancellationSignal) -> ScanObservationRow? = { descriptor }
        var open: (CancellationSignal) -> InputStream? = { ByteArrayInputStream(data) }
        fun authority(waitForDeadline: suspend () -> Unit = { delay(30_000) }) = DescriptorReaderAndroidAuthority(
            object : DescriptorReaderAndroidAuthoritySnapshots {
                override suspend fun current(request: DescriptorReaderAndroidAuthorityRequest) = DescriptorReaderAndroidAuthoritySnapshotResult.Current(
                    DescriptorReaderAndroidAuthoritySnapshot(DescriptorReaderAndroidRoot(Uri.parse("content://fixture/tree/root"), "0", "fixture", "root"),
                        DescriptorReadRequest(receipt, "entry", ByteArray(0), listOf(descriptor)), DescriptorReaderStreamFence(receipt, null)))
            }, object : DescriptorReaderAndroidDocumentCalls {
                override fun hasPersistedRead(treeUri: Uri) = treeUri.toString() == "content://fixture/tree/root"
                override fun isChildDocument(rootDocumentUri: Uri, documentUri: Uri): Boolean {
                    rootUri = rootDocumentUri; this@Fixture.documentUri = documentUri
                    return !requireScopedRoot || rootDocumentUri.toString() == "content://fixture/tree/root/document/root"
                }
                override fun currentDescriptor(documentUri: Uri, expected: ScanObservationRow, cancellation: CancellationSignal): ScanObservationRow? {
                    queries.incrementAndGet(); return query(cancellation)
                }
                override fun openDescriptor(documentUri: Uri, cancellation: CancellationSignal): InputStream? { opens.incrementAndGet(); return open(cancellation) }
            }, { "0" }, DescriptorReaderStreamBinding { 0L },
            lifetimeFactory = { ForegroundProviderLifetime(waitForDeadline) },
        ) { DescriptorObservationReferenceLookupResult.Graph(listOf(descriptor, member), 2) }
    }
}
