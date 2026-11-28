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
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.*
import org.junit.Test

/** Additive702V2 admission/failure controls; immutable33 plus armed race2 bodies are separate obligations. */
class RelayPoolSelectedControlTest {
    private val uri = URI("ws://127.0.0.1:18702/") // Streams only: no network operation at this URI.
    private val key = Bip340.newSecretKey()
    private val settings = RelayPool.Settings(baseBackoffMs = 20, maxBackoffMs = 40, stableMs = 100,
        connectTimeoutMs = 500, idleTimeoutMs = 2_000, pingEveryMs = 10_000)
    private fun endpoint(value: URI = uri) = checkNotNull(RelayFileCapability.Endpoint.fromLocalPolicy(value, true))
    private fun event(text: String, kind: Int = 20001) = NostrEvent.signed(key, 1_800_000_000, kind, emptyList(), text)
    private fun waitFor(what: String, condition: () -> Boolean) {
        val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
        while (!condition()) { assertTrue(what, System.nanoTime() < until); Thread.sleep(5) }
    }
    private fun live(pool: RelayPool): RelayPool.SelectedHandle {
        waitFor("selected setup ready") { pool.selectedHandle() != null }
        return checkNotNull(pool.selectedHandle())
    }
    private fun refusal(action: () -> Unit): Throwable {
        try { action() } catch (problem: Throwable) { return problem }
        throw AssertionError("expected local argument refusal")
    }
    private fun requests(streams: Streams) = streams.frames().filter { it.first == 1 }.map { Json.parse(it.second) as List<*> }
        .filter { it.firstOrNull() == "REQ" }
    private fun finish(pool: RelayPool, vararg streams: Streams) {
        streams.forEach { it.release() }; pool.close()
        assertEquals(RelayPool.SelectedLifetime.RETIRED, pool.awaitSelectedRetirement()!!.lifetime)
        streams.forEach { it.owner.get()?.join(500); assertFalse(it.owner.get()?.isAlive == true) }
    }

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

    @Test(timeout = 10_000) fun partialCloseAcceptedThenReqRefusedRetiresOwnerAndReplaysDesiredReplacement() {
        val controls = (1..7).map { event("pending$it") }
        val first = Streams(); val second = Streams()
        val attempts = AtomicInteger(); val ref = AtomicReference<RelayPool>()
        val retired = AtomicReference<RelayPool.SelectedStatus>()
        val retryEntered = CountDownLatch(1); val retryRelease = CountDownLatch(1)
        val pool = RelayPool(listOf(uri), { _, _ -> }, settings, selectedEndpoint = endpoint(), selectedConnector = {
            val streams = if (attempts.incrementAndGet() == 1) first else second
            streams.owner.set(Thread.currentThread()); WebSocket.SelectedConnectResult.Ready(streams.socket)
        }, onRetry = { _, _, _ ->
            retired.set(ref.get().selectedStatus()); retryEntered.countDown()
            check(retryRelease.await(3, TimeUnit.SECONDS))
        })
        ref.set(pool)
        try {
            val old = live(pool)
            pool.subscribeFrom("slot", mapOf("kinds" to listOf(20001)), uri) { _, _ -> }
            first.blockOutput = true
            for (control in controls) assertEquals(RelayPool.SelectedOffer.ACCEPTED, pool.offerSelected(old, control, false))
            assertTrue(first.outputEntered.await(1, TimeUnit.SECONDS))
            //7 charged controls + accepted CLOSE =8. The required replacement REQ must be refused, not silently lost.
            pool.subscribeFrom("slot", mapOf("kinds" to listOf(20002)), uri) { _, _ -> }
            assertTrue(retryEntered.await(1, TimeUnit.SECONDS))
            val status = retired.get()
            assertEquals(RelayPool.SelectedLifetime.RETIRED, status.lifetime)
            assertEquals(RelayWriter.FailureKind.CONTROL_REJECTED, checkNotNull(status.output).failure!!.kind)
            assertEquals(1, first.rawCalls.get()); assertEquals(1, first.wrapperCalls.get())
            assertNull(pool.selectedHandle())
            retryRelease.countDown()
            waitFor("fresh desired-state reconnect") { pool.selectedHandle()?.generation?.let { it > old.generation } == true }
            assertEquals(1, requests(second).size)
            val req = requests(second).single()
            val filter = req[2] as Map<*, *>
            assertEquals(listOf(20002L), filter["kinds"])
            assertEquals(2, attempts.get())
            assertEquals(RelayPool.SelectedOffer.UNAVAILABLE, pool.offerSelected(old, event("stale"), false))
        } finally { retryRelease.countDown(); finish(pool, first, second) }
    }

    @Test(timeout = 10_000) fun requiredCompletionFailureKeepsDesiredRegistrationForKnownCleanupReconnect() {
        val cause = IOException("controlled required REQ failure")
        val first = Streams(); val second = Streams()
        val attempts = AtomicInteger(); val ref = AtomicReference<RelayPool>()
        val retired = AtomicReference<RelayPool.SelectedStatus>()
        val retryEntered = CountDownLatch(1); val retryRelease = CountDownLatch(1)
        val pool = RelayPool(listOf(uri), { _, _ -> }, settings, selectedEndpoint = endpoint(), selectedConnector = {
            val streams = if (attempts.incrementAndGet() == 1) first else second
            streams.owner.set(Thread.currentThread()); WebSocket.SelectedConnectResult.Ready(streams.socket)
        }, onRetry = { _, _, _ -> retired.set(ref.get().selectedStatus()); retryEntered.countDown(); check(retryRelease.await(3, TimeUnit.SECONDS)) })
        ref.set(pool)
        try {
            val old = live(pool); first.writeFailure = cause
            // Unit API retains desired state and swallows network unavailability, rather than reporting accepted-as-written.
            pool.subscribeFrom("desired", mapOf("kinds" to listOf(20002)), uri) { _, _ -> }
            assertTrue(retryEntered.await(1, TimeUnit.SECONDS))
            assertSame(cause, checkNotNull(retired.get().output).failure!!.cause)
            assertEquals(RelayPool.SelectedLifetime.RETIRED, retired.get().lifetime)
            retryRelease.countDown()
            waitFor("new owner replays desired registration") { pool.selectedHandle()?.generation?.let { it > old.generation } == true }
            assertEquals(1, requests(second).size)
            assertEquals("desired", requests(second).single()[1]); assertEquals(2, attempts.get())
        } finally { retryRelease.countDown(); finish(pool, first, second) }
    }

    @Test(timeout = 10_000) fun invalidLocalControlFailsBeforeMapMutationOrAnyCloseEnqueue() {
        val first = Streams(); val second = Streams(); val attempts = AtomicInteger()
        val pool = RelayPool(listOf(uri), { _, _ -> }, settings, selectedEndpoint = endpoint(), selectedConnector = {
            val streams = if (attempts.incrementAndGet() == 1) first else second
            streams.owner.set(Thread.currentThread()); WebSocket.SelectedConnectResult.Ready(streams.socket)
        })
        try {
            val old = live(pool)
            pool.subscribeFrom("slot", mapOf("kinds" to listOf(20001)), uri) { _, _ -> }
            assertTrue(refusal { pool.subscribeFrom("slot", mapOf("#t" to listOf("\uD800")), uri) { _, _ -> } } is IllegalArgumentException)
            assertTrue(refusal { pool.subscribeFrom("slot", mapOf("#t" to listOf("x".repeat(20_000))), uri) { _, _ -> } } is IllegalArgumentException)
            val cycle = mutableListOf<Any?>(); cycle.add(cycle)
            assertTrue(refusal { pool.subscribeFrom("slot", mapOf("#t" to cycle), uri) { _, _ -> } } is IllegalArgumentException)
            val huge = object : AbstractList<String>() {
                override val size: Int get() = Json.MAX_ITEMS + 1
                override fun get(index: Int): String = throw AssertionError("oversized selected filter traversed: $index")
            }
            assertTrue(refusal { pool.subscribeFrom("slot", mapOf("#t" to huge), uri) { _, _ -> } } is IllegalArgumentException)
            assertEquals(1, requests(first).size)
            assertTrue(first.frames().none { it.first == 1 && (Json.parse(it.second) as List<*>).firstOrNull() == "CLOSE" })
            assertSame(old, pool.selectedHandle())
            pool.networkChanged()
            waitFor("original desired filter survived invalid replacement") { pool.selectedHandle()?.generation?.let { it > old.generation } == true }
            assertEquals(1, requests(second).size)
            assertEquals(listOf(20001L), (requests(second).single()[2] as Map<*, *>)["kinds"])
        } finally { finish(pool, first, second) }
    }

    @Test(timeout = 10_000) fun offlineInvalidControlCannotEnterDesiredMapBeforeOwnedConnectorReturns() {
        val streams = Streams(); val entered = CountDownLatch(1); val release = CountDownLatch(1)
        val pool = RelayPool(listOf(uri), { _, _ -> }, settings, selectedEndpoint = endpoint(), selectedConnector = {
            streams.owner.set(Thread.currentThread()); entered.countDown()
            check(release.await(3, TimeUnit.SECONDS)); WebSocket.SelectedConnectResult.Ready(streams.socket)
        })
        try {
            assertTrue(entered.await(1, TimeUnit.SECONDS))
            assertTrue(refusal { pool.subscribeFrom("invalid", mapOf("#t" to listOf("\uD800")), uri) { _, _ -> } } is IllegalArgumentException)
            pool.subscribeFrom("valid", mapOf("kinds" to listOf(20001)), uri) { _, _ -> }
            release.countDown(); live(pool)
            assertEquals(listOf("valid"), requests(streams).map { it[1] })
        } finally { release.countDown(); finish(pool, streams) }
    }

    @Test(timeout = 12_000) fun reentrantSelectedCallbackRegistrationFailsBeforeMutationAndDoesNotWait() {
        val relay = TestRelay(); val ref = AtomicReference<RelayPool>()
        val callbacks = AtomicInteger(); val errors = CopyOnWriteArrayList<Throwable>()
        val unexpected = AtomicInteger()
        val pool = RelayPool(listOf(relay.uri), { _, _ -> }, settings.copy(pingEveryMs = 50), selectedEndpoint = endpoint(relay.uri))
        ref.set(pool)
        try {
            live(pool)
            pool.subscribeFrom("slot", mapOf("kinds" to listOf(20001)), relay.uri) { _, _ ->
                errors += refusal { ref.get().unsubscribe("slot") }
                errors += refusal { ref.get().subscribeFrom("slot", mapOf("kinds" to listOf(20002)), relay.uri) { _, _ -> unexpected.incrementAndGet() } }
                errors += refusal { ref.get().subscribeFrom("new", emptyMap(), relay.uri) { _, _ -> unexpected.incrementAndGet() } }
                val poison = object : AbstractMap<String, Any?>() {
                    override val entries: Set<Map.Entry<String, Any?>> get() = throw AssertionError("reentrant filter traversed before guard")
                }
                errors += refusal { ref.get().subscribeFrom("poison", poison, relay.uri) { _, _ -> unexpected.incrementAndGet() } }
                callbacks.incrementAndGet()
            }
            waitFor("initial selected REQ") { "slot" in relay.requests }
            relay.unsolicited("slot", event("first callback").toMap())
            waitFor("first prompt callback") { callbacks.get() == 1 }
            relay.unsolicited("slot", event("second callback").toMap())
            waitFor("old registration still authorizes second callback") { callbacks.get() == 2 }
            assertEquals(8, errors.size); assertTrue(errors.all { it is IllegalStateException })
            assertEquals(0, unexpected.get()); assertTrue(relay.closeRequests.isEmpty())
            val old = live(pool); pool.networkChanged()
            waitFor("reconnected owner") { pool.selectedHandle()?.generation?.let { it > old.generation } == true }
            val fence = event("callback map fence", 29999); assertEquals(1, pool.publish(fence))
            waitFor("server read all replay frames") { relay.stored.any { it["id"] == fence.id } }
            assertEquals(listOf("slot", "slot"), relay.requests.toList())
        } finally {
            pool.close(); assertEquals(RelayPool.SelectedLifetime.RETIRED, pool.awaitSelectedRetirement()!!.lifetime)
            relay.close(); assertTrue(relay.awaitOwnedThreads())
        }
    }

    @Test(timeout = 10_000) fun alreadyRetiredObserverReportsAndRestoresPreexistingInterruptWithoutAwaiting() {
        val streams = Streams()
        val pool = RelayPool(listOf(uri), { _, _ -> }, settings, selectedEndpoint = endpoint(), selectedConnector = {
            streams.owner.set(Thread.currentThread()); WebSocket.SelectedConnectResult.Ready(streams.socket)
        })
        val status = AtomicReference<RelayPool.SelectedStatus>(); val restored = AtomicReference<Boolean>()
        val observer = Thread {
            Thread.currentThread().interrupt()
            status.set(pool.awaitSelectedRetirement(0)); restored.set(Thread.currentThread().isInterrupted)
        }.apply { isDaemon = true }
        try {
            live(pool); pool.close()
            assertEquals(RelayPool.SelectedLifetime.RETIRED, pool.awaitSelectedRetirement()!!.lifetime)
            observer.start(); observer.join(1_000)
            assertFalse(observer.isAlive)
            assertEquals(RelayPool.SelectedLifetime.RETIRED, status.get().lifetime)
            assertTrue(status.get().interrupted); assertEquals(true, restored.get())
        } finally { streams.release(); observer.join(1_000); finish(pool, streams) }
    }
}
