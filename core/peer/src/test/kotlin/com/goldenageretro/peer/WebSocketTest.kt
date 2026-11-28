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
import com.goldenageretro.peer.relay.WebSocketException
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.EOFException
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URI
import java.nio.ByteBuffer
import kotlin.random.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Our WebSocket client against RFC 6455 and hostile relays (IMPLEMENTATION-BASELINE-61; INV-218). */
class WebSocketTest {
    private val key = "dGhlIHNhbXBsZSBub25jZQ=="
    private val okResponse = "HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n" +
        "Sec-WebSocket-Accept: s3pPLMBiTxaQ9kYGzzhZRbK+xOo=\r\n\r\n"
    private val nothing = Closeable { }

    /** A frame as a server sends it; [form] forces the 16- or 64-bit length encoding. */
    private fun frame(opcode: Int, payload: ByteArray, fin: Boolean = true, rsv: Int = 0, masked: Boolean = false, form: Int = 0,
                      declared: Long = payload.size.toLong()): ByteArray {
        val b = ByteBuffer.allocate(14 + payload.size)
        b.put(((if (fin) 0x80 else 0) or (rsv shl 4) or opcode).toByte())
        val m = if (masked) 0x80 else 0
        when {
            form == 64 || (form == 0 && declared > 0xffff) -> b.put((m or 127).toByte()).putLong(declared)
            form == 16 || (form == 0 && declared >= 126) -> b.put((m or 126).toByte()).putShort(declared.toInt().toShort())
            else -> b.put((m or declared.toInt()).toByte())
        }
        if (masked) b.put(ByteArray(4))
        b.put(payload)
        return b.array().copyOf(b.position())
    }

    private fun text(s: String, fin: Boolean = true) = frame(1, s.toByteArray(), fin)

    private fun client(frames: ByteArray, out: ByteArrayOutputStream = ByteArrayOutputStream(), response: String = okResponse) =
        WebSocket.over(ByteArrayInputStream(response.toByteArray(Charsets.ISO_8859_1) + frames), out, "relay.test", "/", nothing, key)

    /** The client's frames after its request, unmasked: (opcode, payload). */
    private fun sent(out: ByteArrayOutputStream): List<Pair<Int, ByteArray>> {
        val all = out.toByteArray()
        var i = String(all, Charsets.ISO_8859_1).indexOf("\r\n\r\n") + 4
        val frames = mutableListOf<Pair<Int, ByteArray>>()
        while (i < all.size) {
            val opcode = all[i].toInt() and 0x0f
            val b1 = all[i + 1].toInt() and 0xff
            assertTrue("client frames are masked", b1 and 0x80 != 0)
            var len = (b1 and 0x7f).toLong()
            i += 2
            if (len == 126L) { len = ((all[i].toLong() and 0xff) shl 8) or (all[i + 1].toLong() and 0xff); i += 2 }
            else if (len == 127L) { len = ByteBuffer.wrap(all, i, 8).long; i += 8 }
            val mask = all.copyOfRange(i, i + 4); i += 4
            frames += opcode to ByteArray(len.toInt()) { (all[i + it].toInt() xor mask[it and 3].toInt()).toByte() }
            i += len.toInt()
        }
        return frames
    }

    @Test fun rfc6455AcceptVector() = assertEquals("s3pPLMBiTxaQ9kYGzzhZRbK+xOo=", WebSocket.accept(key))

    @Test fun fragmentsAreReassembledAndPingsAnswered() {
        val out = ByteArrayOutputStream()
        val ws = client(text("hel", fin = false) + frame(9, "p".toByteArray()) + frame(0, "lo".toByteArray()), out)
        assertEquals(WebSocket.Message.Text("hello"), ws.receive())
        val pong = sent(out).single()
        assertEquals(10, pong.first)
        assertArrayEquals("p".toByteArray(), pong.second)
    }

    @Test fun eachLengthFormIsReadAndWritten() {
        val out = ByteArrayOutputStream()
        val medium = "m".repeat(300)
        val large = "L".repeat(70_000)
        val ws = client(text("s") + text(medium) + text(large), out)
        assertEquals("s", (ws.receive() as WebSocket.Message.Text).text)
        assertEquals(medium, (ws.receive() as WebSocket.Message.Text).text)
        assertEquals(large, (ws.receive() as WebSocket.Message.Text).text)
        listOf("hi", medium, large).forEach(ws::sendText)
        assertEquals(listOf("hi", medium, large), sent(out).map { assertEquals(1, it.first); String(it.second) })
    }

    /** A message too big to keep is passed over without being stored, and the connection carries on (found on the Flip 2). */
    @Test fun anOversizedMessageIsSkippedAndTheNextOneArrives() {
        val big = ByteArray(60_000) { 'a'.code.toByte() }
        val fragmented = frame(1, big, fin = false) + frame(0, big, fin = false) + frame(0, big)
        val single = frame(1, ByteArray(WebSocket.MAX_MESSAGE + 1) { 'b'.code.toByte() })
        val ws = client(fragmented + single + text("after") + text("x".repeat(WebSocket.MAX_MESSAGE)))
        assertEquals(WebSocket.Message.Text("after"), ws.receive())
        assertEquals(2L, ws.skipped)
        assertEquals("a message exactly at the cap is kept", WebSocket.MAX_MESSAGE, (ws.receive() as WebSocket.Message.Text).text.length)
    }

    @Test fun theCloseHandshakeIsAnswered() {
        val out = ByteArrayOutputStream()
        val ws = client(frame(8, byteArrayOf(0x03, 0xe8.toByte()) + "bye".toByteArray()), out)
        assertEquals(WebSocket.Message.Closed(1000, "bye"), ws.receive())
        val close = sent(out).single()
        assertEquals(8, close.first)
        assertEquals(1000, ByteBuffer.wrap(close.second).short.toInt())
    }

    @Test fun everyBrokenRuleIsRefusedWithItsCode() {
        val big = ByteArray(60_000)
        val cases = listOf(
            Triple("masked server frame", frame(1, "x".toByteArray(), masked = true), 1002),
            Triple("reserved bit", frame(1, "x".toByteArray(), rsv = 4), 1002),
            Triple("unknown opcode", frame(3, "x".toByteArray()), 1002),
            Triple("unknown control opcode", frame(11, "x".toByteArray()), 1002),
            Triple("binary", frame(2, "x".toByteArray()), 1003),
            Triple("16-bit length for 5 bytes", frame(1, "hello".toByteArray(), form = 16), 1002),
            Triple("64-bit length for 200 bytes", frame(1, ByteArray(200) { 'a'.code.toByte() }, form = 64), 1002),
            Triple("64-bit length with its top bit", frame(1, ByteArray(0), form = 64, declared = Long.MIN_VALUE + 70_000), 1002),
            Triple("a terabyte declared", frame(1, ByteArray(0), declared = 1L shl 40), 1009),
            Triple("one byte over the skip cap", frame(1, ByteArray(0), declared = WebSocket.MAX_SKIP + 1), 1009),
            Triple("too many fragments", text("a", fin = false) + (1..WebSocket.MAX_FRAGMENTS).map { frame(0, "a".toByteArray(), fin = false) }
                .reduce(ByteArray::plus), 1009),
            Triple("over the skip cap in fragments", frame(1, big, fin = false) + (1..17).map { frame(0, big, fin = false) }.reduce(ByteArray::plus), 1009),
            Triple("continuation without a message", frame(0, "x".toByteArray()), 1002),
            Triple("new message inside a fragmented one", text("a", fin = false) + text("b"), 1002),
            Triple("fragmented ping", frame(9, "p".toByteArray(), fin = false), 1002),
            Triple("126-byte ping", frame(9, ByteArray(126)), 1002),
            Triple("malformed UTF-8", frame(1, byteArrayOf(0xc3.toByte(), 0x28)), 1007),
            Triple("encoded lone surrogate", frame(1, byteArrayOf(0xed.toByte(), 0xa0.toByte(), 0x80.toByte())), 1007),
            Triple("close frame of one byte", frame(8, byteArrayOf(3)), 1002),
            Triple("close reason not UTF-8", frame(8, byteArrayOf(0x03, 0xe8.toByte(), 0xff.toByte())), 1007),
        )
        val reasons = mapOf(
            "masked server frame" to "a server frame was masked",
            "reserved bit" to "reserved bits set",
            "unknown opcode" to "unknown opcode 3",
            "unknown control opcode" to "unknown control opcode 11",
            "binary" to "binary messages are not used",
            "16-bit length for 5 bytes" to "length not in its shortest form",
            "64-bit length for 200 bytes" to "length not in its shortest form",
            "64-bit length with its top bit" to "length's top bit set",
            "a terabyte declared" to "message longer than 1048576 bytes",
            "too many fragments" to "more than 64 fragments",
            "over the skip cap in fragments" to "message longer than 1048576 bytes",
            "continuation without a message" to "continuation without a message",
            "new message inside a fragmented one" to "new message inside a fragmented one",
            "fragmented ping" to "control frame fragmented or longer than 125 bytes",
            "126-byte ping" to "control frame fragmented or longer than 125 bytes",
            "malformed UTF-8" to "text is not valid UTF-8",
            "encoded lone surrogate" to "text is not valid UTF-8",
            "close frame of one byte" to "close frame of one byte",
            "close reason not UTF-8" to "text is not valid UTF-8",
            "one byte over the skip cap" to "message longer than 1048576 bytes",
        )
        for ((name, frames, code) in cases) {
            val out = ByteArrayOutputStream()
            val ws = client(frames, out)
            try {
                ws.receive(); ws.receive()
                throw AssertionError("$name was accepted")
            } catch (e: WebSocketException) {
                // The exact rule, not only the code: another rule sharing the code would otherwise hide a missing check.
                assertEquals(name, reasons.getValue(name), e.message)
                assertEquals(name, code, e.code)
                val last = sent(out).last()
                assertEquals("$name: the relay is told why", 8, last.first)
                assertEquals(name, code, ByteBuffer.wrap(last.second).short.toInt())
            }
        }
    }

    @Test fun aBadOpeningHandshakeIsRefused() {
        val cases = mapOf(
            "not 101" to okResponse.replace("101 Switching Protocols", "200 OK"),
            "wrong accept" to okResponse.replace("s3pPLM", "AAAAAA"),
            "no upgrade" to okResponse.replace("Upgrade: websocket\r\n", ""),
            "no connection upgrade" to okResponse.replace("Connection: Upgrade\r\n", "Connection: keep-alive\r\n"),
            "extension not offered" to okResponse.replace("\r\n\r\n", "\r\nSec-WebSocket-Extensions: permessage-deflate\r\n\r\n"),
            "subprotocol not offered" to okResponse.replace("\r\n\r\n", "\r\nSec-WebSocket-Protocol: chat\r\n\r\n"),
            "two accepts" to okResponse.replace("\r\n\r\n", "\r\nSec-WebSocket-Accept: s3pPLMBiTxaQ9kYGzzhZRbK+xOo=\r\n\r\n"),
            "endless headers" to okResponse.replace("\r\n\r\n", "\r\n" + "X-Pad: ${"a".repeat(100)}\r\n".repeat(100) + "\r\n"),
            "non-ASCII header" to okResponse.replace("\r\n\r\n", "\r\nX-Name: é\r\n\r\n"),
            "redirect" to "HTTP/1.1 301 Moved Permanently\r\nLocation: wss://elsewhere/\r\n\r\n",
        )
        for ((name, response) in cases) {
            try { client(ByteArray(0), response = response); throw AssertionError("$name was accepted") } catch (_: WebSocketException) { }
        }
    }

    @Test fun randomBytesOnlyEverEndTheConnectionCleanly() {
        val r = Random(61)
        repeat(20_000) {
            val junk = ByteArray(r.nextInt(0, 400)).also(r::nextBytes)
            val ws = client(junk)
            try { while (true) ws.receive() } catch (_: WebSocketException) { } catch (_: EOFException) { }
        }
    }

    @Test fun anUnencryptedRelayIsRefusedUnlessItIsThisDevice() {
        try { WebSocket.connect(URI("ws://10.0.0.1/")); throw AssertionError("ws:// to another host was allowed") } catch (e: IOException) {
            assertEquals("unencrypted relay refused", e.message)
        }
        // DNS-resolved names (including localhost) are refused for ws:// to eliminate DNS rebinding TOCTOU (GA-IND-003).
        try { WebSocket.connect(URI("ws://localhost/")); throw AssertionError("ws://localhost was allowed") } catch (e: IOException) {
            assertEquals("unencrypted relay refused", e.message)
        }
    }

    @Test fun wssRefusesPrivateLinkLocalLoopbackAndCgnatAddresses() {
        for (bad in listOf("127.0.0.1", "10.0.0.5", "172.16.0.1", "192.168.1.1", "169.254.1.1", "100.64.0.1", "::1", "fc00::1")) {
            val host = if (bad.contains(':')) "[$bad]" else bad
            try {
                WebSocket.resolveValidatedAddress(host, secure = true, allowLocalLoopbackTls = false)
                throw AssertionError("non-public wss:// host $host was allowed")
            } catch (e: IOException) {
                assertEquals("non-public relay address refused", e.message)
            }
        }
        // Public IPv4 passes address validation.
        assertEquals("93.184.216.34", WebSocket.resolveValidatedAddress("93.184.216.34", secure = true).hostAddress)
        // Literal IPv6 loopback passes for ws://.
        assertTrue(WebSocket.literalLoopbackAddress("[::1]")!!.isLoopbackAddress)
    }

    @Test fun tlsHardeningFailsClosedOnMissingProtocolsOrDowngradedSession() {
        val noSupported = object : javax.net.ssl.SSLSocket() {
            override fun getSupportedCipherSuites() = emptyArray<String>()
            override fun getEnabledCipherSuites() = emptyArray<String>()
            override fun setEnabledCipherSuites(suites: Array<out String>?) {}
            override fun getSupportedProtocols() = arrayOf("TLSv1.1", "TLSv1")
            override fun getEnabledProtocols() = emptyArray<String>()
            override fun setEnabledProtocols(protocols: Array<out String>?) {}
            override fun getSession(): javax.net.ssl.SSLSession = throw UnsupportedOperationException()
            override fun addHandshakeCompletedListener(listener: javax.net.ssl.HandshakeCompletedListener?) {}
            override fun removeHandshakeCompletedListener(listener: javax.net.ssl.HandshakeCompletedListener?) {}
            override fun startHandshake() {}
            override fun setUseClientMode(mode: Boolean) {}
            override fun getUseClientMode() = true
            override fun setNeedClientAuth(need: Boolean) {}
            override fun getNeedClientAuth() = false
            override fun setWantClientAuth(want: Boolean) {}
            override fun getWantClientAuth() = false
            override fun setEnableSessionCreation(flag: Boolean) {}
            override fun getEnableSessionCreation() = true
        }
        try {
            WebSocket.configureAndVerifyTls(noSupported, "relay.example.com")
            throw AssertionError("empty TLS 1.2/1.3 intersection must fail closed")
        } catch (_: javax.net.ssl.SSLHandshakeException) {
            // Expected
        }
    }

    /** A real socket to a real (tiny, in-test) server on this machine. */
    @Test fun aRealConnectionCarriesMessagesBothWays() {
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
            val echoed = java.util.concurrent.ArrayBlockingQueue<String>(1)
            Thread {
                // A test thread must never throw: on Android an uncaught exception kills the whole test process.
                runCatching { server.accept().use { s ->
                    val input = s.getInputStream()
                    val head = StringBuilder()
                    while (!head.endsWith("\r\n\r\n")) head.append(input.read().toChar())
                    val clientKey = head.lines().first { it.startsWith("Sec-WebSocket-Key:") }.substringAfter(":").trim()
                    s.getOutputStream().write(("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n" +
                        "Sec-WebSocket-Accept: ${WebSocket.accept(clientKey)}\r\n\r\n").toByteArray() + text("welcome"))
                    // Read the client's masked text frame and unmask it.
                    val b = ByteArray(2).also { input.read(it) }
                    val len = b[1].toInt() and 0x7f
                    val mask = ByteArray(4).also { input.read(it) }
                    val body = ByteArray(len).also { var n = 0; while (n < len) n += input.read(it, n, len - n) }
                    echoed.put(String(ByteArray(len) { (body[it].toInt() xor mask[it and 3].toInt()).toByte() }))
                }
            } }.apply { isDaemon = true; start() }
            val ws = WebSocket.connect(URI("ws://127.0.0.1:${server.localPort}/"), 5_000)
            assertEquals(WebSocket.Message.Text("welcome"), ws.receive())
            ws.sendText("hello relay")
            assertEquals("hello relay", echoed.poll(5, java.util.concurrent.TimeUnit.SECONDS))
            ws.close()
        }
    }
}
