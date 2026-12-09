/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.peer

import com.goldenageretro.peer.meet.RelayFileCapability
import com.goldenageretro.peer.relay.Bip340
import com.goldenageretro.peer.relay.Json
import com.goldenageretro.peer.relay.NostrEvent
import com.goldenageretro.peer.relay.RelayPool
import com.goldenageretro.peer.relay.RelayWriter
import com.goldenageretro.peer.relay.WebSocket
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.net.URI
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.*
import org.junit.Test

/** Selected-only lifetime integration. Streams are owned fixtures; actual sockets use TestRelay on literal loopback. */
class RelayPoolSelectedTest {
    private val uri = URI("ws://127.0.0.1:18702/") // No socket is opened at this address by stream tests.
    private val key = Bip340.newSecretKey()
    private val fast = RelayPool.Settings(baseBackoffMs = 20, maxBackoffMs = 40, stableMs = 100,
        connectTimeoutMs = 500, idleTimeoutMs = 1_500, pingEveryMs = 50)
    private fun event(text: String = "child") = NostrEvent.signed(key, 1_800_000_000, 20001, emptyList(), text)
    private fun endpoint(value: URI = uri) = checkNotNull(RelayFileCapability.Endpoint.fromLocalPolicy(value, true))
    private fun waitFor(what: String, millis: Long = 2_000, condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(millis)
        while (!condition()) { assertTrue(what, System.nanoTime() < deadline); Thread.sleep(5) }
    }
    private fun live(pool: RelayPool): RelayPool.SelectedHandle {
        waitFor("selected setup completed") { pool.selectedHandle() != null }
        return checkNotNull(pool.selectedHandle())
    }
    private fun pool(streams: Streams, connector: (() -> WebSocket.SelectedConnectResult)? = null,
                     clock: () -> Long = { System.nanoTime() / 1_000_000 }): RelayPool =
        RelayPool(listOf(uri), { _, _ -> }, fast, selectedEndpoint = endpoint(), elapsed = clock,
            selectedConnector = { streams.owner.set(Thread.currentThread()); connector?.invoke() ?: WebSocket.SelectedConnectResult.Ready(streams.socket) })

    /** Single owner thread reads after an independently completed handshake; raw abort is separate from wrapper disposal. */
    private class Streams {
        val owner = AtomicReference<Thread>()
        val rawCalls = AtomicInteger()
        val wrapperCalls = AtomicInteger()
        val outputEntered = CountDownLatch(1)
        val outputRelease = CountDownLatch(1)
        val wrapperEntered = CountDownLatch(1)
        val wrapperRelease = CountDownLatch(1)
        val readerEntered = CountDownLatch(1)
        val callers = CopyOnWriteArrayList<Thread>()
        val closed = CountDownLatch(1)
        @Volatile var blockOutput = false
        @Volatile var blockWrapper = false
        @Volatile var releaseOutputOnAbort = true
        @Volatile var rawFailure: Throwable? = null
        @Volatile var wrapperFailure: Throwable? = null
        @Volatile var writeFailure: Throwable? = null
        @Volatile var armed = false
        private val firstBlockedWrite = AtomicInteger()
        private val bytes = ByteArrayOutputStream()
        private val response = ("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n" +
            "Sec-WebSocket-Accept: s3pPLMBiTxaQ9kYGzzhZRbK+xOo=\r\n\r\n").toByteArray(Charsets.US_ASCII)
        private var position = 0
        private val input = object : InputStream() {
            override fun read(): Int {
                if (position < response.size) return response[position++].toInt() and 255
                readerEntered.countDown()
                awaitUninterruptibly(closed)
                return -1
            }
            override fun read(target: ByteArray, offset: Int, length: Int): Int {
                if (length == 0) return 0
                if (position >= response.size) return read()
                val n = minOf(length, response.size - position)
                System.arraycopy(response, position, target, offset, n); position += n
                return n
            }
        }
        private val output = object : java.io.OutputStream() {
            override fun write(value: Int) = write(byteArrayOf(value.toByte()), 0, 1)
            override fun write(value: ByteArray, offset: Int, length: Int) {
                if (armed) {
                    callers += Thread.currentThread()
                    writeFailure?.let { throw it }
                    if (blockOutput && firstBlockedWrite.incrementAndGet() == 1) {
                        outputEntered.countDown(); awaitUninterruptibly(outputRelease)
                    }
                    if (closed.count == 0L) throw IOException("owned raw transport ended")
                }
                synchronized(bytes) { bytes.write(value, offset, length) }
            }
        }
        val socket = WebSocket.over(input, output, "127.0.0.1", "/", Closeable {
            wrapperCalls.incrementAndGet(); wrapperEntered.countDown()
            if (blockWrapper) awaitUninterruptibly(wrapperRelease)
            wrapperFailure?.let { throw it }
        }, "dGhlIHNhbXBsZSBub25jZQ==", Closeable {
            rawCalls.incrementAndGet(); closed.countDown()
            if (releaseOutputOnAbort) outputRelease.countDown()
            rawFailure?.let { throw it }
        }).also { armed = true }

        fun release() { outputRelease.countDown(); wrapperRelease.countDown() }
        /** Independent masked-frame decoder, including the 126 length used by capacity tests. Ignore an unfinished tail. */
        fun frames(): List<Pair<Int, String>> {
            val raw = synchronized(bytes) { bytes.toByteArray() }
            var at = String(raw, Charsets.ISO_8859_1).indexOf("\r\n\r\n") + 4
            val result = mutableListOf<Pair<Int, String>>()
            while (at + 2 <= raw.size) {
                val opcode = raw[at++].toInt() and 15
                val field = raw[at++].toInt() and 255
                check(field and 128 != 0)
                check(field and 127 != 127)
                var length = field and 127
                if (length == 126) {
                    if (at + 2 > raw.size) break
                    length = ((raw[at++].toInt() and 255) shl 8) or (raw[at++].toInt() and 255)
                }
                if (at + 4 + length > raw.size) break
                val mask = raw.copyOfRange(at, at + 4); at += 4
                val payload = ByteArray(length) { (raw[at + it].toInt() xor mask[it and 3].toInt()).toByte() }
                at += length
                result += opcode to String(payload, Charsets.UTF_8)
            }
            return result
        }
        companion object {
            private fun awaitUninterruptibly(latch: CountDownLatch) {
                var interrupted = false
                while (true) try { latch.await(); break } catch (_: InterruptedException) { interrupted = true }
                if (interrupted) Thread.currentThread().interrupt()
            }
        }
    }

    private fun finish(pool: RelayPool, streams: Streams) {
        streams.release()
        pool.close()
        val status = checkNotNull(pool.awaitSelectedRetirement())
        assertEquals("owned fixture fully retired", RelayPool.SelectedLifetime.RETIRED, status.lifetime)
        streams.owner.get()?.join(500)
        assertFalse("connection thread retired", streams.owner.get()?.isAlive == true)
    }

    @Test(timeout = 8_000) fun nullEndpointPreservesLegacyConnectorAndActualWrittenCount() {
        val streams = Streams()
        val calls = AtomicInteger()
        val pool = RelayPool(listOf(uri), { _, _ -> }, fast, connector = {
            calls.incrementAndGet(); streams.owner.set(Thread.currentThread()); streams.socket
        })
        try {
            waitFor("legacy connected") { pool.status().single().state == RelayPool.State.CONNECTED }
            assertNull(pool.selectedHandle()); assertNull(pool.selectedStatus()); assertNull(pool.awaitSelectedRetirement())
            assertEquals(1, pool.publish(event()))
            assertEquals(1, calls.get())
            assertTrue(streams.callers.any { it === Thread.currentThread() })
        } finally {
            // Legacy close retains its existing graceful path; release the controlled reader independently.
            streams.release(); streams.closed.countDown(); pool.close(); streams.owner.get()?.join(1_000)
            assertFalse(streams.owner.get()?.isAlive == true)
        }
    }

    @Test fun selectedConfigurationRejectsMissingDuplicateAndCanonicalAliasBeforeAnyConnect() {
        val calls = AtomicInteger()
        for (configured in listOf(listOf(URI("ws://127.0.0.1:18703/")), listOf(uri, uri),
            listOf(uri, URI("WS://127.0.0.1:18702")))) {
            try {
                RelayPool(configured, { _, _ -> }, fast, connector = { calls.incrementAndGet(); throw IOException("unexpected") },
                    selectedEndpoint = endpoint(), selectedConnector = { calls.incrementAndGet(); throw IOException("unexpected") })
                fail("invalid selected configuration admitted")
            } catch (_: IllegalArgumentException) { }
        }
        assertEquals(0, calls.get())
    }

    @Test(timeout = 8_000) fun outputClaimPrecedesReplayAndHandleWaitsForActualSetupWrite() {
        val streams = Streams().apply { blockOutput = true }
        val connectorEntered = CountDownLatch(1)
        val connectorRelease = CountDownLatch(1)
        val pool = pool(streams, {
            connectorEntered.countDown(); assertTrue(connectorRelease.await(2, TimeUnit.SECONDS))
            WebSocket.SelectedConnectResult.Ready(streams.socket)
        })
        try {
            assertTrue(connectorEntered.await(1, TimeUnit.SECONDS))
            pool.subscribeFrom("before", emptyMap(), uri) { _, _ -> }
            connectorRelease.countDown()
            assertTrue(streams.outputEntered.await(1, TimeUnit.SECONDS))
            assertNull("setup acceptance is not completion", pool.selectedHandle())
            assertTrue(streams.callers.all { it.name.startsWith("goldenage-relay-writer-") })
            streams.outputRelease.countDown()
            live(pool)
            assertTrue(streams.frames().any { it.first == 1 && (Json.parse(it.second) as List<*>).first() == "REQ" })
        } finally { connectorRelease.countDown(); finish(pool, streams) }
    }

    @Test(timeout = 8_000) fun failedInitialReplayNeverPublishesHandleAndDisposesBeforeRetry() {
        val cause = IOException("controlled initial REQ write failure")
        val streams = Streams().apply { writeFailure = cause }
        val entered = CountDownLatch(1); val release = CountDownLatch(1)
        val retryEntered = CountDownLatch(1); val retryRelease = CountDownLatch(1)
        val pool = RelayPool(listOf(uri), { _, _ -> }, fast, selectedEndpoint = endpoint(), selectedConnector = {
            streams.owner.set(Thread.currentThread()); entered.countDown()
            assertTrue(release.await(2, TimeUnit.SECONDS)); WebSocket.SelectedConnectResult.Ready(streams.socket)
        }, waiter = { retryEntered.countDown(); retryRelease.await(3, TimeUnit.SECONDS) })
        try {
            assertTrue(entered.await(1, TimeUnit.SECONDS))
            pool.subscribeFrom("initial", emptyMap(), uri) { _, _ -> fail("no received event") }
            assertNull(pool.selectedHandle()); release.countDown()
            assertTrue(retryEntered.await(2, TimeUnit.SECONDS))
            val status = pool.selectedStatus()!!
            assertEquals(RelayPool.SelectedLifetime.RETIRED, status.lifetime)
            assertSame(cause, status.originalFailure)
            assertSame(cause, checkNotNull(status.output).failure!!.cause)
            assertEquals(RelayWriter.Disposal.COMPLETE, checkNotNull(status.output).disposal)
            assertNull(pool.selectedHandle()); assertTrue(streams.frames().isEmpty())
            assertEquals(1, streams.rawCalls.get()); assertEquals(1, streams.wrapperCalls.get())
        } finally { release.countDown(); pool.close(); retryRelease.countDown(); finish(pool, streams) }
    }

    @Test(timeout = 8_000) fun selectedPublishReturnsOnlyAfterActualEmissionNotQueueAcceptance() {
        val streams = Streams().apply { blockOutput = true }
        val pool = pool(streams)
        val result = AtomicReference<Int>()
        val failure = AtomicReference<Throwable>()
        val publisher = Thread { try { result.set(pool.publish(event())) } catch (t: Throwable) { failure.set(t) } }.apply { isDaemon = true }
        try {
            live(pool); publisher.start()
            assertTrue(streams.outputEntered.await(1, TimeUnit.SECONDS))
            assertNull(result.get())
            assertTrue(publisher.isAlive)
            streams.outputRelease.countDown(); publisher.join(1_000)
            assertFalse(publisher.isAlive); assertNull(failure.get()); assertEquals(1, result.get())
            assertTrue(streams.callers.all { it.name.startsWith("goldenage-relay-writer-") })
        } finally { streams.release(); publisher.join(1_000); finish(pool, streams) }
    }

    @Test(timeout = 8_000) fun foreignAndRetiredHandlesNeverReachAnotherWriter() {
        val first = Streams(); val second = Streams()
        val a = pool(first); val b = pool(second)
        val child = event()
        try {
            val ha = live(a); val hb = live(b)
            assertEquals(RelayPool.SelectedOffer.UNAVAILABLE, b.offerSelected(ha, child, true))
            assertFalse(b.bulkReady(ha))
            assertEquals(RelayPool.SelectedOffer.ACCEPTED, b.offerSelected(hb, child, true))
            a.close(); assertNull(a.selectedHandle())
            assertEquals(RelayPool.SelectedOffer.UNAVAILABLE, a.offerSelected(ha, child, false))
            assertFalse(a.bulkReady(ha))
            assertTrue(first.frames().none { it.first == 1 })
        } finally { finish(a, first); finish(b, second) }
    }

    @Test(timeout = 8_000) fun bulkReadinessRequiresWorstFrameCapacityNotMerelyFreeBulkSlot() {
        val streams = Streams().apply { blockOutput = true }
        val pool = pool(streams)
        val large = (1..4).map { event("x".repeat(14_000) + it) }
        try {
            val handle = live(pool)
            for (child in large) assertEquals(RelayPool.SelectedOffer.ACCEPTED, pool.offerSelected(handle, child, false))
            assertTrue(streams.outputEntered.await(1, TimeUnit.SECONDS))
            assertFalse("four charged controls leave less than 16KiB", pool.bulkReady(handle))
            assertEquals(RelayPool.SelectedOffer.BACKPRESSURE, pool.offerSelected(handle, event(), true))
            streams.outputRelease.countDown()
            waitFor("capacity released") { pool.bulkReady(handle) }
        } finally { finish(pool, streams) }
    }

    @Test(timeout = 8_000) fun oversizedLocalEventAndTagCountsAreRefusedBeforeSelectedEmission() {
        val streams = Streams(); val pool = pool(streams)
        val tooLarge = event("x".repeat(RelayWriter.MAX_FRAME_BYTES))
        val tooManyTags = NostrEvent.signed(key, 1_800_000_000, 20001,
            List(NostrEvent.MAX_TAGS + 1) { listOf("t", "x") }, "small")
        try {
            val handle = live(pool)
            assertEquals(RelayPool.SelectedOffer.UNAVAILABLE, pool.offerSelected(handle, tooLarge, true))
            assertEquals(RelayPool.SelectedOffer.UNAVAILABLE, pool.offerSelected(handle, tooManyTags, false))
            // A signed event retains its local tag list. Turn it into an over-count guarded list after signing.
            var armed = false
            val outer = object : AbstractList<List<String>>() {
                override val size: Int get() = if (armed) NostrEvent.MAX_TAGS + 1 else 0
                override fun get(index: Int): List<String> = throw AssertionError("over-count outer list traversed: $index")
            }
            val guardedOuter = NostrEvent.signed(key, 1_800_000_000, 20001, outer, "small")
            armed = true
            assertEquals(RelayPool.SelectedOffer.UNAVAILABLE, pool.offerSelected(handle, guardedOuter, false))
            val inner = mutableListOf<List<String>>()
            val guardedInner = NostrEvent.signed(key, 1_800_000_000, 20001, inner, "small")
            inner.add(object : AbstractList<String>() {
                override val size: Int get() = NostrEvent.MAX_TAG_VALUES + 1
                override fun get(index: Int): String = throw AssertionError("over-count inner list traversed: $index")
            })
            assertEquals(RelayPool.SelectedOffer.UNAVAILABLE, pool.offerSelected(handle, guardedInner, false))
            // Cheap character admission is not encoded-byte admission: escapes can still exceed the writer's cap.
            assertEquals(RelayPool.SelectedOffer.UNAVAILABLE, pool.offerSelected(handle, event("\u0001".repeat(3_000)), false))
            assertTrue(streams.frames().none { it.first == 1 })
            assertTrue(pool.bulkReady(handle))
            assertEquals(RelayPool.SelectedOffer.ACCEPTED, pool.offerSelected(handle, event("bounded"), true))
            waitFor("valid later selected event") { streams.frames().any { it.first == 1 } }
        } finally { finish(pool, streams) }
    }

    @Test(timeout = 8_000) fun knownFailedConnectBacksOffButOpaqueFailureQuarantinesWithoutRetry() {
        val streams = Streams()
        val original = IOException("owned upgrade refused")
        val attempts = AtomicInteger(); val waits = CopyOnWriteArrayList<Long>()
        val pool = RelayPool(listOf(uri), { _, _ -> }, fast, selectedEndpoint = endpoint(), waiter = { waits += it },
            selectedConnector = {
                streams.owner.set(Thread.currentThread())
                if (attempts.incrementAndGet() == 1) WebSocket.SelectedConnectResult.Failure(original, true, true)
                else WebSocket.SelectedConnectResult.Ready(streams.socket)
            })
        try {
            live(pool); assertEquals(2, attempts.get()); assertEquals(1, waits.size)
            assertFalse(pool.selectedStatus()!!.quarantined)
        } finally { finish(pool, streams) }
        val opaque = IOException("opaque connector ownership")
        val unknownCalls = AtomicInteger()
        val unknown = RelayPool(listOf(uri), { _, _ -> }, fast, selectedEndpoint = endpoint(), waiter = { },
            selectedConnector = { unknownCalls.incrementAndGet(); throw opaque })
        try {
            waitFor("opaque connector quarantined") { unknown.selectedStatus()?.lifetime == RelayPool.SelectedLifetime.UNKNOWN }
            assertSame(opaque, unknown.selectedStatus()!!.originalFailure)
            assertTrue(unknown.selectedStatus()!!.quarantined)
            assertNull(unknown.selectedHandle())
            Thread.sleep(100); assertEquals(1, unknownCalls.get())
        } finally { unknown.close(); assertEquals(RelayPool.SelectedLifetime.UNKNOWN, unknown.awaitSelectedRetirement()!!.lifetime) }
    }

    @Test(timeout = 8_000) fun failedConnectRetainsBothCleanupFailuresInsteadOfReplacingOriginal() {
        val original = IOException("connect"); val raw = IOException("raw"); val wrapper = IOException("wrapper")
        val outcome = WebSocket.failedSelectedConnect(original, Closeable { throw raw }, Closeable { throw wrapper })
        val calls = AtomicInteger()
        val pool = RelayPool(listOf(uri), { _, _ -> }, fast, selectedEndpoint = endpoint(), waiter = { },
            selectedConnector = { calls.incrementAndGet(); outcome })
        try {
            waitFor("failed cleanup quarantined") { pool.selectedStatus()?.lifetime == RelayPool.SelectedLifetime.UNKNOWN }
            val status = pool.selectedStatus()!!
            assertSame(original, status.originalFailure); assertSame(raw, status.cleanupFailure)
            assertSame(outcome, status.connectFailure); assertSame(wrapper, checkNotNull(status.connectFailure).wrapperCleanupFailure)
            assertEquals(2, checkNotNull(status.connectFailure).retainedResourceCount)
            Thread.sleep(50); assertEquals(1, calls.get())
        } finally { pool.close() }
    }

    @Test(timeout = 8_000) fun requiredPingerRejectionRetiresReaderWriterAndPingerBeforeRetry() {
        val children = (1..8).map { event("control $it") }
        val beforeThreads = Thread.getAllStackTraces().keys.toSet()
        val streams = Streams().apply { blockOutput = true }
        val retryEntered = CountDownLatch(1); val retryRelease = CountDownLatch(1)
        val pool = RelayPool(listOf(uri), { _, _ -> }, fast.copy(pingEveryMs = 500), selectedEndpoint = endpoint(),
            selectedConnector = { streams.owner.set(Thread.currentThread()); WebSocket.SelectedConnectResult.Ready(streams.socket) },
            waiter = { retryEntered.countDown(); retryRelease.await(3, TimeUnit.SECONDS) })
        try {
            val handle = live(pool)
            fun ownedPingers() = Thread.getAllStackTraces().keys.filter {
                it !in beforeThreads && it.name == "selected relay ping 127.0.0.1"
            }
            waitFor("this selected pinger started") { ownedPingers().size == 1 }
            val pinger = ownedPingers().single()
            for (child in children) assertEquals(RelayPool.SelectedOffer.ACCEPTED, pool.offerSelected(handle, child, false))
            assertTrue(streams.outputEntered.await(1, TimeUnit.SECONDS))
            assertTrue(retryEntered.await(2, TimeUnit.SECONDS))
            val status = pool.selectedStatus()!!
            assertEquals(RelayPool.SelectedLifetime.RETIRED, status.lifetime)
            assertEquals(RelayWriter.FailureKind.CONTROL_REJECTED, checkNotNull(status.output).failure!!.kind)
            assertFalse("the captured owned pinger actually retired", pinger.isAlive)
            assertEquals(RelayWriter.Disposal.COMPLETE, checkNotNull(status.output).disposal)
            assertEquals(1, streams.rawCalls.get()); assertEquals(1, streams.wrapperCalls.get())
            assertNull(pool.selectedHandle())
        } finally { pool.close(); retryRelease.countDown(); finish(pool, streams) }
    }

    @Test(timeout = 8_000) fun aFactoryReturningAnotherLiveOwnersSocketIsQuarantinedWithoutAbortingThatOwner() {
        val streams = Streams(); val first = pool(streams)
        var second: RelayPool? = null
        try {
            val firstHandle = live(first)
            val duplicate = RelayPool(listOf(uri), { _, _ -> }, fast, selectedEndpoint = endpoint(),
                selectedConnector = { WebSocket.SelectedConnectResult.Ready(streams.socket) })
            second = duplicate
            waitFor("duplicate owner quarantined") { duplicate.selectedStatus()?.lifetime == RelayPool.SelectedLifetime.UNKNOWN }
            assertEquals(RelayPool.SelectedStage.CLAIM, duplicate.selectedStatus()!!.stage)
            assertNull(duplicate.selectedHandle()); assertEquals(0, streams.rawCalls.get())
            assertSame(firstHandle, first.selectedHandle())
            assertEquals(RelayPool.SelectedOffer.ACCEPTED, first.offerSelected(firstHandle, event("still live"), false))
            waitFor("first owner remains functional") { streams.frames().any { it.first == 1 } }
        } finally { second?.close(); finish(first, streams) }
    }

    @Test(timeout = 10_000) fun stopDuringConnectorFencesLateReadyAndReclaimsWithoutPublishingOrRetrying() {
        val streams = Streams(); val entered = CountDownLatch(1); val release = CountDownLatch(1)
        val calls = AtomicInteger()
        val pool = pool(streams, {
            calls.incrementAndGet(); entered.countDown(); assertTrue(release.await(5, TimeUnit.SECONDS))
            WebSocket.SelectedConnectResult.Ready(streams.socket)
        })
        try {
            assertTrue(entered.await(1, TimeUnit.SECONDS)); pool.close()
            val started = System.nanoTime()
            val observed = pool.awaitSelectedRetirement()!!
            assertEquals(RelayPool.SelectedLifetime.UNKNOWN, observed.lifetime)
            assertTrue(observed.quarantined)
            assertTrue("single Stop observer budget", System.nanoTime() - started < TimeUnit.MILLISECONDS.toNanos(2_800))
            assertNull(pool.selectedHandle()); assertEquals(0, streams.rawCalls.get())
            release.countDown()
            waitFor("late socket reclaimed", 3_000) {
                pool.selectedStatus()?.lifetime == RelayPool.SelectedLifetime.RETIRED &&
                    streams.owner.get()?.isAlive != true
            }
            assertTrue(pool.selectedStatus()!!.quarantined)
            assertEquals(1, streams.rawCalls.get()); assertEquals(1, streams.wrapperCalls.get())
            assertTrue(streams.frames().isEmpty()); assertEquals(1, calls.get())
        } finally { release.countDown(); finish(pool, streams) }
    }

    @Test(timeout = 8_000) fun wrapperStillOwnedAfterObserverTimeoutAndLateRetirementKeepsQuarantine() {
        val streams = Streams().apply { blockWrapper = true }
        val calls = AtomicInteger()
        val pool = pool(streams, { calls.incrementAndGet(); WebSocket.SelectedConnectResult.Ready(streams.socket) })
        try {
            live(pool); pool.close()
            assertTrue(streams.wrapperEntered.await(1, TimeUnit.SECONDS))
            val status = pool.awaitSelectedRetirement(100)!!
            assertEquals(RelayPool.SelectedLifetime.UNKNOWN, status.lifetime)
            assertEquals(RelayPool.SelectedStage.WRAPPER, status.stage)
            assertEquals(1, streams.rawCalls.get()); assertEquals(1, streams.wrapperCalls.get())
            assertTrue(streams.owner.get().isAlive); assertTrue(status.quarantined)
            streams.wrapperRelease.countDown()
            waitFor("late wrapper returned") {
                pool.selectedStatus()?.lifetime == RelayPool.SelectedLifetime.RETIRED &&
                    streams.owner.get()?.isAlive != true
            }
            assertTrue(pool.selectedStatus()!!.quarantined); assertEquals(1, calls.get())
        } finally { finish(pool, streams) }
    }

    @Test(timeout = 8_000) fun rawFailureRemainsUnknownAndDoesNotInvokeWrapperDisposal() {
        val cause = IOException("raw abort failed")
        val streams = Streams().apply { rawFailure = cause }
        val pool = pool(streams)
        try {
            live(pool); pool.close()
            val status = pool.awaitSelectedRetirement()!!
            assertEquals(RelayPool.SelectedLifetime.UNKNOWN, status.lifetime)
            assertEquals(RelayPool.SelectedStage.RAW_ABORT, status.stage)
            assertSame(cause, status.cleanupFailure)
            assertEquals(1, streams.rawCalls.get()); assertEquals(0, streams.wrapperCalls.get())
        } finally {
            streams.release(); pool.close(); streams.owner.get()?.join(1_000)
            assertFalse(streams.owner.get()?.isAlive == true)
        }
    }

    @Test(timeout = 8_000) fun wrapperFailureIsSeparateFromSuccessfulRawAbortAndNeverReconnects() {
        val cause = IOException("wrapper disposal failed")
        val streams = Streams().apply { wrapperFailure = cause }
        val calls = AtomicInteger()
        val pool = pool(streams, { calls.incrementAndGet(); WebSocket.SelectedConnectResult.Ready(streams.socket) })
        try {
            live(pool); pool.close()
            val status = pool.awaitSelectedRetirement()!!
            assertEquals(RelayPool.SelectedLifetime.UNKNOWN, status.lifetime)
            assertEquals(RelayPool.SelectedStage.WRAPPER, status.stage)
            assertSame(cause, status.cleanupFailure)
            assertTrue(checkNotNull(status.output).rawAbortSucceeded)
            assertSame(cause, checkNotNull(status.output).disposalFailure)
            assertEquals(1, calls.get())
        } finally { streams.release(); pool.close(); streams.owner.get()?.join(1_000); assertFalse(streams.owner.get()?.isAlive == true) }
    }

    @Test(timeout = 8_000) fun interruptedObserverStillAttemptsCleanupAndRestoresInterruptFlag() {
        val streams = Streams().apply { blockWrapper = true }
        val pool = pool(streams)
        val observed = AtomicReference<RelayPool.SelectedStatus>()
        val restored = AtomicReference<Boolean>()
        val observer = Thread {
            Thread.currentThread().interrupt()
            observed.set(pool.awaitSelectedRetirement(1_000))
            restored.set(Thread.currentThread().isInterrupted)
        }.apply { isDaemon = true }
        try {
            live(pool); pool.close(); assertTrue(streams.wrapperEntered.await(1, TimeUnit.SECONDS))
            observer.start(); streams.wrapperRelease.countDown(); observer.join(1_500)
            assertFalse(observer.isAlive)
            assertEquals(RelayPool.SelectedLifetime.RETIRED, observed.get().lifetime)
            assertTrue(observed.get().interrupted); assertEquals(true, restored.get())
            assertEquals(1, streams.rawCalls.get()); assertEquals(1, streams.wrapperCalls.get())
        } finally { streams.release(); observer.join(1_000); finish(pool, streams) }
    }

    @Test(timeout = 8_000) fun interruptedOwnerJoinStillRetiresPingerAndDisposesOnThatOwner() {
        val streams = Streams().apply { blockOutput = true; releaseOutputOnAbort = false }
        val pool = pool(streams)
        try {
            val handle = live(pool)
            assertEquals(RelayPool.SelectedOffer.ACCEPTED, pool.offerSelected(handle, event(), false))
            assertTrue(streams.outputEntered.await(1, TimeUnit.SECONDS))
            pool.close()
            waitFor("raw abort wakes reader while output remains active") { streams.rawCalls.get() == 1 }
            waitFor("connection owner joined writer") { streams.owner.get().state == Thread.State.TIMED_WAITING }
            streams.owner.get().interrupt()
            // Keep the active emitter gated long enough for the join's interrupt path to run.
            waitFor("owner consumed join interruption") { !streams.owner.get().isInterrupted }
            streams.outputRelease.countDown()
            val status = pool.awaitSelectedRetirement()!!
            assertEquals(RelayPool.SelectedLifetime.RETIRED, status.lifetime)
            assertTrue(status.interrupted)
            assertEquals(1, streams.wrapperCalls.get())
        } finally { finish(pool, streams) }
    }

    @Test(timeout = 8_000) fun wrapperRestoredInterruptIsObservableAndCannotBeginAnotherAttempt() {
        val streams = Streams().apply { blockWrapper = true }
        val calls = AtomicInteger()
        val pool = pool(streams, { calls.incrementAndGet(); WebSocket.SelectedConnectResult.Ready(streams.socket) })
        try {
            live(pool); pool.close(); assertTrue(streams.wrapperEntered.await(1, TimeUnit.SECONDS))
            streams.owner.get().interrupt()
            streams.wrapperRelease.countDown()
            val status = pool.awaitSelectedRetirement()!!
            assertEquals(RelayPool.SelectedLifetime.RETIRED, status.lifetime)
            assertTrue(status.interrupted)
            assertEquals(1, calls.get()); assertEquals(1, streams.wrapperCalls.get())
        } finally { finish(pool, streams) }
    }

    @Test(timeout = 10_000) fun selectedRetirementStartsBeforeAnUnselectedGracefulCloseCanBlock() {
        val selected = Streams(); val legacy = Streams().apply { blockOutput = true }
        val other = URI("ws://127.0.0.1:18703/")
        val pool = RelayPool(listOf(other, uri), { _, _ -> }, fast, selectedEndpoint = endpoint(),
            connector = { legacy.owner.set(Thread.currentThread()); legacy.socket },
            selectedConnector = { selected.owner.set(Thread.currentThread()); WebSocket.SelectedConnectResult.Ready(selected.socket) })
        val closeFailure = AtomicReference<Throwable>()
        val closer = Thread { try { pool.close() } catch (t: Throwable) { closeFailure.set(t) } }.apply { isDaemon = true }
        try {
            live(pool); waitFor("unselected connected") { pool.status().all { it.state == RelayPool.State.CONNECTED } }
            closer.start(); assertTrue(legacy.outputEntered.await(1, TimeUnit.SECONDS))
            assertTrue("whole-pool legacy close remains an explicitly unbounded boundary", closer.isAlive)
            assertNull(pool.selectedHandle())
            assertEquals(RelayPool.SelectedLifetime.RETIRED, pool.awaitSelectedRetirement()!!.lifetime)
            assertEquals(1, selected.rawCalls.get()); assertEquals(1, selected.wrapperCalls.get())
            legacy.release(); closer.join(1_000); assertFalse(closer.isAlive); assertNull(closeFailure.get())
        } finally {
            selected.release(); legacy.release(); legacy.closed.countDown()
            closer.join(1_000); finish(pool, selected); legacy.owner.get()?.join(1_000)
            assertFalse(legacy.owner.get()?.isAlive == true)
        }
    }

    @Test(timeout = 10_000) fun queuedBulkUsesEmitterStartNotEnqueueAndTwoChildrenShareSpacing() {
        val streams = Streams().apply { blockOutput = true }
        val clock = AtomicLong(0)
        val pool = pool(streams, clock = { clock.get() })
        val control = event("control"); val childA = event("A"); val childB = event("B")
        try {
            val handle = live(pool)
            assertEquals(RelayPool.SelectedOffer.ACCEPTED, pool.offerSelected(handle, control, false))
            assertTrue(streams.outputEntered.await(1, TimeUnit.SECONDS))
            assertEquals(RelayPool.SelectedOffer.ACCEPTED, pool.offerSelected(handle, childA, true))
            clock.set(1_500) // Queue delay alone does not earn the next packet.
            assertFalse(pool.bulkReady(handle))
            streams.outputRelease.countDown()
            waitFor("first bulk actually emitted") { streams.frames().count { it.first == 1 } == 2 }
            assertFalse(pool.bulkReady(handle))
            clock.set(2_499); assertFalse(pool.bulkReady(handle))
            clock.set(2_500); waitFor("shared emitter slot ready") { pool.bulkReady(handle) }
            assertEquals(RelayPool.SelectedOffer.ACCEPTED, pool.offerSelected(handle, childB, true))
            waitFor("second child emitted") { streams.frames().count { it.first == 1 } == 3 }
            assertFalse(pool.bulkReady(handle))
        } finally { finish(pool, streams) }
    }
}
