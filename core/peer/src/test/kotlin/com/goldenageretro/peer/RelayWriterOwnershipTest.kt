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
import com.goldenageretro.peer.relay.WebSocket
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** Standalone owned WebSocket streams/typed writer, never a RelayPool, network socket or live endpoint. */
class RelayWriterOwnershipTest {
    private val response = "HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n" +
        "Sec-WebSocket-Accept: s3pPLMBiTxaQ9kYGzzhZRbK+xOo=\r\n\r\n"
    private val key = "dGhlIHNhbXBsZSBub25jZQ=="

    private fun waitFor(what: String, predicate: () -> Boolean) {
        val started = System.nanoTime()
        while (!predicate()) {
            assertTrue(what, System.nanoTime() - started < TimeUnit.SECONDS.toNanos(2))
            Thread.sleep(5)
        }
    }

    private fun refusal(action: () -> Unit): Throwable {
        try { action() } catch (problem: Throwable) { return problem }
        throw AssertionError("operation unexpectedly succeeded")
    }

    /** Decode only this fixture's short masked client frames, independently of the writer. */
    private fun sent(output: ByteArrayOutputStream): List<Pair<Int, ByteArray>> {
        val bytes = output.toByteArray()
        var offset = String(bytes, Charsets.ISO_8859_1).indexOf("\r\n\r\n") + 4
        val frames = mutableListOf<Pair<Int, ByteArray>>()
        while (offset < bytes.size) {
            val opcode = bytes[offset++].toInt() and 15
            val lengthByte = bytes[offset++].toInt() and 255
            assertTrue("client frames stay masked", lengthByte and 128 != 0)
            val length = lengthByte and 127
            assertTrue("fixture uses short frames", length < 126)
            val mask = bytes.copyOfRange(offset, offset + 4); offset += 4
            val payload = ByteArray(length) { (bytes[offset + it].toInt() xor mask[it and 3].toInt()).toByte() }
            offset += length
            frames += opcode to payload
        }
        return frames
    }

    private class Frames {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val aborted = CountDownLatch(1)
        val sent = CopyOnWriteArrayList<WebSocket.OutboundFrame>()
        private val calls = AtomicInteger()
        @Volatile private var stopped = false
        fun emit(frame: WebSocket.OutboundFrame) {
            if (calls.incrementAndGet() == 1) {
                entered.countDown()
                while (true) try { release.await(); break } catch (_: InterruptedException) { }
            }
            if (stopped) throw IOException("controlled abort")
            sent += frame
        }
        fun abort() { stopped = true; aborted.countDown(); release.countDown() }
        fun finish(writer: RelayWriter) {
            release.countDown()
            writer.close()
            assertTrue("both writer threads retired", writer.awaitTermination())
        }
    }

    private class TrackedOutput : ByteArrayOutputStream() {
        @Volatile var armed = false
        val emitters = CopyOnWriteArrayList<Thread>()
        override fun write(bytes: ByteArray, offset: Int, length: Int) {
            if (armed) emitters += Thread.currentThread()
            super.write(bytes, offset, length)
        }
    }

    private open class Streams {
        val output = TrackedOutput()
        val rawCloses = AtomicInteger()
        val wrapperCloses = AtomicInteger()
        val helperThreads = CopyOnWriteArrayList<Thread>()
        val socket: WebSocket by lazy {
            WebSocket.over(input(), output, "relay.test", "/", Closeable { wrapperClose() }, "dGhlIHNhbXBsZSBub25jZQ==",
                abortCloseable = Closeable { rawClose() }).also { output.armed = true }
        }
        open fun input(): InputStream = ByteArrayInputStream(responseBytes())
        open fun responseBytes(): ByteArray = RESPONSE.toByteArray(Charsets.US_ASCII)
        open fun rawClose() { rawCloses.incrementAndGet() }
        open fun wrapperClose() { wrapperCloses.incrementAndGet() }
        fun launch(action: () -> Unit): Pair<Thread, AtomicReference<Throwable>> {
            val failure = AtomicReference<Throwable>()
            val thread = Thread({ try { action() } catch (problem: Throwable) { failure.set(problem) } },
                "relay-ownership-test-helper").apply { isDaemon = true }
            helperThreads += thread
            thread.start()
            return thread to failure
        }
        fun finish(writer: RelayWriter) {
            writer.close()
            assertTrue(writer.awaitTermination())
            helperThreads.forEach { it.join(1_000); assertFalse("fixture helper retired", it.isAlive) }
        }
        companion object {
            private const val RESPONSE = "HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n" +
                "Sec-WebSocket-Accept: s3pPLMBiTxaQ9kYGzzhZRbK+xOo=\r\n\r\n"
        }
    }

    @Test(timeout = 8_000) fun typedNativeControlsCopyPayloadAndWinBeforeQueuedBulk() {
        val fixture = Frames()
        val writer = RelayWriter.forFrames(fixture::emit, fixture::abort)
        try {
            assertEquals(RelayWriter.Offer.ACCEPTED, writer.control("active"))
            assertTrue(fixture.entered.await(1, TimeUnit.SECONDS))
            assertEquals(RelayWriter.Offer.ACCEPTED, writer.bulk("bulk"))
            writer.ping()
            val bytes = byteArrayOf(0, 0xff.toByte(), 7)
            writer.pong(bytes); bytes.fill(9)
            assertEquals(RelayWriter.Offer.ACCEPTED, writer.control("chat"))
            fixture.release.countDown()
            waitFor("all typed frames written") { fixture.sent.size == 5 }
            assertEquals(listOf(1, 9, 10, 1, 1), fixture.sent.map { it.opcode })
            assertArrayEquals(byteArrayOf(0, 0xff.toByte(), 7), fixture.sent[2].payload())
            fixture.sent[2].payload().fill(4)
            assertArrayEquals(byteArrayOf(0, 0xff.toByte(), 7), fixture.sent[2].payload())
            assertEquals("bulk", fixture.sent.last().text)
        } finally { fixture.finish(writer) }
    }

    @Test(timeout = 8_000) fun nativeControlsShareTheEightSlotCapAndRejectionTerminates() {
        val fixture = Frames()
        val writer = RelayWriter.forFrames(fixture::emit, fixture::abort)
        try {
            writer.control(""); assertTrue(fixture.entered.await(1, TimeUnit.SECONDS))
            repeat(7) { writer.ping() }
            assertEquals(8, writer.state().controlFrames)
            assertEquals(0, writer.state().retainedUtf8Bytes)
            assertTrue(refusal { writer.pong(ByteArray(0)) } is IOException)
            assertTrue(fixture.aborted.await(1, TimeUnit.SECONDS))
            assertTrue(writer.awaitTermination())
            assertEquals(RelayWriter.FailureKind.CONTROL_REJECTED, writer.state().failure?.kind)
            assertTrue(fixture.sent.isEmpty())
        } finally { fixture.finish(writer) }
    }

    @Test(timeout = 8_000) fun nativePayloadBytesJoinTheCombinedBudgetAndControlPayloadIsBounded() {
        val fixture = Frames()
        val writer = RelayWriter.forFrames(fixture::emit, fixture::abort)
        try {
            assertTrue(refusal { WebSocket.OutboundFrame.pong(ByteArray(126)) } is IllegalArgumentException)
            assertEquals(125, WebSocket.OutboundFrame.pong(ByteArray(125)).size)
            val text = "a".repeat(16_384)
            writer.control(text); assertTrue(fixture.entered.await(1, TimeUnit.SECONDS))
            repeat(2) { assertEquals(RelayWriter.Offer.ACCEPTED, writer.control(text)) }
            assertEquals(RelayWriter.Offer.ACCEPTED, writer.bulk(text))
            assertEquals(65_536, writer.state().retainedUtf8Bytes)
            assertTrue(refusal { writer.pong(byteArrayOf(1)) } is IOException)
            assertTrue(fixture.aborted.await(1, TimeUnit.SECONDS))
        } finally { fixture.finish(writer) }
    }

    @Test(timeout = 8_000) fun terminalCloseDropsPendingRetainsOneCloseAndRejectsLaterData() {
        val fixture = Frames()
        val writer = RelayWriter.forFrames(fixture::emit, fixture::abort)
        try {
            writer.control("active"); assertTrue(fixture.entered.await(1, TimeUnit.SECONDS))
            writer.control("drop"); writer.bulk("drop bulk")
            assertEquals(RelayWriter.Offer.ACCEPTED, writer.requestClose())
            assertEquals(RelayWriter.Offer.ACCEPTED, writer.requestClose(1001))
            assertEquals(RelayWriter.Phase.CLOSING, writer.state().phase)
            assertEquals(2, writer.state().controlFrames)
            assertEquals(8, writer.state().retainedUtf8Bytes)
            assertEquals(RelayWriter.Offer.CLOSED, writer.control("late"))
            assertEquals(RelayWriter.Offer.CLOSED, writer.bulk("late"))
            fixture.release.countDown()
            assertTrue(fixture.aborted.await(1, TimeUnit.SECONDS))
            assertTrue(writer.awaitTermination())
            assertEquals(listOf(1, 8), fixture.sent.map { it.opcode })
            assertArrayEquals(byteArrayOf(3, 0xe8.toByte()), fixture.sent.last().payload())
        } finally { fixture.finish(writer) }
    }

    @Test(timeout = 8_000) fun gracefulIntentDoesNotRestartAnAlreadyActiveWriteDeadline() {
        val fixture = Frames()
        val writer = RelayWriter.forFrames(fixture::emit, fixture::abort)
        try {
            writer.control("active"); assertTrue(fixture.entered.await(1, TimeUnit.SECONDS))
            val started = System.nanoTime()
            Thread.sleep(1_100)
            writer.requestClose()
            assertTrue("original active deadline remains earlier", fixture.aborted.await(1_500, TimeUnit.MILLISECONDS))
            assertTrue(System.nanoTime() - started < TimeUnit.MILLISECONDS.toNanos(2_900))
            assertTrue(writer.awaitTermination())
            assertEquals(RelayWriter.FailureKind.WRITE_TIMEOUT, writer.state().failure?.kind)
            assertTrue(fixture.sent.isEmpty())
        } finally { fixture.finish(writer) }
    }

    @Test(timeout = 8_000) fun immediateStopOverridesPendingGracefulCloseWithoutWritingIt() {
        val fixture = Frames()
        val writer = RelayWriter.forFrames(fixture::emit, fixture::abort)
        try {
            writer.control("active"); assertTrue(fixture.entered.await(1, TimeUnit.SECONDS))
            writer.requestClose(); writer.close()
            assertTrue(fixture.aborted.await(1, TimeUnit.SECONDS))
            assertTrue(writer.awaitTermination())
            assertTrue(fixture.sent.isEmpty())
            assertEquals(0, writer.state().retainedUtf8Bytes)
        } finally { fixture.finish(writer) }
    }

    @Test(timeout = 8_000) fun selectedPublicTextWaitsForActualWriteAndDoesNotRecurse() {
        val gate = CountDownLatch(1)
        val entered = CountDownLatch(1)
        val output = object : ByteArrayOutputStream() {
            @Volatile var armed = false
            override fun write(bytes: ByteArray, offset: Int, length: Int) {
                if (armed) { entered.countDown(); gate.await() }
                super.write(bytes, offset, length)
            }
        }
        val socket = WebSocket.over(ByteArrayInputStream(response.toByteArray(Charsets.US_ASCII)), output,
            "relay.test", "/", Closeable { }, key, abortCloseable = Closeable { gate.countDown() })
        val writer = RelayWriter(socket)
        val outcome = AtomicReference<Throwable>()
        val returned = CountDownLatch(1)
        val caller = Thread({ try { socket.sendText("actual") } catch (p: Throwable) { outcome.set(p) }
            finally { returned.countDown() } }, "relay-ownership-send").apply { isDaemon = true }
        try {
            output.armed = true; caller.start()
            assertTrue(entered.await(1, TimeUnit.SECONDS))
            assertFalse("queued/active is not written", returned.await(50, TimeUnit.MILLISECONDS))
            gate.countDown(); caller.join(1_000)
            assertFalse(caller.isAlive); assertNull(outcome.get())
            assertEquals(0L, returned.count)
            assertEquals("actual", String(sent(output).single().second, Charsets.UTF_8))
        } finally {
            gate.countDown(); writer.close(); assertTrue(writer.awaitTermination()); caller.join(1_000)
            assertFalse(caller.isAlive)
        }
    }

    @Test(timeout = 8_000) fun automaticPongAndPublicPingUseTheOwnedWriterWithoutBlockingReader() {
        val fixture = object : Streams() {
            override fun responseBytes(): ByteArray = super.responseBytes() +
                byteArrayOf(0x89.toByte(), 2, 0xff.toByte(), 5, 0x81.toByte(), 2, 'o'.code.toByte(), 'k'.code.toByte())
        }
        val writer = RelayWriter(fixture.socket)
        try {
            fixture.socket.ping()
            assertEquals(WebSocket.Message.Text("ok"), fixture.socket.receive())
            waitFor("ping and automatic pong drained") { writer.state().controlFrames == 0 && !writer.state().writing }
            val frames = sent(fixture.output)
            assertEquals(listOf(9, 10), frames.map { it.first })
            assertArrayEquals(byteArrayOf(0xff.toByte(), 5), frames.last().second)
            assertTrue(fixture.output.emitters.isNotEmpty())
            assertTrue("native output goes through owned writer",
                fixture.output.emitters.all { it.name.startsWith("goldenage-relay-writer-") })
            assertEquals(0, fixture.rawCloses.get())
        } finally { fixture.finish(writer) }
    }

    @Test(timeout = 8_000) fun bindingRefusesLegacyUseAndSecondOrStaleOwners() {
        val operations: List<(WebSocket) -> Unit> = listOf(
            { it.sendText("legacy") }, { it.ping() }, { it.close() }, { it.abort() },
            { it.receive() },
        )
        for (operation in operations) {
            val output = ByteArrayOutputStream()
            val input = response.toByteArray(Charsets.US_ASCII) + byteArrayOf(0x81.toByte(), 1, 120)
            val socket = WebSocket.over(ByteArrayInputStream(input), output, "relay.test", "/", Closeable { }, key)
            operation(socket)
            assertTrue(refusal { RelayWriter(socket) } is IllegalStateException)
        }
        val fixture = Streams()
        val writer = RelayWriter(fixture.socket)
        try {
            assertTrue(refusal { RelayWriter(fixture.socket) } is IllegalStateException)
            val before = fixture.output.size()
            assertTrue(refusal { fixture.socket.emitOwned(Any(), WebSocket.OutboundFrame.ping()) } is IllegalStateException)
            assertEquals(before, fixture.output.size())
        } finally { fixture.finish(writer) }
    }

    @Test(timeout = 8_000) fun wrapperDisposalRequiresRetiredIoAndNeverEmitsAFrameOrReleasesOwnership() {
        val fixture = Streams()
        val writer = RelayWriter(fixture.socket)
        try {
            assertEquals(RelayWriter.Disposal.NOT_READY, writer.disposeTransport())
            writer.close(); assertTrue(writer.awaitTermination())
            assertEquals(1, fixture.rawCloses.get()); assertEquals(0, fixture.wrapperCloses.get())
            val before = fixture.output.size()
            assertTrue(refusal { fixture.socket.sendText("closed owner cannot fall back") } is IOException)
            assertEquals(before, fixture.output.size())
            assertEquals(RelayWriter.Disposal.COMPLETE, writer.disposeTransport())
            assertEquals(RelayWriter.Disposal.COMPLETE, writer.disposeTransport())
            assertEquals(1, fixture.wrapperCloses.get()); assertEquals(before, fixture.output.size())
            assertTrue(refusal { fixture.socket.sendText("no fallback") } is IOException)
            assertTrue(refusal { RelayWriter(fixture.socket) } is IllegalStateException)
            assertEquals(before, fixture.output.size())
        } finally { fixture.finish(writer) }
    }

    @Test(timeout = 8_000) fun rawAbortFailureBlocksWrapperDisposalAndKeepsItsExactCause() {
        val problem = IOException("raw close refused")
        val fixture = object : Streams() { override fun rawClose() { super.rawClose(); throw problem } }
        val writer = RelayWriter(fixture.socket)
        try {
            writer.close(); assertTrue(writer.awaitTermination())
            assertSame(problem, writer.state().abortFailure)
            assertFalse(writer.state().rawAbortSucceeded)
            assertEquals(RelayWriter.Disposal.NOT_READY, writer.disposeTransport())
            assertEquals(0, fixture.wrapperCloses.get())
        } finally { fixture.finish(writer) }
    }

    @Test(timeout = 8_000) fun failedWrapperDisposalStaysFailedAndDoesNotEraseRawSuccess() {
        val problem = IOException("wrapper disposal refused")
        val fixture = object : Streams() { override fun wrapperClose() { super.wrapperClose(); throw problem } }
        val writer = RelayWriter(fixture.socket)
        try {
            writer.close(); assertTrue(writer.awaitTermination())
            assertEquals(RelayWriter.Disposal.FAILED, writer.disposeTransport())
            assertSame(problem, writer.state().disposalFailure)
            assertTrue(writer.state().rawAbortSucceeded)
            assertEquals(RelayWriter.Disposal.FAILED, writer.disposeTransport())
            assertEquals(1, fixture.wrapperCloses.get())
        } finally { fixture.finish(writer) }
    }

    @Test(timeout = 8_000) fun stalledWrapperCleanupRemainsOwnedAndObservableWithoutAnotherCleanupThread() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val fixture = object : Streams() {
            override fun wrapperClose() { super.wrapperClose(); entered.countDown(); release.await() }
        }
        val writer = RelayWriter(fixture.socket)
        try {
            writer.close(); assertTrue(writer.awaitTermination())
            val (cleaner, failure) = fixture.launch { assertEquals(RelayWriter.Disposal.COMPLETE, writer.disposeTransport()) }
            assertTrue(entered.await(1, TimeUnit.SECONDS))
            cleaner.join(50); assertTrue("external owner must report unknown retirement", cleaner.isAlive)
            assertEquals(RelayWriter.Disposal.IN_PROGRESS, writer.state().disposal)
            assertEquals(RelayWriter.Disposal.IN_PROGRESS, writer.disposeTransport())
            release.countDown(); cleaner.join(1_000)
            assertFalse(cleaner.isAlive); assertNull(failure.get())
        } finally { release.countDown(); fixture.finish(writer) }
    }
    @Test(timeout = 8_000) fun queuedCompatibilityWriteHasOneTotalDeadlineAndCannotPublishAfterTimeout() {
        val firstEntered = CountDownLatch(1)
        val firstRelease = CountDownLatch(1)
        val secondEntered = CountDownLatch(1)
        val secondRelease = CountDownLatch(1)
        val headerCalls = AtomicInteger()
        val output = object : ByteArrayOutputStream() {
            @Volatile var armed = false
            override fun write(bytes: ByteArray, offset: Int, length: Int) {
                if (armed) {
                    when (headerCalls.incrementAndGet()) {
                        1 -> { firstEntered.countDown(); firstRelease.await() }
                        3 -> { secondEntered.countDown(); secondRelease.await(); throw IOException("aborted queued write") }
                    }
                }
                super.write(bytes, offset, length)
            }
        }
        val socket = WebSocket.over(ByteArrayInputStream(response.toByteArray(Charsets.US_ASCII)), output,
            "relay.test", "/", Closeable { }, key, abortCloseable = Closeable {
                firstRelease.countDown(); secondRelease.countDown()
            })
        val writer = RelayWriter(socket)
        val outcome = AtomicReference<Throwable>()
        val caller = Thread({ try { socket.sendText("queued") } catch (p: Throwable) { outcome.set(p) } },
            "relay-ownership-completion").apply { isDaemon = true }
        try {
            output.armed = true; writer.control("active")
            assertTrue(firstEntered.await(1, TimeUnit.SECONDS))
            val submitted = System.nanoTime()
            caller.start()
            waitFor("compatibility text actually queued") { writer.state().controlFrames == 2 }
            Thread.sleep(1_100); firstRelease.countDown()
            assertTrue(secondEntered.await(1, TimeUnit.SECONDS))
            caller.join(1_400)
            assertFalse("no fresh two seconds after dequeue", caller.isAlive)
            assertTrue(outcome.get() is IOException)
            assertTrue(System.nanoTime() - submitted < TimeUnit.MILLISECONDS.toNanos(2_900))
            assertTrue(writer.awaitTermination())
            assertEquals(listOf("active"), sent(output).map { String(it.second, Charsets.UTF_8) })
            assertEquals(RelayWriter.Offer.CLOSED, writer.control("late"))
        } finally {
            firstRelease.countDown(); secondRelease.countDown(); writer.close()
            assertTrue(writer.awaitTermination()); caller.join(1_000); assertFalse(caller.isAlive)
        }
    }

    @Test(timeout = 8_000) fun terminalCloseKeepsItsRequestDeadlineWhenTheCloseFrameStartsLater() {
        val firstEntered = CountDownLatch(1)
        val firstRelease = CountDownLatch(1)
        val closeEntered = CountDownLatch(1)
        val closeRelease = CountDownLatch(1)
        val aborted = CountDownLatch(1)
        val writer = RelayWriter.forFrames({ frame ->
            if (frame.kind == WebSocket.OutboundFrame.Kind.CLOSE) {
                closeEntered.countDown(); closeRelease.await()
            } else { firstEntered.countDown(); firstRelease.await() }
        }, { aborted.countDown(); firstRelease.countDown(); closeRelease.countDown() })
        try {
            writer.control("active"); assertTrue(firstEntered.await(1, TimeUnit.SECONDS))
            val requested = System.nanoTime()
            writer.requestClose()
            Thread.sleep(1_100); firstRelease.countDown()
            assertTrue(closeEntered.await(1, TimeUnit.SECONDS))
            assertTrue("terminal deadline not restarted for Close", aborted.await(1_500, TimeUnit.MILLISECONDS))
            assertTrue(System.nanoTime() - requested < TimeUnit.MILLISECONDS.toNanos(2_900))
            assertTrue(writer.awaitTermination())
            assertEquals(RelayWriter.FailureKind.WRITE_TIMEOUT, writer.state().failure?.kind)
        } finally {
            firstRelease.countDown(); closeRelease.countDown(); writer.close(); assertTrue(writer.awaitTermination())
        }
    }

    @Test(timeout = 8_000) fun droppingQueuedCompatibilityTextWakesItsCallerWithoutAFalseWrittenResult() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val output = object : ByteArrayOutputStream() {
            @Volatile var armed = false
            override fun write(bytes: ByteArray, offset: Int, length: Int) {
                if (armed) { entered.countDown(); release.await() }
                super.write(bytes, offset, length)
            }
        }
        val socket = WebSocket.over(ByteArrayInputStream(response.toByteArray(Charsets.US_ASCII)), output,
            "relay.test", "/", Closeable { }, key, abortCloseable = Closeable { release.countDown() })
        val writer = RelayWriter(socket)
        val outcome = AtomicReference<Throwable>()
        val caller = Thread({ try { socket.sendText("must drop") } catch (p: Throwable) { outcome.set(p) } },
            "relay-ownership-dropped-completion").apply { isDaemon = true }
        try {
            output.armed = true; writer.control("active"); assertTrue(entered.await(1, TimeUnit.SECONDS))
            caller.start(); waitFor("compatibility text queued") { writer.state().controlFrames == 2 }
            writer.requestClose()
            caller.join(500)
            assertFalse("dropped ticket wakes promptly", caller.isAlive)
            assertTrue(outcome.get() is IOException)
            release.countDown(); assertTrue(writer.awaitTermination())
            assertEquals(listOf(1, 8), sent(output).map { it.first })
            assertEquals("active", String(sent(output).first().second, Charsets.UTF_8))
        } finally {
            release.countDown(); writer.close(); assertTrue(writer.awaitTermination())
            caller.join(1_000); assertFalse(caller.isAlive)
        }
    }

    @Test(timeout = 8_000) fun writerThreadCannotWaitOnItsOwnSelectedPublicSend() {
        lateinit var socket: WebSocket
        val output = object : ByteArrayOutputStream() {
            @Volatile var armed = false
            override fun write(bytes: ByteArray, offset: Int, length: Int) {
                if (armed) { armed = false; socket.sendText("recursive wait") }
                super.write(bytes, offset, length)
            }
        }
        socket = WebSocket.over(ByteArrayInputStream(response.toByteArray(Charsets.US_ASCII)), output,
            "relay.test", "/", Closeable { }, key, abortCloseable = Closeable { })
        val writer = RelayWriter(socket)
        try {
            output.armed = true
            val started = System.nanoTime()
            val problem = refusal { socket.sendText("outer") }
            assertTrue(problem is IOException)
            assertTrue(problem.message.orEmpty().contains("cannot await its own output"))
            assertTrue(System.nanoTime() - started < TimeUnit.SECONDS.toNanos(1))
            assertTrue(writer.awaitTermination())
            assertEquals(RelayWriter.FailureKind.CONTROL_REJECTED, writer.state().failure?.kind)
        } finally { writer.close(); assertTrue(writer.awaitTermination()) }
    }

    @Test(timeout = 8_000) fun interruptedCompatibilityWaitFailsPendingWorkAndKeepsInterruptStatus() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val output = object : ByteArrayOutputStream() {
            @Volatile var armed = false
            override fun write(bytes: ByteArray, offset: Int, length: Int) {
                if (armed) { entered.countDown(); release.await() }
                super.write(bytes, offset, length)
            }
        }
        val socket = WebSocket.over(ByteArrayInputStream(response.toByteArray(Charsets.US_ASCII)), output,
            "relay.test", "/", Closeable { }, key, abortCloseable = Closeable { release.countDown() })
        val writer = RelayWriter(socket)
        val outcome = AtomicReference<Throwable>()
        val interrupted = AtomicReference<Boolean>()
        val caller = Thread({ try { socket.sendText("active") } catch (p: Throwable) { outcome.set(p) }
            finally { interrupted.set(Thread.currentThread().isInterrupted) } }, "relay-ownership-interrupted").apply { isDaemon = true }
        try {
            output.armed = true; caller.start(); assertTrue(entered.await(1, TimeUnit.SECONDS))
            caller.interrupt(); caller.join(500)
            assertFalse(caller.isAlive); assertTrue(outcome.get() is IOException)
            assertEquals(true, interrupted.get())
            assertTrue(writer.awaitTermination())
            assertEquals(RelayWriter.FailureKind.INTERRUPTED, writer.state().failure?.kind)
        } finally {
            release.countDown(); writer.close(); assertTrue(writer.awaitTermination()); caller.join(1_000)
            assertFalse(caller.isAlive)
        }
    }

    @Test(timeout = 8_000) fun activeReaderPreventsWrapperDisposalUntilItsIoHasExited() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val fixture = object : Streams() {
            override fun input(): InputStream {
                val header = ByteArrayInputStream(responseBytes())
                return object : InputStream() {
                    override fun read(): Int {
                        val byte = ByteArray(1)
                        return if (read(byte, 0, 1) < 0) -1 else byte[0].toInt() and 255
                    }
                    override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
                        val read = header.read(bytes, offset, length)
                        if (read >= 0) return read
                        entered.countDown(); release.await(); return -1
                    }
                }
            }
        }
        val writer = RelayWriter(fixture.socket)
        try {
            val (reader, failure) = fixture.launch { fixture.socket.receive() }
            assertTrue(entered.await(1, TimeUnit.SECONDS))
            writer.close(); assertTrue(writer.awaitTermination())
            assertEquals(RelayWriter.Disposal.NOT_READY, writer.disposeTransport())
            assertEquals(0, fixture.wrapperCloses.get())
            release.countDown(); reader.join(1_000)
            assertFalse(reader.isAlive); assertTrue(failure.get() is IOException)
            assertEquals(RelayWriter.Disposal.COMPLETE, writer.disposeTransport())
            assertEquals(1, fixture.wrapperCloses.get())
        } finally { release.countDown(); fixture.finish(writer) }
    }

    @Test(timeout = 8_000) fun peerCloseUsesOneOwnedTerminalFrameAndDoesNotDisposeWrapperInReceive() {
        val fixture = object : Streams() {
            override fun responseBytes(): ByteArray = super.responseBytes() + byteArrayOf(0x88.toByte(), 2, 3, 0xe8.toByte())
        }
        val writer = RelayWriter(fixture.socket)
        try {
            assertEquals(WebSocket.Message.Closed(1000, ""), fixture.socket.receive())
            assertTrue(writer.awaitTermination())
            assertEquals(listOf(8), sent(fixture.output).map { it.first })
            assertArrayEquals(byteArrayOf(3, 0xe8.toByte()), sent(fixture.output).single().second)
            assertTrue(fixture.output.emitters.all { it.name.startsWith("goldenage-relay-writer-") })
            assertEquals(1, fixture.rawCloses.get())
            assertEquals(0, fixture.wrapperCloses.get())
            assertEquals(RelayWriter.Disposal.COMPLETE, writer.disposeTransport())
        } finally { fixture.finish(writer) }
    }

    @Test(timeout = 8_000) fun selectedParserFailureAbortsWithoutDirectOutputOrGracefulWrapperFallback() {
        val fixture = object : Streams() {
            override fun responseBytes(): ByteArray = super.responseBytes() + byteArrayOf(0xc1.toByte(), 0)
        }
        val writer = RelayWriter(fixture.socket)
        try {
            val before = fixture.output.size()
            assertTrue(refusal { fixture.socket.receive() } is IOException)
            assertTrue(writer.awaitTermination())
            assertEquals(before, fixture.output.size())
            assertEquals(1, fixture.rawCloses.get())
            assertEquals(0, fixture.wrapperCloses.get())
        } finally { fixture.finish(writer) }
    }

    @Test(timeout = 8_000) fun disposedTokenCannotEmitAndClaimNeverReturnsToLegacyMode() {
        val fixture = Streams()
        val noOutput = object : WebSocket.OwnedOutput {
            override fun sendText(text: String) { }
            override fun ping() { }
            override fun pong(payload: ByteArray) { }
            override fun requestClose(code: Int) { }
            override fun abort() { }
        }
        val token = fixture.socket.claimOutput(noOutput)
        val before = fixture.output.size()
        fixture.socket.abortOwned(token)
        assertTrue(fixture.socket.disposeOwned(token))
        assertTrue(refusal { fixture.socket.emitOwned(token, WebSocket.OutboundFrame.ping()) } is IllegalStateException)
        assertTrue(refusal { fixture.socket.claimOutput(noOutput) } is IllegalStateException)
        assertEquals(before, fixture.output.size())
        assertEquals(1, fixture.rawCloses.get())
        assertEquals(1, fixture.wrapperCloses.get())
    }
}
