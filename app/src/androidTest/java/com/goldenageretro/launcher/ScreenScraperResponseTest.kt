/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.launcher.scrape.ResponseTooLargeException
import com.goldenageretro.launcher.scrape.ScraperResult
import com.goldenageretro.launcher.scrape.ScreenScraperClient
import com.goldenageretro.launcher.scrape.ScreenScraperStreams
import java.io.IOException
import java.io.InputStream
import java.net.URL
import java.security.cert.Certificate
import javax.net.ssl.HttpsURLConnection
import org.json.JSONException
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

// T-case coverage (baseline 649): T25 (INV-25).
/**
 * Bounded ScreenScraper answers (baseline 121; INV-09/48/49/90/199): every response body is read through one capped
 * reader that takes at most its cap plus one byte and keeps at most the cap, whatever the stream or its advertised
 * length says, and a body that does not fit is never truncated into an answer. The status and body classification is
 * exercised through the client's own response consumer on a test-owned connection: finite generated streams and
 * synthetic JSON only, no network, no credentials, no timing and no user files.
 */
@RunWith(AndroidJUnit4::class)
class ScreenScraperResponseTest {
    /**
     * A finite generated stream of [size] bytes, [prefix] first and then [filler], counting every byte it hands out.
     * [chunk] caps each bulk read; [zeroBulk] makes every bulk read return 0; [failAt] throws once that many bytes are
     * out; [claimed] is what available() says, which no reader may trust.
     */
    private class Body(private val size: Int, private val prefix: ByteArray = ByteArray(0),
        private val filler: Byte = 'x'.code.toByte(), private val chunk: Int = Int.MAX_VALUE,
        private val zeroBulk: Boolean = false, private val failAt: Int = -1, private val claimed: Int = 0) :
        InputStream() {
        var visits = 0
            private set
        var bulkReads = 0
            private set
        var scalarReads = 0
            private set
        var closed = false
            private set

        private fun at(index: Int): Byte = if (index < prefix.size) prefix[index] else filler
        private fun failNow() { if (failAt in 0..visits) throw IOException("fixture read failure") }

        override fun read(): Int {
            scalarReads++
            failNow()
            if (visits >= size) return -1
            return at(visits++).toInt() and 0xff
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            bulkReads++
            if (len == 0 || zeroBulk) return 0
            failNow()
            // Nothing to give only at the end: a failure point already reached has thrown above.
            val n = minOf(len, chunk, size - visits, if (failAt >= 0) failAt - visits else Int.MAX_VALUE)
            for (i in 0 until n) b[off + i] = at(visits + i)
            visits += n.coerceAtLeast(0)
            return if (n <= 0) -1 else n
        }

        override fun available(): Int = claimed
        override fun close() { closed = true }
    }

    /** A test-owned connection: [code], one body stream, and an advertised [length]; it never touches a network. */
    private class Connection(private val code: Int, private val body: InputStream?, private val length: Long = -1) :
        HttpsURLConnection(URL("https://${ScreenScraperClient.HOST}/api2/fixture.php")) {
        var inputs = 0
            private set
        var errors = 0
            private set

        override fun getResponseCode(): Int = code
        override fun getInputStream(): InputStream {
            inputs++
            if (code !in 200..299) throw IOException("fixture: no success body")
            return body ?: throw IOException("fixture: no body")
        }
        override fun getErrorStream(): InputStream? = if (code in 200..299) null else body.also { errors++ }
        override fun getContentLength(): Int = length.coerceIn(-1, Int.MAX_VALUE.toLong()).toInt()
        override fun getContentLengthLong(): Long = length
        override fun connect() = Unit
        override fun disconnect() = Unit
        override fun usingProxy(): Boolean = false
        override fun getCipherSuite(): String = "fixture"
        override fun getLocalCertificates(): Array<Certificate>? = null
        override fun getServerCertificates(): Array<Certificate> = emptyArray()
    }

    private fun json(text: String) = text.toByteArray(Charsets.UTF_8)
    private fun body(text: String, chunk: Int = Int.MAX_VALUE) = json(text).let { Body(it.size, it, chunk = chunk) }
    private val servers = """{"response":{"serveurs":{"nbscrapeurs":"7"}}}"""

    /** The client's response consumer on [connection], counting how often its reader is called. */
    private class Answer(connection: Connection, read: (JSONObject) -> String = { it.getJSONObject("response")
        .getJSONObject("serveurs").getString("nbscrapeurs") }) {
        var calls = 0
            private set
        val result: ScraperResult<String> = ScreenScraperClient.respond(connection) { calls++; read(it) }
    }

    private fun tooLarge(block: () -> Unit): Throwable? = runCatching(block).exceptionOrNull()

    // The capped reader.

    @Test fun anEmptyStreamReadsAsEmpty() {
        val input = Body(0)
        assertArrayEquals(ByteArray(0), ScreenScraperStreams.readCapped(input, 16))
        assertEquals(0, input.visits)
    }

    @Test fun aBodyBelowTheCapIsReadWhole() {
        val input = body("short body ✓")
        assertArrayEquals(json("short body ✓"), ScreenScraperStreams.readCapped(input, 64))
        assertEquals(json("short body ✓").size, input.visits)
    }

    @Test fun aBodyOfExactlyTheCapIsReadWhole() {
        val input = Body(64)
        assertEquals(64, ScreenScraperStreams.readCapped(input, 64).size)
        assertEquals("the sentinel read found the end, nothing more", 64, input.visits)
    }

    @Test fun oneByteOverTheCapIsRefusedWithoutItsContent() {
        val input = Body(65, json("secret-body"))
        val failure = tooLarge { ScreenScraperStreams.readCapped(input, 64) }
        assertTrue("$failure", failure is ResponseTooLargeException)
        assertFalse("no body text is carried", failure?.message.orEmpty().contains("secret"))
        assertEquals(65, input.visits)
    }

    @Test fun aLargeFiniteStreamIsReadOnlyToTheCapPlusOne() {
        val input = Body(1_000_000)
        assertTrue(tooLarge { ScreenScraperStreams.readCapped(input, 1_000) } is ResponseTooLargeException)
        assertEquals(1_001, input.visits)
    }

    @Test fun shortReadsAreJoinedAndStillBounded() {
        val text = "a body handed out three bytes at a time"
        assertArrayEquals(json(text), ScreenScraperStreams.readCapped(body(text, chunk = 3), 64))
        val long = Body(500, chunk = 3)
        assertTrue(tooLarge { ScreenScraperStreams.readCapped(long, 100) } is ResponseTooLargeException)
        assertEquals(101, long.visits)
    }

    @Test fun zeroByteBulkReadsMakeScalarProgressAndStayBounded() {
        val small = Body(10, zeroBulk = true)
        assertEquals(10, ScreenScraperStreams.readCapped(small, 64).size)
        assertTrue("scalar reads made the progress: ${small.scalarReads}", small.scalarReads in 10..11)
        assertTrue("no spin: ${small.bulkReads}", small.bulkReads <= 11)
        val large = Body(10_000, zeroBulk = true)
        assertTrue(tooLarge { ScreenScraperStreams.readCapped(large, 64) } is ResponseTooLargeException)
        assertEquals(65, large.visits)
        assertTrue("no spin: ${large.bulkReads}", large.bulkReads <= 65)
    }

    @Test fun aReadFailurePropagatesAsItself() {
        val input = Body(1_000, failAt = 40)
        val failure = tooLarge { ScreenScraperStreams.readCapped(input, 64) }
        assertTrue("$failure", failure is IOException && failure !is ResponseTooLargeException)
        assertEquals(40, input.visits)
    }

    @Test fun aCapBelowOneIsRefusedBeforeReading() {
        for (cap in listOf(0, -1, Int.MIN_VALUE)) {
            val input = Body(10)
            assertTrue("$cap", tooLarge { ScreenScraperStreams.readCapped(input, cap) } is IllegalArgumentException)
            assertEquals("$cap", 0, input.visits + input.bulkReads + input.scalarReads)
        }
    }

    @Test fun availableIsNeverTrusted() {
        val boasting = Body(20, claimed = Int.MAX_VALUE)
        assertEquals(20, ScreenScraperStreams.readCapped(boasting, 64).size)
        val modest = Body(5_000, claimed = 0)
        assertTrue(tooLarge { ScreenScraperStreams.readCapped(modest, 64) } is ResponseTooLargeException)
        assertEquals(65, modest.visits)
    }

    // The response consumer.

    @Test fun aValid200GivesTheReadersValue() {
        val answer = Answer(Connection(200, body(servers)))
        assertEquals(ScraperResult.Ok("7"), answer.result)
        assertEquals(1, answer.calls)
    }

    @Test fun aValid201IsAlsoSuccess() {
        assertEquals(ScraperResult.Ok("7"), Answer(Connection(201, body(servers))).result)
    }

    @Test fun unicodeIsDecodedAsUtf8() {
        val title = "Ōkami ✓ ナ 🎮 Ça"
        val answer = Answer(Connection(200, body("""{"response":{"jeu":{"nom":"$title"}}}""")),
            read = { it.getJSONObject("response").getJSONObject("jeu").getString("nom") })
        assertEquals(ScraperResult.Ok(title), answer.result)
    }

    @Test fun anEmpty200IsUnreadableAndNeverCallsTheReader() {
        val answer = Answer(Connection(200, Body(0)))
        assertEquals(ScraperResult.Unreachable("unreadable answer"), answer.result)
        assertEquals(0, answer.calls)
    }

    @Test fun aMalformed200IsUnreadableAndNeverCallsTheReader() {
        val answer = Answer(Connection(200, body("""{"response":{"serveurs":""")))
        assertEquals(ScraperResult.Unreachable("unreadable answer"), answer.result)
        assertEquals(0, answer.calls)
    }

    @Test fun aReaderJsonFailureIsUnreadable() {
        val answer = Answer(Connection(200, body("""{"response":{}}""")))
        assertEquals(ScraperResult.Unreachable("unreadable answer"), answer.result)
        assertEquals(1, answer.calls)
    }

    @Test fun aSuccessStreamIsClosed() {
        val stream = body(servers)
        Answer(Connection(200, stream))
        assertTrue(stream.closed)
    }

    @Test fun aFailingSuccessStreamIsClosedAndUnreachable() {
        val stream = Body(1_000, json(servers), failAt = 10)
        val answer = Answer(Connection(200, stream))
        assertEquals(ScraperResult.Unreachable("IOException"), answer.result)
        assertEquals(0, answer.calls)
        assertTrue(stream.closed)
    }

    @Test fun aSuccessBodyOverTheApiLimitIsRefusedNotTruncated() {
        // Valid JSON, then spaces: cut at the limit it would still parse, so only refusing it keeps it from success.
        val limit = ScreenScraperClient.API_LIMIT
        val stream = Body(limit + 4_096, json(servers), filler = ' '.code.toByte())
        val answer = Answer(Connection(200, stream))
        assertEquals(ScraperResult.Unreachable("ResponseTooLargeException"), answer.result)
        assertEquals("never truncated into an answer", 0, answer.calls)
        assertEquals(limit + 1, stream.visits)
        assertTrue(stream.closed)
    }

    @Test fun aLowContentLengthCannotLetALargeBodyThrough() {
        val limit = ScreenScraperClient.API_LIMIT
        val stream = Body(limit + 100, json(servers), filler = ' '.code.toByte())
        val answer = Answer(Connection(200, stream, length = 10))
        assertEquals(ScraperResult.Unreachable("ResponseTooLargeException"), answer.result)
        assertEquals(0, answer.calls)
        assertEquals(limit + 1, stream.visits)
    }

    @Test fun aHighContentLengthDoesNotRefuseASmallBody() {
        val answer = Answer(Connection(200, body(servers), length = 100L * 1024 * 1024 * 1024))
        assertEquals(ScraperResult.Ok("7"), answer.result)
    }

    @Test fun a401IsAWrongLogin() {
        assertEquals(ScraperResult.WrongLogin, Answer(Connection(401, body("synthetic refusal"))).result)
    }

    @Test fun a403AboutTheLoginIsAWrongLogin() {
        val answer = Answer(Connection(403, body("Erreur de login : Vérifier vos Identifiants (synthetic)")))
        assertEquals(ScraperResult.WrongLogin, answer.result)
        assertEquals(0, answer.calls)
    }

    @Test fun anOrdinary403IsRefusedWithItsText() {
        assertEquals(ScraperResult.Refused(403, "synthetic: API closed for this software"),
            Answer(Connection(403, body("  synthetic: API closed for this software \n"))).result)
    }

    @Test fun a404IsNotFound() {
        assertEquals(ScraperResult.NotFound, Answer(Connection(404, body("synthetic: game not found"))).result)
    }

    @Test fun a429IsRefusedWithItsCode() {
        assertEquals(ScraperResult.Refused(429, "synthetic: too many requests"),
            Answer(Connection(429, body("synthetic: too many requests"))).result)
    }

    @Test fun aRefusedResponseDoesNotExposeAnEchoedRequestUrl() {
        val echoed = "https://api.screenscraper.fr/api2/ssuserInfos.php?ssid=synthetic&sspassword=canary"
        val answer = Answer(Connection(429, body(echoed)))
        assertEquals(ScraperResult.Refused(429, ""), answer.result)
    }

    @Test fun a500IsRefusedWithItsCodeAndBoundedText() {
        val answer = Answer(Connection(500, body("e".repeat(1_000))))
        assertEquals(ScraperResult.Refused(500, "e".repeat(200)), answer.result)
    }

    @Test fun anAbsentErrorStreamIsRefusedWithoutText() {
        assertEquals(ScraperResult.Refused(500, ""), Answer(Connection(500, null)).result)
        assertEquals(ScraperResult.WrongLogin, Answer(Connection(401, null)).result)
    }

    @Test fun anErrorStreamIsClosed() {
        val stream = body("synthetic: quota")
        val connection = Connection(429, stream)
        Answer(connection)
        assertTrue(stream.closed)
        assertEquals("the success stream is never asked for", 0, connection.inputs)
    }

    @Test fun anErrorBodyOverItsLimitIsUnreachable() {
        val limit = ScreenScraperClient.ERROR_LIMIT
        val stream = Body(limit + 1_000, json("identifiant"))
        val answer = Answer(Connection(403, stream))
        assertEquals(ScraperResult.Unreachable("ResponseTooLargeException"), answer.result)
        assertEquals(0, answer.calls)
        assertEquals(limit + 1, stream.visits)
        assertTrue(stream.closed)
    }

    @Test fun aFailingErrorStreamIsUnreachable() {
        val stream = Body(1_000, failAt = 5)
        val answer = Answer(Connection(500, stream))
        assertEquals(ScraperResult.Unreachable("IOException"), answer.result)
        assertTrue(stream.closed)
    }

    @Test fun theReaderRunsExactlyOnceAndNothingIsRetried() {
        val connection = Connection(200, body(servers))
        val ok = Answer(connection)
        assertEquals(1, ok.calls)
        assertEquals("one body request", 1, connection.inputs)
        val failing = Connection(200, body(servers))
        val refused = Answer(failing, read = { throw JSONException("synthetic reader failure") })
        assertEquals(ScraperResult.Unreachable("unreadable answer"), refused.result)
        assertEquals("no retry after the reader fails", 1, refused.calls)
        assertEquals(1, failing.inputs)
    }
}
