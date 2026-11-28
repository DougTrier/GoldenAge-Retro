/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security.http

import com.goldenageretro.persistence.ProviderAuthentication
import com.goldenageretro.persistence.ProviderConnection
import com.goldenageretro.persistence.ProviderNetworkScope
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.ConnectException
import java.net.InetAddress
import java.util.Base64
import java.util.UUID
import javax.net.ssl.SSLHandshakeException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The shared client end to end over a test-owned in-memory [Connector] (baseline 492; INV-28, INV-48, INV-49, INV-112,
 * INV-113): what is sent, to which checked address, how often, and what comes back. No network, no real credential:
 * the secret is a canary whose only legitimate appearance is the exact origin's request bytes.
 */
class BoundedHttpsTest {
    private val canary = "CANARY-7f3c9a1e-SECRET"

    /** Serves [responses] in turn to each opened channel and keeps every byte the client wrote. */
    private class Wire(private vararg val responses: String) : Connector {
        val opened = mutableListOf<InetAddress>()
        val written = mutableListOf<ByteArrayOutputStream>()
        val timeouts = mutableListOf<Int>()
        val openReadTimeouts = mutableListOf<Int>()
        var failFirst: java.io.IOException? = null
        var failClose = false
        var closes = 0

        override fun open(address: InetAddress, target: HttpsTarget, connectTimeoutMs: Int, readTimeoutMs: Int): Channel {
            opened += address
            openReadTimeouts += readTimeoutMs
            failFirst?.let { failFirst = null; throw it }
            val out = ByteArrayOutputStream().also { written += it }
            val body = responses[(written.size - 1).coerceAtMost(responses.size - 1)].toByteArray(Charsets.ISO_8859_1)
            return object : Channel {
                override val input: InputStream = ByteArrayInputStream(body)
                override val output: OutputStream = out
                override fun readTimeout(millis: Int) { timeouts += millis }
                override fun close() {
                    closes++
                    if (failClose) throw java.io.IOException("fixture close failure")
                }
            }
        }

        fun sent(): String = written.joinToString("\u0000") { it.toString(Charsets.ISO_8859_1.name()) }
    }

    /** Baseline 646: only a GameStream pairing step may wait minutes for one read; every other role keeps 20 s. */
    @Test fun onlyThePairingRoleWaitsLongForARead() {
        val ok = "HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\nok"
        for (role in BodyRole.entries.filter { it != BodyRole.Package }) {
            val wire = Wire(ok)
            client(wire).get(request("https://api.example.com/x", role))
            val expected = if (role == BodyRole.Pairing) 180_000 else BoundedHttps.READ_TIMEOUT_MS
            assertEquals("$role opens with its read wait", listOf(expected), wire.openReadTimeouts)
            assertTrue("$role reads within its wait: ${wire.timeouts}", wire.timeouts.all { it <= expected })
        }
        assertEquals(BoundedHttps.READ_TIMEOUT_MS, BodyRole.Package.readTimeoutMillis)
    }

    private fun resolver(vararg addresses: String): HostResolver =
        HostResolver { addresses.map { InetAddress.getByName(it) } }

    private val publicHost = resolver("93.184.216.34")

    private fun client(wire: Wire, resolve: HostResolver = publicHost, clock: () -> Long = { 0L }) =
        BoundedHttps(resolve, wire, clock) { 1_445_412_390_000L }

    private fun request(url: String, role: BodyRole = BodyRole.Api, scope: ProviderNetworkScope = ProviderNetworkScope.PublicInternet,
        credential: ScopedCredential? = null, agent: String = "GoldenageRetro/test") =
        HttpsRequest(HttpsTarget.parse(url)!!, role, agent, scope, credential)

    private fun connection(auth: ProviderAuthentication, origin: String = "https://api.example.com", header: String? = null,
        enabled: Boolean = true) = ProviderConnection.create(UUID.randomUUID(), "Fixture", enabled, origin,
        ProviderNetworkScope.PublicInternet, auth, header)!!

    private fun bearer(origin: String = "https://api.example.com") =
        ScopedCredential.of(connection(ProviderAuthentication.Bearer, origin), canary.toByteArray())!!

    // Redirects and throttling: returned, never followed, never retried.

    @Test fun everyRedirectIsReturnedNotFollowed() {
        for (status in listOf(300, 301, 302, 303, 304, 307, 308)) {
            val wire = Wire("HTTP/1.1 $status Moved\r\nLocation: https://evil.example/steal\r\nContent-Length: 0\r\n\r\n")
            val result = client(wire).get(request("https://api.example.com/x", credential = bearer()))
            assertTrue("$result", result is HttpsResult.Redirected)
            result as HttpsResult.Redirected
            assertEquals(status, result.status)
            assertEquals("the caller is told where, to judge it itself", "https://evil.example/steal", result.location)
            assertEquals("one connection", 1, wire.opened.size)
            assertEquals("one request", 1, wire.written.size)
            assertFalse("the Location is not rendered", result.toString().contains("evil"))
        }
    }

    @Test fun aRedirectsLocationIsKeptOnlyWithinItsBounds() {
        fun location(fields: String): String? {
            val wire = Wire("HTTP/1.1 302 Found\r\n${fields}Content-Length: 0\r\n\r\n")
            return (client(wire).get(request("https://api.example.com/x")) as HttpsResult.Redirected).location
        }
        val longest = "https://cdn.example.com/" + "a".repeat(HttpWire.MAX_LOCATION - 24)
        assertEquals(HttpWire.MAX_LOCATION, longest.length)
        assertEquals(longest, location("Location: $longest\r\n"))
        assertEquals("/relative?q=1", location("Location:   /relative?q=1  \r\n"))
        assertNull("absent", location(""))
        assertNull("empty", location("Location: \r\n"))
        assertNull("repeated", location("Location: https://a.example/\r\nLocation: https://a.example/\r\n"))
        assertNull("one character too long", location("Location: ${longest}b\r\n"))
        assertNull("a blank inside", location("Location: https://a.example/x y\r\n"))
        assertNull("a tab inside", location("Location: https://a.example/x\ty\r\n"))
        assertNull("beyond ASCII", location("Location: https://a.example/é\r\n"))
        assertEquals(2_048, HttpWire.MAX_LOCATION)
    }

    // Streaming downloads (baseline 495): the same reader, a caller's sink, never the whole body in memory.

    /** A sink that keeps what it was given, piece by piece. */
    private class Pieces {
        val bytes = ByteArrayOutputStream()
        val sizes = mutableListOf<Int>()
        val sink: (ByteArray, Int) -> Unit = { piece, count -> bytes.write(piece, 0, count); sizes += count }
    }

    private fun download(wire: Wire, pieces: Pieces, maxBytes: Long, role: BodyRole = BodyRole.Package) =
        client(wire).download(request("https://cdn.example.com/app.apk", role), maxBytes, pieces.sink)

    @Test fun aDownloadStreamsItsBodyInBoundedPiecesAndKeepsItsHeaders() {
        val body = ByteArray(5 * 1024 * 1024 + 7) { (it % 251).toByte() }
        val text = String(body, Charsets.ISO_8859_1)
        for (framing in listOf("Content-Length: ${body.size}\r\n\r\n$text",
            "Transfer-Encoding: chunked\r\n\r\n${Integer.toHexString(body.size - 7)}\r\n${text.dropLast(7)}\r\n7\r\n${text.takeLast(7)}\r\n0\r\n\r\n",
            "\r\n$text")) {
            val pieces = Pieces()
            val result = download(Wire("HTTP/1.1 200 OK\r\nETag: \"v1\"\r\n$framing"), pieces, body.size.toLong())
            assertTrue("$result", result is HttpsResult.Answered)
            result as HttpsResult.Answered
            assertEquals(200, result.status)
            assertEquals("\"v1\"", result.header("etag"))
            assertEquals("the body went to the sink, not the result", 0, result.body.size)
            assertArrayEquals(body, pieces.bytes.toByteArray())
            assertTrue("pieces are at most the reader's buffer: ${pieces.sizes.maxOrNull()}", pieces.sizes.all { it in 1..16 * 1024 })
        }
    }

    @Test fun aDownloadOverItsCapIsRefusedAndTheSinkNeverPassesIt() {
        val cap = 100_000L
        val declared = Pieces()
        val tooLong = download(Wire("HTTP/1.1 200 OK\r\nContent-Length: ${cap + 1}\r\n\r\n" + "x".repeat(cap.toInt() + 1)), declared, cap)
        assertEquals(HttpsResult.Failed(Failure.TooLarge, "BodyTooLargeException"), tooLong)
        assertEquals("a declared length is refused before any byte reaches the sink", 0, declared.bytes.size())
        val chunked = Pieces()
        val chunks = "Transfer-Encoding: chunked\r\n\r\n" + "c350\r\n${"y".repeat(50_000)}\r\n".repeat(3) + "0\r\n\r\n"
        assertEquals(Failure.TooLarge, (download(Wire("HTTP/1.1 200 OK\r\n$chunks"), chunked, cap) as HttpsResult.Failed).failure)
        assertEquals("a chunk that would pass the cap is refused before its bytes", 100_000, chunked.bytes.size())
        val endless = Pieces()
        assertEquals(Failure.TooLarge, (download(Wire("HTTP/1.1 200 OK\r\n\r\n" + "z".repeat(300_000)), endless, cap) as HttpsResult.Failed).failure)
        assertTrue("an undelimited body stops at the cap: ${endless.bytes.size()}", endless.bytes.size() <= cap)
        val exact = Pieces()
        assertTrue(download(Wire("HTTP/1.1 200 OK\r\n\r\n" + "z".repeat(cap.toInt())), exact, cap) is HttpsResult.Answered)
        assertEquals(cap, exact.bytes.size().toLong())
    }

    @Test fun onlyASuccessReachesTheSink() {
        val missing = Pieces()
        val notFound = download(Wire("HTTP/1.1 404 Not Found\r\nContent-Length: 9\r\n\r\nnot found"), missing, 1_000)
        assertArrayEquals("an error body stays in the result, within its cap", "not found".toByteArray(), (notFound as HttpsResult.Answered).body)
        val overError = download(Wire("HTTP/1.1 500 Oops\r\nContent-Length: ${BodyRole.Package.errorCap + 1}\r\n\r\n"), missing, 1_000)
        assertEquals(Failure.TooLarge, (overError as HttpsResult.Failed).failure)
        assertTrue(download(Wire("HTTP/1.1 429 Slow\r\nRetry-After: 5\r\nContent-Length: 4\r\n\r\nslow"), missing, 1_000) is HttpsResult.Throttled)
        val moved = download(Wire("HTTP/1.1 302 Found\r\nLocation: https://cdn.example.com/b\r\nContent-Length: 4\r\n\r\nmove"), missing, 1_000)
        assertEquals("https://cdn.example.com/b", (moved as HttpsResult.Redirected).location)
        assertEquals(0, missing.bytes.size())
    }

    @Test fun aSinkThatFailsEndsTheDownloadAsItsOwnFailure() {
        val wire = Wire("HTTP/1.1 200 OK\r\nContent-Length: 40000\r\n\r\n" + "s".repeat(40_000))
        var calls = 0
        val result = client(wire).download(request("https://cdn.example.com/a", BodyRole.Package), 40_000) { _, _ ->
            calls++
            throw java.io.IOException("disk full")
        }
        assertEquals(HttpsResult.Failed(Failure.Io, "IOException"), result)
        assertEquals("nothing more after the sink failed", 1, calls)
        assertEquals("the channel is closed", 1, wire.closes)
        assertEquals("never retried", 1, wire.written.size)
    }

    @Test fun aDownloadKeepsEveryRequestRule() {
        val wire = Wire("HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n")
        assertEquals(HttpsResult.Refused(Refusal.Destination, AddressKind.Loopback), client(wire, resolver("127.0.0.1"))
            .download(request("https://cdn.example.com/a", BodyRole.Package), 10) { _, _ -> })
        assertTrue(wire.opened.isEmpty())
        val credential = bearer()
        val elsewhere = Wire("HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n")
        client(elsewhere).download(request("https://cdn.example.com/a", BodyRole.Package, credential = credential), 10) { _, _ -> }
        assertFalse(elsewhere.sent().contains(canary))
        var now = 0L
        val slow = Wire("HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n")
        val late = client(slow, publicHost) { now.also { now += BodyRole.Package.deadlineMillis * 1_000_000 } }
        assertEquals(HttpsResult.Failed(Failure.Timeout, "DeadlineException"),
            late.download(request("https://cdn.example.com/a", BodyRole.Package), 10) { _, _ -> })
    }

    @Test fun aPackageIsOnlyStreamedAndADownloadCapStaysWithinItsRole() {
        assertEquals(256 * 1024 * 1024, BodyRole.Package.successCap)
        assertEquals(16 * 1024, BodyRole.Package.errorCap)
        assertEquals("Media's rate applied to 256 MiB", BodyRole.Media.deadlineMillis * 256 / 40, BodyRole.Package.deadlineMillis)
        val wire = Wire("HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n")
        val refusals = listOf(
            { client(wire).get(request("https://cdn.example.com/a", BodyRole.Package)) },
            { client(wire).download(request("https://cdn.example.com/a", BodyRole.Package), BodyRole.Package.successCap + 1L) { _, _ -> } },
            { client(wire).download(request("https://cdn.example.com/a", BodyRole.Api), BodyRole.Api.successCap + 1L) { _, _ -> } },
            { client(wire).download(request("https://cdn.example.com/a", BodyRole.Api), 0) { _, _ -> } },
        )
        for (attempt in refusals) assertTrue(runCatching { attempt() }.exceptionOrNull() is IllegalArgumentException)
        assertTrue("nothing was opened for a refused call", wire.opened.isEmpty())
    }

    @Test fun throttlesAreTypedWithBoundedAdviceAndNotRetried() {
        for (status in listOf(429, 430, 503)) {
            val wire = Wire("HTTP/1.1 $status Slow Down\r\nRetry-After: 120\r\nContent-Length: 9\r\n\r\nquota hit")
            val result = client(wire).get(request("https://api.example.com/x"))
            assertTrue("$result", result is HttpsResult.Throttled)
            result as HttpsResult.Throttled
            assertEquals(status, result.status)
            assertEquals(120L, result.retryAfter?.seconds)
            assertArrayEquals("quota hit".toByteArray(), result.body)
            assertEquals("never retried", 1, wire.written.size)
        }
        val dated = Wire("HTTP/1.1 429 Too Many\r\nRetry-After: Wed, 21 Oct 2015 07:28:00 GMT\r\nContent-Length: 0\r\n\r\n")
        assertEquals(90L, (client(dated).get(request("https://api.example.com/x")) as HttpsResult.Throttled).retryAfter?.seconds)
        val absent = Wire("HTTP/1.1 503 Busy\r\nRetry-After: soon\r\nContent-Length: 0\r\n\r\n")
        assertNull((client(absent).get(request("https://api.example.com/x")) as HttpsResult.Throttled).retryAfter)
    }

    // A host that asked for less is not asked again until its pause ends, across restarts (baseline 519, INV-434).

    @get:Rule val folder = TemporaryFolder()

    private var wallNow = 1_800_000_000_000L

    private fun paused(wire: Wire, resolve: HostResolver = publicHost) =
        BoundedHttps(resolve, wire, { 0L }, ProviderPauses(folder.root) { wallNow }) { wallNow }

    @Test fun aThrottledHostIsNotAskedAgainUntilItsPauseEnds() {
        val wire = Wire("HTTP/1.1 429 Slow Down\r\nRetry-After: 120\r\nContent-Length: 0\r\n\r\n",
            "HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\nok")
        var resolved = 0
        val counting = HostResolver { resolved++; listOf(InetAddress.getByName("93.184.216.34")) }
        assertTrue(paused(wire, counting).get(request("https://api.example.com/x")) is HttpsResult.Throttled)
        // A restarted process: a new client and a new record over the same folder.
        val again = paused(wire, counting).get(request("https://api.example.com/y"))
        assertEquals(HttpsResult.Paused(wallNow + 120_000), again)
        assertEquals("nothing was sent while paused", 1, wire.written.size)
        assertEquals("the paused host was not even resolved", 1, resolved)
        wallNow += 120_000
        val answered = paused(wire, counting).get(request("https://api.example.com/z"))
        assertTrue("$answered", answered is HttpsResult.Answered)
        assertEquals(2, wire.written.size)
    }

    @Test fun anAnswerFromAnotherHostNeverClearsAPause() {
        val wire = Wire("HTTP/1.1 503 Busy\r\nContent-Length: 0\r\n\r\n", "HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\nok")
        val client = paused(wire)
        assertTrue(client.get(request("https://api.example.com/x")) is HttpsResult.Throttled)
        assertTrue(client.get(request("https://media.example.com/a.png", BodyRole.Media)) is HttpsResult.Answered)
        assertEquals("no readable advice is a one-minute pause, kept after another host answered",
            HttpsResult.Paused(wallNow + 60_000), client.get(request("https://api.example.com/x")))
        assertEquals(2, wire.written.size)
    }

    @Test fun withoutPausesNothingIsHeldBack() {
        val wire = Wire("HTTP/1.1 429 Slow Down\r\nRetry-After: 120\r\nContent-Length: 0\r\n\r\n")
        val client = client(wire)
        assertTrue(client.get(request("https://api.example.com/x")) is HttpsResult.Throttled)
        assertTrue(client.get(request("https://api.example.com/x")) is HttpsResult.Throttled)
        assertEquals(2, wire.written.size)
    }

    @Test fun otherStatusesAreAnsweredWithTheirRoleCaps() {
        val ok = client(Wire("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: 2\r\n\r\n{}"))
            .get(request("https://api.example.com/x")) as HttpsResult.Answered
        assertEquals(200, ok.status)
        assertEquals("application/json", ok.header("content-type"))
        assertArrayEquals("{}".toByteArray(), ok.body)
        val missing = client(Wire("HTTP/1.1 404 Not Found\r\nContent-Length: 4\r\n\r\nnone")).get(request("https://api.example.com/x"))
        assertEquals(404, (missing as HttpsResult.Answered).status)
    }

    @Test fun bodiesOverTheirRoleCapAreRefused() {
        val api = BodyRole.Api.successCap
        val overApi = Wire("HTTP/1.1 200 OK\r\n\r\n" + " ".repeat(api + 1))
        assertEquals(Failure.TooLarge, (client(overApi).get(request("https://api.example.com/x")) as HttpsResult.Failed).failure)
        val atApi = Wire("HTTP/1.1 200 OK\r\n\r\n" + " ".repeat(api))
        assertEquals(api, (client(atApi).get(request("https://api.example.com/x")) as HttpsResult.Answered).body.size)
        val error = BodyRole.Api.errorCap
        val overError = Wire("HTTP/1.1 500 Oops\r\nContent-Length: ${error + 1}\r\n\r\n")
        assertEquals(Failure.TooLarge, (client(overError).get(request("https://api.example.com/x")) as HttpsResult.Failed).failure)
        val throttled = Wire("HTTP/1.1 429 Slow\r\nContent-Length: ${error + 1}\r\n\r\n")
        assertEquals(Failure.TooLarge, (client(throttled).get(request("https://api.example.com/x")) as HttpsResult.Failed).failure)
        val media = Wire("HTTP/1.1 200 OK\r\nContent-Length: ${BodyRole.Media.successCap + 1}\r\n\r\n")
        assertEquals(Failure.TooLarge, (client(media).get(request("https://cdn.example.com/x", BodyRole.Media)) as HttpsResult.Failed).failure)
        assertEquals(4 * 1024 * 1024, BodyRole.Api.successCap)
        assertEquals(16 * 1024, BodyRole.Api.errorCap)
        assertEquals(40 * 1024 * 1024, BodyRole.Media.successCap)
    }

    @Test fun theChannelIsClosedOnceAndAFailingCloseKeepsTheAnswer() {
        val wire = Wire("HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\nok").apply { failClose = true }
        val result = client(wire).get(request("https://api.example.com/x"))
        assertTrue("$result", result is HttpsResult.Answered && result.status == 200)
        assertEquals(1, wire.closes)
        val broken = Wire("HTTP/1.1 200 OK\nbad")
        client(broken).get(request("https://api.example.com/x"))
        assertEquals("closed after a failure too", 1, broken.closes)
    }

    @Test fun aBrokenAnswerIsAProtocolFailure() {
        val result = client(Wire("HTTP/1.1 200 OK\nContent-Length: 0\n\n")).get(request("https://api.example.com/x"))
        assertEquals(HttpsResult.Failed(Failure.Protocol, "HttpProtocolException"), result)
    }

    // Destinations.

    @Test fun aForbiddenAddressIsRefusedBeforeAnyConnection() {
        val cases = mapOf("127.0.0.1" to AddressKind.Loopback, "169.254.169.254" to AddressKind.Metadata,
            "10.1.2.3" to AddressKind.Private, "::ffff:169.254.169.254" to AddressKind.Metadata, "fe80::1" to AddressKind.LinkLocal,
            "0.0.0.0" to AddressKind.Unspecified, "100.64.1.1" to AddressKind.SharedAddress)
        for ((address, kind) in cases) {
            val wire = Wire("HTTP/1.1 200 OK\r\n\r\n")
            val result = client(wire, resolver("93.184.216.34", address)).get(request("https://api.example.com/x", credential = bearer()))
            assertEquals(address, HttpsResult.Refused(Refusal.Destination, kind), result)
            assertTrue("nothing opened for $address", wire.opened.isEmpty())
        }
    }

    @Test fun theCheckedAddressIsTheOneConnected() {
        // A rebinding resolver answers public first and loopback after; only one lookup may happen.
        var lookups = 0
        val rebinding = HostResolver {
            lookups++
            listOf(InetAddress.getByName(if (lookups == 1) "93.184.216.34" else "127.0.0.1"))
        }
        val wire = Wire("HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n")
        assertTrue(client(wire, rebinding).get(request("https://rebind.example/x")) is HttpsResult.Answered)
        assertEquals(1, lookups)
        assertEquals(listOf("93.184.216.34"), wire.opened.map { it.hostAddress })
    }

    @Test fun aPrivateLanScopeReachesOnlyTheLan() {
        val lan = ProviderNetworkScope.ExplicitPrivateLan
        val home = Wire("HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n")
        assertTrue(client(home, resolver("192.168.1.20")).get(request("https://nas.example/x", scope = lan)) is HttpsResult.Answered)
        val outside = Wire("HTTP/1.1 200 OK\r\n\r\n")
        assertEquals(HttpsResult.Refused(Refusal.Destination, AddressKind.Public),
            client(outside, publicHost).get(request("https://nas.example/x", scope = lan)))
        assertTrue(outside.opened.isEmpty())
    }

    @Test fun anUnresolvedNameIsAFailureWithoutAConnection() {
        val wire = Wire("HTTP/1.1 200 OK\r\n\r\n")
        val result = client(wire, HostResolver { throw java.net.UnknownHostException("nowhere.example") }).get(request("https://nowhere.example/"))
        assertEquals(HttpsResult.Failed(Failure.Unresolved, "UnknownHostException"), result)
        assertTrue(wire.opened.isEmpty())
    }

    @Test fun anUnreachableAddressMovesOnButATlsRefusalIsFinal() {
        val two = resolver("93.184.216.34", "93.184.216.35")
        val reset = Wire("HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n").apply { failFirst = ConnectException("refused") }
        assertTrue(client(reset, two).get(request("https://api.example.com/x")) is HttpsResult.Answered)
        assertEquals(2, reset.opened.size)
        assertEquals("the request was sent once", 1, reset.written.size)
        val mitm = Wire("HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n").apply { failFirst = SSLHandshakeException("hostname mismatch") }
        assertEquals(HttpsResult.Failed(Failure.Tls, "SSLHandshakeException"), client(mitm, two).get(request("https://api.example.com/x")))
        assertEquals("no second address after a refused certificate", 1, mitm.opened.size)
    }

    // Time.

    @Test fun theTotalDeadlineEndsTheRequest() {
        var now = 0L
        val wire = Wire("HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n")
        val late = client(wire, publicHost) { now.also { now += BodyRole.Api.deadlineMillis * 1_000_000 } }
        assertEquals(HttpsResult.Failed(Failure.Timeout, "DeadlineException"), late.get(request("https://api.example.com/x")))
        val prompt = Wire("HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n")
        client(prompt).get(request("https://api.example.com/x"))
        assertTrue("reads wait at most the read timeout: ${prompt.timeouts}", prompt.timeouts.all { it <= BoundedHttps.READ_TIMEOUT_MS })
    }

    // Credentials.

    @Test fun aCredentialGoesOnlyToItsExactOrigin() {
        val credential = bearer()
        val elsewhere = listOf("https://cdn.example.com/x", "https://api.example.com:8443/x", "https://example.com/x",
            "https://api.example.com.evil.example/x", "https://evil.example/https://api.example.com/")
        for (url in elsewhere) {
            val wire = Wire("HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n")
            client(wire).get(request(url, credential = credential))
            assertEquals(url, 1, wire.written.size)
            assertFalse("$url received the secret", wire.sent().contains(canary))
            assertFalse(url, wire.sent().contains("Authorization", ignoreCase = true))
        }
        val home = Wire("HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n")
        client(home).get(request("https://API.example.com:443/x", credential = credential))
        assertEquals(1, Regex("Authorization: Bearer $canary\r\n").findAll(home.sent()).count())
    }

    @Test fun theSecretAppearsInNoRenderingOrFailure() {
        val credential = bearer()
        val url = "https://api.example.com/x?devpassword=$canary"
        val renderings = mutableListOf(credential.toString(), request(url, credential = credential).toString(),
            HttpsTarget.parse(url).toString(), connection(ProviderAuthentication.Bearer).toString())
        val outcomes = listOf(
            Wire("HTTP/1.1 302 Found\r\nLocation: https://evil.example/?k=$canary\r\n\r\n"),
            Wire("HTTP/1.1 200 OK\r\nContent-Length: 99\r\n\r\nshort"),
            Wire("HTTP/1.1 429 Slow\r\nRetry-After: $canary\r\nContent-Length: 0\r\n\r\n"),
            Wire("HTTP/1.1 200 OK\r\n").apply { failFirst = SSLHandshakeException("certificate for $canary") },
            Wire("garbage $canary\r\n\r\n"),
        )
        for (wire in outcomes) renderings += client(wire).get(request(url, credential = credential)).toString()
        renderings += client(Wire(""), resolver("127.0.0.1")).get(request(url, credential = credential)).toString()
        renderings += client(Wire("HTTP/1.1 301 Moved\r\nLocation: https://evil.example/?k=$canary\r\n\r\n"))
            .download(request(url, BodyRole.Package, credential = credential), 10) { _, _ -> }.toString()
        renderings += client(Wire("HTTP/1.1 200 OK\r\nX-Echo: $canary\r\nContent-Length: 1\r\n\r\n$canary"))
            .download(request(url, BodyRole.Package, credential = credential), 100) { _, _ -> }.toString()
        for (text in renderings) assertFalse(text, text.contains(canary) || text.contains("example"))
    }

    @Test fun eachAuthenticationFormIsBuiltExactly() {
        val header = ScopedCredential.of(connection(ProviderAuthentication.HeaderToken, header = "x-api-key"), canary.toByteArray())!!
        val basic = ScopedCredential.of(connection(ProviderAuthentication.Basic), "user:pa ss".toByteArray())!!
        val target = HttpsTarget.parse("https://api.example.com/")!!
        assertEquals("x-api-key: $canary\r\n", header.headerFor(target)!!.toString(Charsets.US_ASCII))
        assertEquals("Authorization: Basic ${Base64.getEncoder().encodeToString("user:pa ss".toByteArray())}\r\n",
            basic.headerFor(target)!!.toString(Charsets.US_ASCII))
        header.close()
        assertTrue("closed credentials hold no secret", header.headerFor(target)!!.all { it.toInt() == 0 })
    }

    @Test fun unsafeOrUnusableCredentialsAreNotBuilt() {
        val bearer = connection(ProviderAuthentication.Bearer)
        for (secret in listOf("a\r\nX-Injected: 1", "with space", "tab\t", "", "é", "x".repeat(ScopedCredential.MAX_SECRET_BYTES + 1))) {
            assertNull(secret, ScopedCredential.of(bearer, secret.toByteArray()))
        }
        val basic = connection(ProviderAuthentication.Basic)
        for (secret in listOf("no-colon", ":leading", "us\ner:pw", "user:p\u0000w")) assertNull(secret, ScopedCredential.of(basic, secret.toByteArray()))
        assertNull(ScopedCredential.of(connection(ProviderAuthentication.None), canary.toByteArray()))
        assertNull(ScopedCredential.of(connection(ProviderAuthentication.Bearer, enabled = false), canary.toByteArray()))
        val owned = canary.toByteArray()
        val credential = ScopedCredential.of(bearer, owned)!!
        owned.fill(0)
        assertTrue("the credential owns its copy",
            credential.headerFor(HttpsTarget.parse("https://api.example.com/")!!)!!.toString(Charsets.US_ASCII).contains(canary))
    }

    /** Baseline 1087: an unsafe extra header is refused before any connection; a safe POST is written whole. */
    @Test fun anUnsafeExtraHeaderIsRefusedBeforeAnythingAndASafePostIsSent() {
        val refused = Wire("HTTP/1.1 200 OK\r\n\r\n")
        val target = HttpsTarget.parse("https://api.example.com/v4/games")!!
        assertEquals(HttpsResult.Refused(Refusal.Body), client(refused).get(HttpsRequest(target, BodyRole.Api, "Agent/1",
            header = "Client-ID" to "a\r\nHost: evil.example")))
        assertTrue(refused.opened.isEmpty())
        val wire = Wire("HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\n[]")
        val answer = client(wire).get(HttpsRequest(target, BodyRole.Api, "Agent/1", header = "Client-ID" to "abc",
            body = HttpsBody("text/plain", "fields name;".toByteArray())))
        assertTrue("$answer", answer is HttpsResult.Answered && answer.status == 200)
        val sent = wire.sent()
        assertTrue(sent, sent.startsWith("POST /v4/games HTTP/1.1\r\n") && sent.contains("Client-ID: abc\r\n") &&
            sent.endsWith("Content-Length: 12\r\n\r\nfields name;"))
    }

    @Test fun anUnsafeUserAgentIsRefusedBeforeAnything() {
        val wire = Wire("HTTP/1.1 200 OK\r\n\r\n")
        assertEquals(HttpsResult.Refused(Refusal.UserAgent),
            client(wire).get(request("https://api.example.com/x", agent = "Agent\r\nAuthorization: Bearer x")))
        assertTrue(wire.opened.isEmpty())
    }
}
