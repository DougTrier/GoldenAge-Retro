/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.peer

import com.goldenageretro.peer.relay.RelayWriter
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** Controlled transport only: no network, filesystem, service or live endpoint. Every owned thread is joined. */
class RelayWriterTest {
    private class Transport(val fail: IOException? = null, private val abortReleases: Boolean = true) {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val aborted = CountDownLatch(1)
        val aborts = AtomicInteger()
        val writes = CopyOnWriteArrayList<String>()
        val callers = CopyOnWriteArrayList<Thread>()
        val writingThreads = CopyOnWriteArrayList<Thread>()
        val abortingThreads = CopyOnWriteArrayList<Thread>()
        private val calls = AtomicInteger()
        @Volatile private var stopped = false
        fun write(text: String) {
            writingThreads += Thread.currentThread()
            if (calls.incrementAndGet() == 1) {
                entered.countDown()
                // A socket write is not cancelled merely by interrupting its writer.
                while (true) try { release.await(); break } catch (_: InterruptedException) { }
            }
            if (stopped) throw IOException("controlled connection aborted")
            if (fail != null) throw fail
            writes += text
        }
        fun abort() {
            abortingThreads += Thread.currentThread()
            stopped = true
            aborts.incrementAndGet()
            aborted.countDown()
            if (abortReleases) release.countDown()
        }
        fun finish(writer: RelayWriter) {
            release.countDown() // Even a broken queue-lock mutant must not strand this fixture's threads.
            writer.close()
            assertTrue("both owned threads retired", writer.awaitTermination())
            callers.forEach { it.join(1_000); assertFalse("enqueue caller retired", it.isAlive) }
        }
    }

    private fun offer(transport: Transport, writer: RelayWriter, text: String, bulk: Boolean = false): RelayWriter.Offer {
        val result = AtomicReference<RelayWriter.Offer>()
        val failure = AtomicReference<Throwable>()
        val caller = Thread({
            try { result.set(if (bulk) writer.bulk(text) else writer.control(text)) }
            catch (problem: Throwable) { failure.set(problem) }
        }, "relay-writer-test-offer").apply { isDaemon = true }
        transport.callers += caller
        caller.start(); caller.join(500)
        assertFalse("enqueue must not wait on a blocked write or capacity", caller.isAlive)
        failure.get()?.let { throw AssertionError("enqueue failed", it) }
        return checkNotNull(result.get())
    }

    private fun waitFor(what: String, condition: () -> Boolean) {
        val started = System.nanoTime()
        while (!condition()) {
            assertTrue(what, System.nanoTime() - started < TimeUnit.SECONDS.toNanos(2))
            Thread.sleep(5)
        }
    }

    @Test(timeout = 8_000) fun enqueueReturnsDuringAnActiveWriteAndControlWinsTheNextDequeue() {
        val transport = Transport()
        val writer = RelayWriter(transport::write, transport::abort)
        try {
            assertEquals(RelayWriter.Offer.ACCEPTED, offer(transport, writer, "active"))
            assertTrue(transport.entered.await(1, TimeUnit.SECONDS))
            assertEquals(RelayWriter.Offer.ACCEPTED, offer(transport, writer, "bulk", bulk = true))
            assertEquals(RelayWriter.Offer.ACCEPTED, offer(transport, writer, "control"))
            transport.release.countDown()
            waitFor("all frames written") { transport.writes.size == 3 }
            assertEquals(listOf("active", "control", "bulk"), transport.writes.toList())
        } finally { transport.finish(writer) }
    }

    @Test(timeout = 8_000) fun controlAndBulkFrameCapsIncludeTheActiveFrameEvenForEmptyText() {
        val transport = Transport()
        val writer = RelayWriter(transport::write, transport::abort)
        try {
            assertEquals(RelayWriter.Offer.ACCEPTED, offer(transport, writer, ""))
            assertTrue(transport.entered.await(1, TimeUnit.SECONDS))
            repeat(7) { assertEquals(RelayWriter.Offer.ACCEPTED, offer(transport, writer, "")) }
            assertEquals(RelayWriter.Offer.BACKPRESSURE, offer(transport, writer, ""))
            assertEquals(RelayWriter.Offer.ACCEPTED, offer(transport, writer, "", bulk = true))
            assertEquals(RelayWriter.Offer.BACKPRESSURE, offer(transport, writer, "", bulk = true))
            assertEquals(8, writer.state().controlFrames)
            assertEquals(1, writer.state().bulkFrames)
            assertEquals(0, writer.state().retainedUtf8Bytes)
        } finally { transport.finish(writer) }
    }

    @Test(timeout = 8_000) fun theSharedUtf8BudgetChargesActiveAndQueuedControlAndBulk() {
        val transport = Transport()
        val writer = RelayWriter(transport::write, transport::abort)
        try {
            val ascii = "x".repeat(16_384)
            assertEquals(RelayWriter.Offer.ACCEPTED, offer(transport, writer, ascii))
            assertTrue(transport.entered.await(1, TimeUnit.SECONDS))
            repeat(2) { assertEquals(RelayWriter.Offer.ACCEPTED, offer(transport, writer, ascii)) }
            assertEquals(RelayWriter.Offer.ACCEPTED, offer(transport, writer, "é".repeat(8_192), bulk = true))
            assertEquals(65_536, writer.state().retainedUtf8Bytes)
            assertEquals(RelayWriter.Offer.BACKPRESSURE, offer(transport, writer, "a"))
            assertEquals(65_536, writer.state().retainedUtf8Bytes)
        } finally { transport.finish(writer) }
    }

    @Test(timeout = 8_000) fun aFrameUsesEncodedBytesAndMalformedUtf16IsNotSilentlyReplaced() {
        val transport = Transport()
        val writer = RelayWriter(transport::write, transport::abort)
        try {
            assertEquals(RelayWriter.Offer.FRAME_TOO_LARGE, offer(transport, writer, "a".repeat(16_385)))
            assertEquals(RelayWriter.Offer.FRAME_TOO_LARGE, offer(transport, writer, "é".repeat(8_193)))
            assertEquals(RelayWriter.Offer.INVALID_UTF8, offer(transport, writer, "\uD800"))
            assertEquals(0, writer.state().retainedUtf8Bytes)
            assertTrue(transport.writes.isEmpty())
            assertEquals(RelayWriter.Offer.ACCEPTED, offer(transport, writer, "é".repeat(8_192)))
            assertTrue(transport.entered.await(1, TimeUnit.SECONDS))
            assertEquals(16_384, writer.state().retainedUtf8Bytes)
        } finally { transport.finish(writer) }
    }

    @Test(timeout = 8_000) fun writeFailureKeepsItsCauseDropsQueuedFramesAndAbortsOnce() {
        val original = IOException("controlled write refusal")
        val transport = Transport(original)
        val writer = RelayWriter(transport::write, transport::abort)
        try {
            assertEquals(RelayWriter.Offer.ACCEPTED, offer(transport, writer, "active"))
            assertTrue(transport.entered.await(1, TimeUnit.SECONDS))
            assertEquals(RelayWriter.Offer.ACCEPTED, offer(transport, writer, "queued"))
            assertEquals(RelayWriter.Offer.ACCEPTED, offer(transport, writer, "bulk", bulk = true))
            transport.release.countDown()
            assertTrue(transport.aborted.await(1, TimeUnit.SECONDS))
            assertTrue(writer.awaitTermination())
            assertEquals(RelayWriter.FailureKind.WRITE_FAILED, writer.state().failure?.kind)
            assertSame(original, writer.state().failure?.cause)
            assertEquals(0, writer.state().retainedUtf8Bytes)
            assertEquals(0, writer.state().controlFrames)
            assertEquals(0, writer.state().bulkFrames)
            assertTrue(transport.writes.isEmpty())
            assertEquals(1, transport.aborts.get())
            assertEquals(RelayWriter.Offer.CLOSED, offer(transport, writer, "later"))
        } finally { transport.finish(writer) }
    }

    @Test(timeout = 8_000) fun aStalledWriteIsAbortedAtTheProductionTwoSecondDeadline() {
        val transport = Transport()
        val writer = RelayWriter(transport::write, transport::abort)
        try {
            assertEquals(2_000L, RelayWriter.WRITE_TIMEOUT_MS)
            val started = System.nanoTime()
            assertEquals(RelayWriter.Offer.ACCEPTED, offer(transport, writer, "stalled"))
            assertTrue(transport.entered.await(1, TimeUnit.SECONDS))
            assertEquals(RelayWriter.Offer.ACCEPTED, offer(transport, writer, "queued"))
            assertTrue("watchdog abort, not a graceful writer close", transport.aborted.await(4, TimeUnit.SECONDS))
            assertTrue("deadline must not abort an ordinary short write early",
                System.nanoTime() - started >= TimeUnit.MILLISECONDS.toNanos(1_900))
            assertTrue(writer.awaitTermination())
            assertEquals(RelayWriter.FailureKind.WRITE_TIMEOUT, writer.state().failure?.kind)
            assertTrue(transport.writes.isEmpty())
            assertEquals(1, transport.aborts.get())
            assertEquals(RelayWriter.Offer.CLOSED, offer(transport, writer, "later"))
        } finally { transport.finish(writer) }
    }

    @Test(timeout = 8_000) fun closeDropsOnlyQueuedDataAbortsTheActiveWriteAndRejectsLaterOffers() {
        val transport = Transport()
        val writer = RelayWriter(transport::write, transport::abort)
        try {
            assertEquals(RelayWriter.Offer.ACCEPTED, offer(transport, writer, "active"))
            assertTrue(transport.entered.await(1, TimeUnit.SECONDS))
            assertEquals(RelayWriter.Offer.ACCEPTED, offer(transport, writer, "queued"))
            assertEquals(RelayWriter.Offer.ACCEPTED, offer(transport, writer, "bulk", bulk = true))
            writer.close(); writer.close()
            assertTrue(transport.aborted.await(1, TimeUnit.SECONDS))
            assertTrue(writer.awaitTermination())
            assertTrue(writer.state().closed)
            assertEquals(0, writer.state().retainedUtf8Bytes)
            assertEquals(1, transport.aborts.get())
            assertTrue(transport.writes.isEmpty())
            assertEquals(RelayWriter.Offer.CLOSED, offer(transport, writer, "control"))
            assertEquals(RelayWriter.Offer.CLOSED, offer(transport, writer, "bulk", bulk = true))
        } finally { transport.finish(writer) }
    }

    @Test(timeout = 8_000) fun retirementReturnsFalseRatherThanHangingWhenTransportDoesNotUnblock() {
        val transport = Transport(abortReleases = false)
        val writer = RelayWriter(transport::write, transport::abort)
        try {
            assertEquals(RelayWriter.Offer.ACCEPTED, offer(transport, writer, "active"))
            assertTrue(transport.entered.await(1, TimeUnit.SECONDS))
            writer.close()
            assertTrue(transport.aborted.await(1, TimeUnit.SECONDS))
            val started = System.nanoTime()
            assertFalse(writer.awaitTermination(50))
            assertTrue("one bounded join, not an unbounded transport wait", System.nanoTime() - started < TimeUnit.SECONDS.toNanos(1))
            assertEquals(6, writer.state().retainedUtf8Bytes)
            assertEquals(RelayWriter.Offer.CLOSED, offer(transport, writer, "later"))
        } finally { transport.finish(writer) }
    }

    @Test(timeout = 8_000) fun successfulDrainReleasesCapacityAndReusesOneWriterAndOneWatchdog() {
        val transport = Transport()
        val writer = RelayWriter(transport::write, transport::abort)
        try {
            assertEquals(RelayWriter.Offer.ACCEPTED, offer(transport, writer, "first", bulk = true))
            assertTrue(transport.entered.await(1, TimeUnit.SECONDS))
            assertEquals(RelayWriter.Offer.BACKPRESSURE, offer(transport, writer, "blocked", bulk = true))
            transport.release.countDown()
            waitFor("first active frame uncharged") { writer.state().retainedUtf8Bytes == 0 }
            assertEquals(0, writer.state().bulkFrames)
            assertEquals(RelayWriter.Offer.ACCEPTED, offer(transport, writer, "next", bulk = true))
            waitFor("next active frame uncharged") { transport.writes.size == 2 && writer.state().retainedUtf8Bytes == 0 }
            assertEquals(listOf("first", "next"), transport.writes.toList())
            writer.close()
            assertTrue(transport.aborted.await(1, TimeUnit.SECONDS))
            assertTrue(writer.awaitTermination())
            assertEquals(1, transport.writingThreads.distinct().size)
            assertEquals(1, transport.abortingThreads.distinct().size)
            assertFalse(transport.writingThreads.first() === transport.abortingThreads.single())
        } finally { transport.finish(writer) }
    }

    @Test(timeout = 8_000) fun closeDoesNotRunABlockingAbortOnItsCallerAndRetirementStaysBounded() {
        val abortEntered = CountDownLatch(1)
        val abortRelease = CountDownLatch(1)
        val writer = RelayWriter({ error("no frame was submitted") }, {
            abortEntered.countDown()
            while (true) try { abortRelease.await(); break } catch (_: InterruptedException) { }
        })
        val closer = Thread({ writer.close() }, "relay-writer-test-close").apply { isDaemon = true }
        try {
            closer.start(); closer.join(500)
            assertFalse("close must not run arbitrary transport code on its caller", closer.isAlive)
            assertTrue(abortEntered.await(1, TimeUnit.SECONDS))
            val started = System.nanoTime()
            assertFalse(writer.awaitTermination(50))
            assertTrue(System.nanoTime() - started < TimeUnit.SECONDS.toNanos(1))
            assertEquals(RelayWriter.Offer.CLOSED, writer.control("later"))
        } finally {
            abortRelease.countDown()
            closer.join(1_000)
            writer.close()
            assertTrue(writer.awaitTermination())
            assertFalse("close caller retired", closer.isAlive)
        }
    }

    @Test(timeout = 8_000) fun abortFailureIsObservableAndDoesNotKeepAnIdleWriterAlive() {
        val refusal = IOException("controlled abort refusal")
        val writer = RelayWriter({ error("no frame was submitted") }, { throw refusal })
        try {
            writer.close()
            assertTrue(writer.awaitTermination())
            assertEquals(RelayWriter.FailureKind.ABORT_FAILED, writer.state().failure?.kind)
            assertSame(refusal, writer.state().failure?.cause)
            assertSame(refusal, writer.state().abortFailure)
            assertEquals(RelayWriter.Offer.CLOSED, writer.bulk("later"))
        } finally { writer.close(); assertTrue(writer.awaitTermination()) }
    }

    @Test(timeout = 8_000) fun aSecondaryAbortFailureDoesNotEraseTheOriginalWriteFailure() {
        val writeRefusal = IOException("controlled write failure")
        val closeRefusal = IOException("controlled close failure")
        val writer = RelayWriter({ throw writeRefusal }, { throw closeRefusal })
        try {
            assertEquals(RelayWriter.Offer.ACCEPTED, writer.control("first"))
            assertTrue(writer.awaitTermination())
            assertEquals(RelayWriter.FailureKind.WRITE_FAILED, writer.state().failure?.kind)
            assertSame(writeRefusal, writer.state().failure?.cause)
            assertSame(closeRefusal, writer.state().abortFailure)
        } finally { writer.close(); assertTrue(writer.awaitTermination()) }
    }
}
