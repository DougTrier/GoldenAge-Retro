/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security.http

import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The strict, bounded HTTP/1.1 reader (baseline 492; INV-48, INV-49, INV-53): head limits, framing rules and body caps
 * on finite in-memory streams. The hostile forms follow published parser failures: request smuggling through folded or
 * blank-before-colon fields (RFC 9112 §5), hyper's truncated chunk size (CVE-2021-32714) and tinyproxy's unchecked chunk
 * length (CVE-2026-3945).
 */
class HttpWireTest {
    private var now = 0L

    private fun input(bytes: ByteArray, timeouts: MutableList<Int> = mutableListOf(), source: InputStream = ByteArrayInputStream(bytes)) =
        WireInput(source, Deadline({ now }, 60_000L * 1_000_000), 20_000) { timeouts += it }

    private fun input(text: String) = input(text.toByteArray(Charsets.ISO_8859_1))

    private fun response(text: String, cap: Int = 1_000): ByteArray {
        val wire = input(text)
        return HttpWire.readBody(wire, HttpWire.readHead(wire), cap)
    }

    private inline fun <reified T : Throwable> fails(block: () -> Unit): T {
        val failure = runCatching(block).exceptionOrNull()
        assertTrue("expected ${T::class.java.simpleName}, got $failure", failure is T)
        return failure as T
    }

    private fun protocol(block: () -> Unit) = fails<HttpProtocolException>(block)

    // The head.

    @Test fun aPlainAnswerIsRead() {
        val wire = input("HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\nContent-Length: 5\r\n\r\nhello")
        val head = HttpWire.readHead(wire)
        assertEquals(200, head.status)
        assertEquals(listOf("text/plain"), head.values("content-type"))
        assertArrayEquals("hello".toByteArray(), HttpWire.readBody(wire, head, 100))
    }

    @Test fun statusLinesAreStrict() {
        assertEquals(404, HttpWire.readHead(input("HTTP/1.0 404\r\n\r\n")).status)
        for (line in listOf("HTTP/2 200 OK", "HTTP/1.1 20 OK", "HTTP/1.1 600 Odd", "HTTP/1.1 099 Low", "ICY 200 OK",
            "HTTP/1.1 2000 OK", "HTTP/1.1  200 OK", "http/1.1 200 OK", "")) {
            protocol { HttpWire.readHead(input("$line\r\n\r\n")) }
        }
    }

    @Test fun interimAnswersAreSkippedButNotForever() {
        val head = HttpWire.readHead(input("HTTP/1.1 100 Continue\r\n\r\nHTTP/1.1 103 Early Hints\r\nLink: x\r\n\r\nHTTP/1.1 200 OK\r\n\r\n"))
        assertEquals(200, head.status)
        protocol { HttpWire.readHead(input("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\n\r\n")) }
        protocol { HttpWire.readHead(input("HTTP/1.1 100 Continue\r\n\r\n".repeat(5) + "HTTP/1.1 200 OK\r\n\r\n")) }
    }

    @Test fun headerFieldCountIsBounded() {
        val fields = (1..HttpWire.MAX_HEADERS).joinToString("") { "X-$it: v\r\n" }
        assertEquals(HttpWire.MAX_HEADERS, HttpWire.readHead(input("HTTP/1.1 200 OK\r\n$fields\r\n")).headers.size)
        protocol { HttpWire.readHead(input("HTTP/1.1 200 OK\r\n${fields}X-last: v\r\n\r\n")) }
    }

    @Test fun headerBytesAreBounded() {
        val near = "x".repeat(HttpWire.MAX_HEAD_BYTES - 100)
        assertEquals(200, HttpWire.readHead(input("HTTP/1.1 200 OK\r\nX-Big: $near\r\n\r\n")).status)
        val failure = protocol { HttpWire.readHead(input("HTTP/1.1 200 OK\r\nX-Big: ${"x".repeat(HttpWire.MAX_HEAD_BYTES)}\r\n\r\n")) }
        assertFalse("no received bytes in the message", failure.message.orEmpty().contains("xxxx"))
    }

    @Test fun malformedFieldsAreRefused() {
        for (field in listOf("X-Folded: a\r\n continued", "X-Space : v", " X-Lead: v", "NoColon", ": empty-name",
            "X-Bad(name): v", "X-Ctl: a\u0001b", "X-Del: a\u007fb", "X-Cr: a\rb")) {
            protocol { HttpWire.readHead(input("HTTP/1.1 200 OK\r\n$field\r\n\r\n")) }
        }
        assertEquals(listOf("a\tb"), HttpWire.readHead(input("HTTP/1.1 200 OK\r\nX-Tab: a\tb\r\n\r\n")).values("x-tab"))
    }

    @Test fun onlyCrlfEndsALine() {
        protocol { HttpWire.readHead(input("HTTP/1.1 200 OK\nContent-Length: 0\n\n")) }
        protocol { HttpWire.readHead(input("HTTP/1.1 200 OK\r\nX-A: 1\n\r\n")) }
        protocol { HttpWire.readHead(input("HTTP/1.1 200 OK\r\n")) }
        protocol { HttpWire.readHead(input("")) }
    }

    // Content-Length.

    @Test fun aDeclaredLengthOverTheCapIsRefusedBeforeAnyBodyByte() {
        // No body bytes follow: refusal comes from the declaration alone, not from reading.
        fails<BodyTooLargeException> { response("HTTP/1.1 200 OK\r\nContent-Length: 1001\r\n\r\n") }
        fails<BodyTooLargeException> { response("HTTP/1.1 200 OK\r\nContent-Length: 999999999999999999\r\n\r\n") }
        assertEquals(1_000, response("HTTP/1.1 200 OK\r\nContent-Length: 1000\r\n\r\n" + "y".repeat(1_000)).size)
    }

    @Test fun aLowLengthCannotLetMoreThrough() {
        assertArrayEquals("abc".toByteArray(), response("HTTP/1.1 200 OK\r\nContent-Length: 3\r\n\r\nabcdefgh"))
    }

    @Test fun malformedOrRepeatedLengthsAreRefused() {
        for (value in listOf("-1", "+5", "1,1", "0x10", "5 5", "1e3", "1".repeat(19))) {
            protocol { response("HTTP/1.1 200 OK\r\nContent-Length: $value\r\n\r\nhello") }
        }
        protocol { response("HTTP/1.1 200 OK\r\nContent-Length: 5\r\nContent-Length: 5\r\n\r\nhello") }
        protocol { response("HTTP/1.1 200 OK\r\nContent-Length: 10\r\n\r\nshort") }
    }

    @Test fun lengthAndTransferCodingTogetherAreRefused() {
        protocol { response("HTTP/1.1 200 OK\r\nContent-Length: 5\r\nTransfer-Encoding: chunked\r\n\r\n5\r\nhello\r\n0\r\n\r\n") }
    }

    @Test fun onlyChunkedAndIdentityAreAccepted() {
        for (coding in listOf("gzip", "gzip, chunked", "chunked, chunked", "identity")) {
            protocol { response("HTTP/1.1 200 OK\r\nTransfer-Encoding: $coding\r\n\r\n0\r\n\r\n") }
        }
        protocol { response("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\nTransfer-Encoding: chunked\r\n\r\n0\r\n\r\n") }
        protocol { response("HTTP/1.1 200 OK\r\nContent-Encoding: gzip\r\nContent-Length: 2\r\n\r\nok") }
        assertArrayEquals("ok".toByteArray(), response("HTTP/1.1 200 OK\r\nContent-Encoding: identity\r\nContent-Length: 2\r\n\r\nok"))
    }

    // Read until close.

    @Test fun anUndelimitedBodyIsReadToTheCapAndNoFurther() {
        assertEquals(1_000, response("HTTP/1.1 200 OK\r\n\r\n" + "z".repeat(1_000)).size)
        fails<BodyTooLargeException> { response("HTTP/1.1 200 OK\r\n\r\n" + "z".repeat(1_001)) }
        assertEquals(0, response("HTTP/1.1 200 OK\r\n\r\n").size)
    }

    @Test fun noContentHasNoBody() {
        assertEquals(0, response("HTTP/1.1 204 No Content\r\n\r\nstray").size)
    }

    // Chunked.

    @Test fun chunkedBodiesAreJoined() {
        val body = response("HTTP/1.1 200 OK\r\nTransfer-Encoding: Chunked\r\n\r\n5;ext=1\r\nhello\r\n6 \r\n world\r\n" +
            "000000000\r\nX-Trailer: ignored\r\n\r\n")
        assertArrayEquals("hello world".toByteArray(), body)
        assertArrayEquals("abc".toByteArray(), response("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n0000000003\r\nabc\r\n0\r\n\r\n"))
    }

    @Test fun chunkSizesAreBoundedNeverTruncated() {
        for (size in listOf("100000000", "f0000000000000003", "ffffffffffffffff", "-1", "", "0x5", "5g", " ")) {
            protocol { response("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n$size\r\nhello\r\n0\r\n\r\n") }
        }
    }

    @Test fun aChunkSizeLineIsBounded() {
        val long = "5;" + "e".repeat(HttpWire.MAX_CHUNK_LINE)
        protocol { response("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n$long\r\nhello\r\n0\r\n\r\n") }
        val unending = "5" + "0".repeat(10_000)
        protocol { response("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n$unending") }
    }

    @Test fun chunksTogetherAreHeldToTheCap() {
        fails<BodyTooLargeException> { response("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n6\r\nabcdef\r\n6\r\nghijkl\r\n0\r\n\r\n", cap = 10) }
        fails<BodyTooLargeException> { response("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\nffffffff\r\n", cap = 10) }
        assertEquals(10, response("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n5\r\nabcde\r\n5\r\nfghij\r\n0\r\n\r\n", cap = 10).size)
    }

    @Test fun chunkFramingMustBeExact() {
        protocol { response("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n3\r\nabcdef\r\n0\r\n\r\n") }
        protocol { response("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n5\r\nhel") }
        protocol { response("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n5\r\nhello\r\n") }
        protocol { response("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n5\nhello\r\n0\r\n\r\n") }
    }

    // Streaming (baseline 495): the one reader, its pieces passed on instead of held.

    /** [text]'s body streamed under [cap]: what the sink received, piece by piece, and the length returned. */
    private fun streamed(text: String, cap: Long): Triple<ByteArray, List<Int>, Long> {
        val wire = input(text)
        val head = HttpWire.readHead(wire)
        val out = java.io.ByteArrayOutputStream()
        val sizes = mutableListOf<Int>()
        val length = HttpWire.streamBody(wire, head, cap) { bytes, count -> out.write(bytes, 0, count); sizes += count }
        return Triple(out.toByteArray(), sizes, length)
    }

    @Test fun aStreamedBodyIsTheBodyReadBodyReads() {
        val big = "q".repeat(70_000)
        for (text in listOf("HTTP/1.1 200 OK\r\nContent-Length: 70000\r\n\r\n$big",
            "HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n4000\r\n${big.take(16_384)}\r\n${"%x".format(70_000 - 16_384)}\r\n" +
                "${big.drop(16_384)}\r\n0\r\n\r\n",
            "HTTP/1.1 200 OK\r\n\r\n$big")) {
            val (bytes, sizes, length) = streamed(text, 70_000)
            assertArrayEquals(big.toByteArray(), bytes)
            assertEquals(70_000L, length)
            assertTrue("bounded pieces: $sizes", sizes.all { it in 1..16 * 1024 })
            assertArrayEquals(big.toByteArray(), response(text, 70_000))
        }
        assertEquals(0L, streamed("HTTP/1.1 204 No Content\r\n\r\nstray", 10).third)
    }

    @Test fun aStreamedBodyOverItsCapIsRefusedBeforeTheSinkPassesIt() {
        val received = mutableListOf<Int>()
        fun stream(text: String, cap: Long) {
            val wire = input(text)
            HttpWire.streamBody(wire, HttpWire.readHead(wire), cap) { _, count -> received += count }
        }
        fails<BodyTooLargeException> { stream("HTTP/1.1 200 OK\r\nContent-Length: 1001\r\n\r\n" + "a".repeat(1_001), 1_000) }
        assertEquals("a declared length over the cap passes nothing on", emptyList<Int>(), received)
        fails<BodyTooLargeException> { stream("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n3e8\r\n${"b".repeat(1_000)}\r\n1\r\nc\r\n0\r\n\r\n", 1_000) }
        assertEquals("the chunk that would pass the cap is refused before its bytes", 1_000, received.sum())
        received.clear()
        fails<BodyTooLargeException> { stream("HTTP/1.1 200 OK\r\n\r\n" + "d".repeat(40_000), 1_000) }
        assertTrue("an undelimited body never passes more than its cap on: ${received.sum()}", received.sum() <= 1_000)
    }

    @Test fun aStreamedCapBeyondAnIntStillReadsExactly() {
        val (bytes, _, length) = streamed("HTTP/1.1 200 OK\r\n\r\nten bytes!", 5_000_000_000L)
        assertEquals("ten bytes!", String(bytes))
        assertEquals(10L, length)
        fails<IllegalArgumentException> { streamed("HTTP/1.1 200 OK\r\n\r\nx", 0) }
    }

    @Test fun aSinkFailureEndsTheReadingAsItself() {
        val wire = input("HTTP/1.1 200 OK\r\nContent-Length: 5\r\n\r\nhello")
        val head = HttpWire.readHead(wire)
        val failure = runCatching { HttpWire.streamBody(wire, head, 10) { _, _ -> throw IOException("disk full") } }.exceptionOrNull()
        assertTrue("$failure", failure is IOException && failure !is HttpProtocolException && failure !is BodyTooLargeException)
    }

    @Test fun theLocationFieldIsBounded() {
        fun location(fields: String) = HttpWire.location(HttpWire.readHead(input("HTTP/1.1 302 Found\r\n$fields\r\n")))
        assertEquals("https://a.example/b?c=d%20e", location("Location: https://a.example/b?c=d%20e\r\n"))
        assertEquals(null, location(""))
        assertEquals(null, location("Location: a\r\nlocation: a\r\n"))
        assertEquals(null, location("Location: ${"l".repeat(HttpWire.MAX_LOCATION + 1)}\r\n"))
        assertEquals("l".repeat(HttpWire.MAX_LOCATION), location("Location: ${"l".repeat(HttpWire.MAX_LOCATION)}\r\n"))
        assertEquals(null, location("Location: a b\r\n"))
        assertEquals(null, location("Location: a\u0080\r\n"))
    }

    // Time.

    @Test fun eachReadWaitsNoLongerThanTheDeadlineLeaves() {
        val timeouts = mutableListOf<Int>()
        val wire = input("HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n".toByteArray(), timeouts)
        now = 50_000L * 1_000_000
        HttpWire.readHead(wire)
        assertEquals(listOf(10_000), timeouts)
    }

    @Test fun aPassedDeadlineStopsReading() {
        val wire = input("HTTP/1.1 200 OK\r\n\r\n" + "x".repeat(40_000))
        val head = HttpWire.readHead(wire)
        now = 61_000L * 1_000_000
        fails<DeadlineException> { HttpWire.readBody(wire, head, 100_000) }
    }

    @Test fun aStreamThatAnswersZeroStillProgresses() {
        val bytes = "HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\nok".toByteArray()
        var bulk = 0
        val zero = object : InputStream() {
            private var at = 0
            override fun read(): Int = if (at < bytes.size) bytes[at++].toInt() else -1
            override fun read(b: ByteArray, off: Int, len: Int): Int { bulk++; return 0 }
        }
        val wire = input(bytes, source = zero)
        assertArrayEquals("ok".toByteArray(), HttpWire.readBody(wire, HttpWire.readHead(wire), 10))
        assertTrue("no spin: $bulk", bulk <= bytes.size + 1)
    }

    @Test fun aReadFailurePropagatesAsItself() {
        val failing = object : InputStream() {
            override fun read(): Int = throw IOException("fixture")
            override fun read(b: ByteArray, off: Int, len: Int): Int = throw IOException("fixture")
        }
        val failure = runCatching { HttpWire.readHead(input(ByteArray(0), source = failing)) }.exceptionOrNull()
        assertTrue("$failure", failure is IOException && failure !is HttpProtocolException)
    }

    // The request.

    @Test fun theRequestIsOneCloseDelimitedIdentityGet() {
        val target = HttpsTarget.parse("https://api.example.com:8443/v1/x?q=1")!!
        val text = HttpWire.request(target, "Agent/1", null).toString(Charsets.US_ASCII)
        assertEquals("GET /v1/x?q=1 HTTP/1.1\r\nHost: api.example.com:8443\r\nUser-Agent: Agent/1\r\nAccept: */*\r\n" +
            "Accept-Encoding: identity\r\nConnection: close\r\n\r\n", text)
        val withLine = HttpWire.request(target, "Agent/1", "X-K: v\r\n".toByteArray()).toString(Charsets.US_ASCII)
        assertTrue(withLine.endsWith("Connection: close\r\nX-K: v\r\n\r\n"))
    }

    /** Baseline 1087: a body makes it a POST with its exact type and length; a GET without one is unchanged. */
    @Test fun aBodyMakesAPostWithItsTypeAndExactLength() {
        val target = HttpsTarget.parse("https://api.example.com/v4/games")!!
        val body = HttpsBody("text/plain", "search \"Tetris\"; fields name;".toByteArray())
        val text = HttpWire.request(target, "Agent/1", "Authorization: Bearer t\r\n".toByteArray(),
            "Client-ID" to "abc123", body).toString(Charsets.US_ASCII)
        assertEquals("POST /v4/games HTTP/1.1\r\nHost: api.example.com\r\nUser-Agent: Agent/1\r\nAccept: */*\r\n" +
            "Accept-Encoding: identity\r\nConnection: close\r\nClient-ID: abc123\r\nContent-Type: text/plain\r\n" +
            "Content-Length: 29\r\nAuthorization: Bearer t\r\n\r\nsearch \"Tetris\"; fields name;", text)
        assertEquals(HttpWire.request(target, "Agent/1", null).toString(Charsets.US_ASCII),
            HttpWire.request(target, "Agent/1", null, null, null).toString(Charsets.US_ASCII))
    }

    /** Forced red for baseline 1087: an extra header or body that could split the request is refused. */
    @Test fun anExtraHeaderOrBodyThatCouldSplitTheRequestIsRefused() {
        assertTrue(HttpWire.validExtras("Client-ID" to "abc123", HttpsBody("application/x-www-form-urlencoded", ByteArray(10))))
        for (header in listOf("Client-ID" to "a\r\nX-Injected: 1", "Client-ID" to "a\nb", "Bad Name" to "v",
            "Host" to "evil.example", "authorization" to "Bearer x", "Content-Length" to "0", "Client-ID" to "")) {
            assertFalse("$header", HttpWire.validExtras(header, null))
        }
        assertFalse(HttpWire.validExtras(null, HttpsBody("text/plain", ByteArray(HttpWire.MAX_BODY + 1))))
        assertFalse(HttpWire.validExtras(null, HttpsBody("text/plain\r\nX: 1", ByteArray(1))))
    }

    @Test fun aUserAgentIsOnePrintableLine() {
        assertTrue(HttpWire.validAgent("GoldenageRetro/1.0 (test)"))
        for (agent in listOf("", "a\r\nX-Injected: 1", "a\nb", "tab\there", "é", "x".repeat(257))) assertFalse(agent, HttpWire.validAgent(agent))
    }
}
