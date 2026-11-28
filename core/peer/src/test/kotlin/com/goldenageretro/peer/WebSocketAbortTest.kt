/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.peer

import com.goldenageretro.peer.relay.WebSocket
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** Already-connected streams only; no socket, DNS, TLS bypass or live endpoint. */
class WebSocketAbortTest {
    private val response = "HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n" +
        "Sec-WebSocket-Accept: s3pPLMBiTxaQ9kYGzzhZRbK+xOo=\r\n\r\n"
    private fun socket(output: OutputStream, closeable: Closeable) = WebSocket.over(
        ByteArrayInputStream(response.toByteArray(Charsets.US_ASCII)), output, "relay.test", "/", closeable,
        "dGhlIHNhbXBsZSBub25jZQ==",
    )

    @Test(timeout = 5_000) fun abortClosesTransportWithoutWritingAGracefulFrame() {
        val output = ByteArrayOutputStream()
        val closes = AtomicInteger()
        val ws = socket(output, Closeable { closes.incrementAndGet() })
        val handshakeBytes = output.size()
        ws.abort()
        assertEquals(1, closes.get())
        assertEquals("abort must not emit a close frame", handshakeBytes, output.size())
        ws.close()
        assertEquals("ordinary close after abort must not emit a close frame either", handshakeBytes, output.size())
    }

    @Test(timeout = 5_000) fun abortBypassesAnOutputMonitorHeldByAStalledFrameWrite() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val closes = AtomicInteger()
        val frameWrites = AtomicInteger()
        val writeFailure = AtomicReference<Throwable>()
        val abortFailure = AtomicReference<Throwable>()
        val closeHeldOutput = AtomicReference<Boolean>()
        val writeHeldOutput = AtomicReference<Boolean>()
        val refusal = IOException("controlled transport closed during write")
        val output = object : OutputStream() {
            @Volatile var armed = false
            override fun write(value: Int) = write(byteArrayOf(value.toByte()), 0, 1)
            override fun write(bytes: ByteArray, offset: Int, length: Int) {
                if (!armed) return // The opening request succeeds; only a frame write stalls.
                frameWrites.incrementAndGet()
                writeHeldOutput.set(Thread.holdsLock(this))
                entered.countDown()
                while (true) try { release.await(); break } catch (_: InterruptedException) { }
                throw refusal
            }
        }
        val ws = socket(output, Closeable {
            closeHeldOutput.set(Thread.holdsLock(output))
            closes.incrementAndGet()
            release.countDown()
        })
        output.armed = true
        val sender = Thread({
            try { ws.sendText("active") } catch (problem: Throwable) { writeFailure.set(problem) }
        }, "websocket-abort-test-sender").apply { isDaemon = true }
        val aborter = Thread({
            try { ws.abort() } catch (problem: Throwable) { abortFailure.set(problem) }
        }, "websocket-abort-test-aborter").apply { isDaemon = true }
        try {
            sender.start()
            assertTrue("frame reached controlled output", entered.await(1, TimeUnit.SECONDS))
            assertEquals(true, writeHeldOutput.get())
            aborter.start(); aborter.join(500)
            assertFalse("abort cannot wait behind the blocked frame's output monitor", aborter.isAlive)
            sender.join(1_000)
            assertFalse("underlying close unblocked the sender", sender.isAlive)
            assertNull(abortFailure.get())
            assertSame(refusal, writeFailure.get())
            assertEquals(false, closeHeldOutput.get())
            assertEquals(1, closes.get())
            assertEquals("abort did not attempt a graceful close write", 1, frameWrites.get())
        } finally {
            // Also releases a graceful-close/output-lock mutant before joining either owned test thread.
            release.countDown()
            sender.join(1_000); aborter.join(1_000)
            assertFalse("sender fixture retired", sender.isAlive)
            assertFalse("aborter fixture retired", aborter.isAlive)
        }
    }

    @Test(timeout = 5_000) fun abortPreservesTheUnderlyingCloseFailureWithoutEmittingAFrame() {
        val output = ByteArrayOutputStream()
        val refusal = IOException("controlled underlying close failure")
        val ws = socket(output, Closeable { throw refusal })
        val handshakeBytes = output.size()
        val actual = try { ws.abort(); null } catch (problem: IOException) { problem }
        assertSame(refusal, actual)
        assertEquals(handshakeBytes, output.size())
    }

    @Test(timeout = 5_000) fun explicitAbortOwnerClosesRawTransportWithoutInvokingTheTlsWrapper() {
        val output = ByteArrayOutputStream()
        val tlsCloses = AtomicInteger()
        val rawCloses = AtomicInteger()
        val ws = WebSocket.over(
            ByteArrayInputStream(response.toByteArray(Charsets.US_ASCII)), output, "relay.test", "/",
            Closeable { tlsCloses.incrementAndGet() }, "dGhlIHNhbXBsZSBub25jZQ==",
            abortCloseable = Closeable { rawCloses.incrementAndGet() },
        )
        val handshakeBytes = output.size()
        ws.abort()
        assertEquals(1, rawCloses.get())
        assertEquals("abort must bypass the TLS wrapper entirely", 0, tlsCloses.get())
        assertEquals(handshakeBytes, output.size())
        ws.close()
        assertEquals("existing close still owns the graceful wrapper", 1, tlsCloses.get())
        assertEquals("graceful close does not directly call the separate raw abort owner", 1, rawCloses.get())
        assertEquals("close after abort emits no graceful frame", handshakeBytes, output.size())
    }

    @Test(timeout = 5_000) fun ordinaryGracefulCloseStillWritesAFrameAndClosesItsTlsWrapper() {
        val output = ByteArrayOutputStream()
        val tlsCloses = AtomicInteger()
        val rawCloses = AtomicInteger()
        val ws = WebSocket.over(
            ByteArrayInputStream(response.toByteArray(Charsets.US_ASCII)), output, "relay.test", "/",
            Closeable { tlsCloses.incrementAndGet() }, "dGhlIHNhbXBsZSBub25jZQ==",
            abortCloseable = Closeable { rawCloses.incrementAndGet() },
        )
        val handshakeBytes = output.size()
        ws.close()
        assertEquals(1, tlsCloses.get())
        assertEquals(0, rawCloses.get())
        val frame = output.toByteArray().drop(handshakeBytes)
        assertTrue("ordinary close still emits its WebSocket frame", frame.isNotEmpty())
        assertEquals(8, frame.first().toInt() and 0x0f)
    }

    @Test(timeout = 5_000) fun explicitRawAbortFailureEscapesByIdentityWithoutFallingBackToTlsClose() {
        val output = ByteArrayOutputStream()
        val tlsCloses = AtomicInteger()
        val rawCloses = AtomicInteger()
        val refusal = IOException("controlled raw abort failure")
        val ws = WebSocket.over(
            ByteArrayInputStream(response.toByteArray(Charsets.US_ASCII)), output, "relay.test", "/",
            Closeable { tlsCloses.incrementAndGet() }, "dGhlIHNhbXBsZSBub25jZQ==",
            abortCloseable = Closeable { rawCloses.incrementAndGet(); throw refusal },
        )
        val handshakeBytes = output.size()
        val actual = try { ws.abort(); null } catch (problem: IOException) { problem }
        assertSame(refusal, actual)
        assertEquals(1, rawCloses.get())
        assertEquals("a failed abort must not enter TLS shutdown as a fallback", 0, tlsCloses.get())
        assertEquals(handshakeBytes, output.size())
    }
}
