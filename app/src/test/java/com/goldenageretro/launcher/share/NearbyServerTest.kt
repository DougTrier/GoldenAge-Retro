/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.share

import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.ConnectException
import java.net.InetAddress
import java.net.Socket
import java.security.MessageDigest
import kotlin.random.Random

/**
 * INV-665, INV-666 (baseline 1063): the nearby server over a real socket on this machine's loopback, as a browser
 * speaks to it. The served file is a real file of random bytes; nothing is mocked.
 */
class NearbyServerTest {
    private val loopback = InetAddress.getLoopbackAddress()
    private lateinit var file: File
    private lateinit var bytes: ByteArray
    private lateinit var sha: String
    private lateinit var server: NearbyServer

    @Before fun open() {
        bytes = Random(1063).nextBytes(300_000)
        file = File.createTempFile("nearby", ".apk").apply { writeBytes(bytes) }
        sha = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        server = NearbyServer(loopback, AppPackageFacts(file, file.length(), "1.0.0", 1, false, listOf("bc796207")), sha) { }
        server.start()
    }

    @After fun close() { server.stop(); file.delete() }

    private class Reply(val status: Int, val headers: Map<String, String>, val body: ByteArray) {
        val text get() = String(body, Charsets.UTF_8)
    }

    private fun get(path: String, vararg extra: Pair<String, String>, host: String = "${loopback.hostAddress}:${server.port}",
        method: String = "GET"): Reply {
        Socket(loopback, server.port).use { socket ->
            socket.soTimeout = 10_000
            val head = StringBuilder("$method $path HTTP/1.1\r\nHost: $host\r\nConnection: close\r\n" +
                "User-Agent: Mozilla/5.0 (Linux; Android 13)\r\n")
            extra.forEach { (k, v) -> head.append("$k: $v\r\n") }
            socket.getOutputStream().apply { write(head.append("\r\n").toString().toByteArray()); flush() }
            val all = socket.getInputStream().readBytes()
            val split = (0 until all.size - 3).first { all[it] == 13.toByte() && all[it + 1] == 10.toByte() && all[it + 2] == 13.toByte() && all[it + 3] == 10.toByte() }
            val lines = String(all, 0, split, Charsets.ISO_8859_1).split("\r\n")
            val headers = lines.drop(1).associate { it.substringBefore(':').lowercase() to it.substringAfter(':').trim() }
            return Reply(lines[0].split(' ')[1].toInt(), headers, all.copyOfRange(split + 4, all.size))
        }
    }

    private fun session(): String {
        val reply = get("/c/${server.code}")
        assertEquals(303, reply.status)
        return reply.headers.getValue("location")
    }

    @Test fun theRightCodeOpensASessionAndTheFileIsTheFile() {
        val page = session()
        assertTrue(page, page.matches(Regex("/s/[A-Za-z0-9_-]{22}/")))
        val html = get(page)
        assertEquals(200, html.status)
        assertTrue(html.text, "href=\"Goldenage-Retro-1.0.0.apk\"" in html.text)
        val file = get(page + "Goldenage-Retro-1.0.0.apk")
        assertEquals(200, file.status)
        assertEquals(AppPackage.MIME, file.headers["content-type"])
        assertEquals("\"$sha\"", file.headers["etag"])
        assertArrayEquals(bytes, file.body)
        // The typed route: the form's GET with the code as a field.
        assertEquals(303, get("/c?code=${server.code}").status)
    }

    /** A download resumes only against the same file: one range, and If-Range must be this file's ETag. */
    @Test fun aResumeIsOneRangeOfTheSameFile() {
        val url = session() + "Goldenage-Retro-1.0.0.apk"
        val part = get(url, "Range" to "bytes=1000-", "If-Range" to "\"$sha\"")
        assertEquals(206, part.status)
        assertEquals("bytes 1000-299999/300000", part.headers["content-range"])
        assertArrayEquals(bytes.copyOfRange(1000, bytes.size), part.body)
        val other = get(url, "Range" to "bytes=1000-", "If-Range" to "\"another\"")
        assertEquals(200, other.status)
        assertArrayEquals(bytes, other.body)
        val many = get(url, "Range" to "bytes=0-10,5-20,0-30")
        assertEquals(200, many.status)
        assertEquals(bytes.size, many.body.size)
    }

    @Test fun nothingButThePageAndTheFileIsAnswered() {
        val page = session()
        for (path in listOf(page + "../../etc/passwd", page + "base.apk", "/s/AAAAAAAAAAAAAAAAAAAAAA/", "/favicon.ico",
            "/s/", "/c/")) {
            val reply = get(path)
            assertTrue("$path ${reply.status}", reply.status == 404 || reply.status == 401 || reply.status == 403)
            assertNotEquals(path, bytes.size, reply.body.size)
        }
        assertEquals(405, get(page, method = "POST").status)
        // DNS rebinding: any other Host is refused, even with a live session.
        assertEquals(421, get(page, host = "attacker.example:${server.port}").status)
    }

    /** Five wrong codes replace the code; ten close the page (INV-666). */
    @Test fun wrongCodesReplaceThenLock() {
        val first = server.code
        repeat(5) { assertEquals(403, get("/c/000000".takeIf { first != "000000" } ?: "/c/111111").status) }
        val second = server.code
        assertNotEquals(first, second)
        assertEquals(303, get("/c/$second").status)
        repeat(5) { assertEquals(403, get("/c/abcdef").status) }
        assertTrue(server.locked)
        assertEquals(423, get("/c/${server.code}").status)
    }

    /**
     * Baseline 1064: Chrome made three requests for one download, and every one was counted. Only a download that sends
     * the file's last byte counts; a HEAD and a download broken off do not.
     */
    @Test fun onlyAFinishedDownloadCounts() {
        server.stop()
        val big = Random(1064).nextBytes(16 * 1024 * 1024)
        file.writeBytes(big)
        sha = MessageDigest.getInstance("SHA-256").digest(big).joinToString("") { "%02x".format(it) }
        server = NearbyServer(loopback, AppPackageFacts(file, file.length(), "1.0.0", 1, false, listOf("bc796207")), sha) { }
        server.start()
        val url = session() + "Goldenage-Retro-1.0.0.apk"
        assertEquals(200, get(url, method = "HEAD").status)
        Socket(loopback, server.port).use { socket ->
            socket.getOutputStream().apply {
                write("GET $url HTTP/1.1\r\nHost: ${loopback.hostAddress}:${server.port}\r\n\r\n".toByteArray()); flush()
            }
            socket.getInputStream().readNBytes(64 * 1024)
        }
        Thread.sleep(500)
        assertEquals("a HEAD and a broken-off download", 0, server.downloads)
        assertEquals(big.size, get(url).body.size)
        assertEquals(1, server.downloads)
    }

    /**
     * INV-675 (baseline 1069): "installed" only when the new copy reports the very file sent, once per session, however
     * often it reports; a different file is said so, and nothing but a well-formed SHA-256 in a live session counts.
     */
    @Test fun onlyTheVeryFileSentCountsAsInstalled() {
        val page = session()
        val token = page.removePrefix("/s/").removeSuffix("/")
        val html = get(page).text
        assertTrue(html, "intent://report?to=${loopback.hostAddress}:${server.port}&amp;s=$token#Intent;scheme=goldenage-share;" +
            "package=com.goldenageretro.launcher;" in html)
        assertEquals(0, server.installed)
        repeat(3) { assertEquals(200, get(page + "installed/$sha").status) }
        assertEquals("one session, reported three times", 1, server.installed)
        val other = session()
        assertEquals(409, get(other + "installed/" + "0".repeat(64)).status)
        assertEquals(1, server.different)
        for (bad in listOf(sha.uppercase(), sha.dropLast(1), sha + "0", "../$sha", "")) {
            assertEquals(bad, 404, get(page + "installed/$bad").status)
        }
        assertEquals(401, get("/s/AAAAAAAAAAAAAAAAAAAAAA/installed/$sha").status)
        assertEquals(405, get(page + "installed/$sha", method = "POST").status)
        assertEquals(1, server.installed)
        assertEquals(1, server.different)
    }

    /** The new copy's own reporter, against this real server: it sends only the fixed request and reads only the status. */
    @Test fun theReporterIsAnsweredByTheRealServer() {
        val token = session().removePrefix("/s/").removeSuffix("/")
        val target = ReportTarget(loopback.hostAddress!!, server.port, token)
        assertEquals(ReportResult.Confirmed, ShareReport.send(target, sha))
        assertEquals(ReportResult.Different, ShareReport.send(target, "f".repeat(64)))
        assertEquals(ReportResult.Refused, ShareReport.send(target.copy(session = "B".repeat(22)), sha))
        // The last report of a session is kept: it now says a different file.
        assertEquals(0, server.installed)
        assertEquals(1, server.different)
        val port = server.port
        server.stop()
        assertEquals(ReportResult.NoAnswer, ShareReport.send(target.copy(port = port), sha, timeoutMs = 2_000))
    }

    /** Stop closes the port: a new connection is refused, not answered. */
    @Test fun stopRefusesThePort() {
        val port = server.port
        server.stop()
        val refused = runCatching { Socket(loopback, port).use { } }.exceptionOrNull()
        assertTrue("$refused", refused is ConnectException)
    }

    /** TASK-019 (GAR-AUDIT-P3-004): 4 idle unauthenticated sockets cannot starve a 5th client. */
    @Test fun fourIdleUnauthenticatedSocketsCannotStarveLegitimateClient() {
        val idle = List(4) { Socket(loopback, server.port) }
        try {
            // Give accept thread a moment to admit the 4 idle sockets.
            Thread.sleep(100)
            val reply = get("/")
            assertEquals("legitimate client must still be served despite 4 idle strangers", 200, reply.status)
        } finally {
            idle.forEach { runCatching { it.close() } }
        }
    }

    /** Locked pairing writes outside synchronized(lock) so a locked peer gets 423 without stalling server state. */
    @Test fun lockedPairReturns423WithoutStallingServerLock() {
        repeat(10) { assertEquals(403, get("/c/000000").status) }
        assertEquals(423, get("/c/000000").status)
        assertEquals(0, server.installed)
        assertEquals(0, server.different)
    }
}
