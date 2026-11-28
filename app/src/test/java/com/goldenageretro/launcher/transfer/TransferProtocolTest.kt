/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.transfer

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.security.SecureRandom
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * IMP-16.07 (baseline 650): the File Transfer receiver's own rules, without a socket. T97 (INV-97) only a paired session
 * may send; T111 (INV-111) a guessed code has five tries, a write needs its session's CSRF value, and every response
 * carries the browser protections; T116 (INV-116) a remembered computer is admitted by its token's hash alone; T98 and
 * T102 (INV-98, INV-102) a received path stays inside the folder or is refused before anything is created; requests are
 * bounded before their bodies are read.
 */
class TransferProtocolTest {
    @Test fun scopedBodyAdmissionKeepsLegacyAndRouteCapsBeforeReadingPayload() {
        val payload = ByteArray(1024) { 7 }
        val head = "PUT /theme/picture/chunk HTTP/1.1\r\nContent-Length: ${payload.size}\r\n\r\n".toByteArray()
        for (legacy in listOf(512, 2048)) for (route in listOf(512, 2048)) {
            val input = ByteArrayInputStream(head + payload)
            if (legacy < payload.size || route < payload.size) {
                try {
                    Request.readScoped(input, bodyLimit = { legacy }, routeLimit = { method, path, _ ->
                        assertEquals("PUT", method); assertEquals("/theme/picture/chunk", path); route
                    })
                    fail("A scoped body exceeded one of its admission caps")
                } catch (_: java.io.IOException) { assertEquals(payload.size, input.available()) }
            } else {
                val request = Request.readScoped(input, bodyLimit = { legacy }, routeLimit = { _, _, _ -> route })
                assertTrue(payload.contentEquals(checkNotNull(request).body))
            }
        }
        val original = ByteArrayInputStream(head + payload)
        try { Request.read(original, bodyLimit = { 512 }); fail("Legacy callback was bypassed") }
        catch (_: java.io.IOException) { assertEquals(payload.size, original.available()) }
    }

    private class Memory(var failWrites: Boolean = false) : TokenMemory {
        val kept = HashMap<String, String>()
        override fun matches(token: String) = token in kept.values
        override fun add(token: String, label: String): Boolean {
            if (failWrites) return false
            kept[label] = token
            return true
        }
    }

    private fun gate(memory: Memory = Memory()) = TransferGate(SecureRandom(), memory)
    private fun cookie(token: String) = "other=1; gt=$token"

    @Test fun transferAndThemeEditorKeepIndependentSessionsOnTheSameHost() {
        val memory = Memory()
        val transfer = gate(memory)
        val editor = TransferGate(SecureRandom(), Memory(), cookieName = "gte")
        val sent = transfer.pair(transfer.code, true, "Computer") as TransferGate.Paired.Session
        val edited = editor.pair(editor.code, false, "") as TransferGate.Paired.Session
        val browserCookie = "gt=${sent.token}; gte=${edited.token}"
        assertEquals(sent.token, transfer.authorized(browserCookie, sent.csrf))
        assertEquals(edited.token, editor.authorized(browserCookie, edited.csrf))
        assertNull(transfer.token("gte=${edited.token}"))
        assertNull(editor.token("gt=${sent.token}"))
        assertNull(transfer.authorized(browserCookie, edited.csrf))
        assertNull(editor.authorized(browserCookie, sent.csrf))
        assertEquals(sent.token, gate(memory).token(browserCookie))
    }

    @Test fun onlyTheRightCodePairsAndASessionNeedsItsCsrfToWrite() {
        val gate = gate()
        val code = gate.code
        assertEquals(6, code.length)
        assertEquals(TransferGate.Paired.WrongCode, gate.pair("000000".takeIf { it != code } ?: "111111", false, ""))
        val session = gate.pair(code, false, "") as TransferGate.Paired.Session
        assertNotEquals("a code is used once", code, gate.code)
        assertEquals(64, session.token.length)
        assertEquals(session.token, gate.authorized(cookie(session.token), session.csrf))
        assertNull("no CSRF value, no write", gate.authorized(cookie(session.token), null))
        assertNull("another session's CSRF value is refused", gate.authorized(cookie(session.token), "0".repeat(32)))
        assertNull("an unknown token is nobody", gate.authorized(cookie("a".repeat(64)), session.csrf))
        assertNull("a short token is never looked up", gate.token("gt=abc"))
    }

    @Test fun fiveWrongCodesReplaceTheCode() {
        val gate = gate()
        val first = gate.code
        repeat(4) { gate.pair("x", false, "") }
        assertEquals("four guesses keep the code", first, gate.code)
        gate.pair("x", false, "")
        assertNotEquals("the fifth replaces it", first, gate.code)
        assertEquals("the old code no longer pairs", TransferGate.Paired.WrongCode,
            gate.pair(first.takeIf { it != gate.code } ?: "x", false, ""))
    }

    /** T588 (INV-588; audit A-05): a guesser answering as fast as the handheld can gets ten tries per session, not 900,000. */
    @Test fun aBurstOfWrongCodesIsSlowedThenLockedForTheWholeSession() {
        var now = 5_000_000L
        val gate = TransferGate(SecureRandom(), Memory()) { now }
        repeat(5) { assertEquals("a person's mistyping is answered at once", TransferGate.Paired.WrongCode, gate.pair("x", false, "")) }
        val answered = ArrayList<TransferGate.Paired>()
        var tooSoon = 0
        // A thousand requests a second for ten minutes, across every code the session shows.
        for (request in 0 until 600_000) {
            when (val paired = gate.pair("x", false, "")) {
                is TransferGate.Paired.TooSoon -> tooSoon++
                else -> answered += paired
            }
            now += 1
        }
        val wrong = answered.takeWhile { it == TransferGate.Paired.WrongCode }.size
        assertEquals("after the first five, four more wrong codes are answered", 4, wrong)
        assertEquals("the tenth wrong code locks", TransferGate.Paired.Locked, answered[wrong])
        assertTrue("every later request is refused unread", answered.drop(wrong).all { it == TransferGate.Paired.Locked })
        assertTrue("codes sent during a wait are refused, not compared", tooSoon > 0)
        assertTrue(gate.locked)
    }

    @Test fun theRightCodeIsRefusedDuringAWaitAndAfterTheLockoutUntilReceivingStartsAgain() {
        var now = -7_000L
        val memory = Memory()
        val gate = TransferGate(SecureRandom(), memory) { now }
        val kept = gate.pair(gate.code, true, "Desk") as TransferGate.Paired.Session
        repeat(6) { gate.pair("x", false, "") }
        val waiting = gate.pair(gate.code, false, "")
        assertTrue("the right code during a wait is refused unread", waiting is TransferGate.Paired.TooSoon)
        assertEquals(1_000L, (waiting as TransferGate.Paired.TooSoon).waitMs)
        now += 1_000
        assertTrue("after the wait the right code pairs", gate.pair(gate.code, false, "") is TransferGate.Paired.Session)
        while (!gate.locked) { now += 60_000; gate.pair("x", false, "") }
        now += 24 * 60 * 60 * 1000L
        assertEquals("a day later the right code is still refused", TransferGate.Paired.Locked, gate.pair(gate.code, false, ""))
        assertEquals("a remembered computer still comes in without the code", kept.token, gate.token(cookie(kept.token)))
        val again = TransferGate(SecureRandom(), memory) { now }
        assertTrue("Stop and Start make a new gate whose code pairs", again.pair(again.code, false, "") is TransferGate.Paired.Session)
    }

    @Test fun aRememberedComputerIsAdmittedByItsTokenAloneAndClosingEndsOnlyLiveSessions() {
        val memory = Memory()
        val gate = gate(memory)
        val kept = gate.pair(gate.code, true, "  ") as TransferGate.Paired.Session
        assertEquals("a blank name becomes Computer, never trust", setOf("Computer"), memory.kept.keys)
        val once = gate.pair(gate.code, false, "Laptop") as TransferGate.Paired.Session
        gate.clear()
        assertNull("a live session ends with receiving", gate.token(cookie(once.token)))
        val again = gate.token(cookie(kept.token))
        assertEquals("the remembered computer comes back without the code", kept.token, again)
        assertNotNull(gate.csrf(kept.token))
    }

    @Test fun forgettingARememberedComputerRevokesItsLiveCookieAndCsrf() {
        val memory = Memory()
        val gate = gate(memory)
        val forgotten = gate.pair(gate.code, true, "Desk") as TransferGate.Paired.Session
        val other = gate.pair(gate.code, true, "Other") as TransferGate.Paired.Session
        val once = gate.pair(gate.code, false, "Once") as TransferGate.Paired.Session
        assertEquals(forgotten.token, gate.authorized(cookie(forgotten.token), forgotten.csrf))
        memory.kept.remove("Desk")
        assertNull("Forget must revoke the cached live session", gate.token(cookie(forgotten.token)))
        assertNull("Forget must revoke the old CSRF value", gate.authorized(cookie(forgotten.token), forgotten.csrf))
        assertEquals("Unrelated remembered approval stays valid",
            other.token, gate.authorized(cookie(other.token), other.csrf))
        assertEquals("Unremembered live approval stays valid",
            once.token, gate.authorized(cookie(once.token), once.csrf))
        gate.clear()
        assertNull("Forgotten approval cannot reconnect", gate.token(cookie(forgotten.token)))
        assertEquals("Unrelated remembered approval can reconnect", other.token, gate.token(cookie(other.token)))
    }

    @Test fun forgettingAReconnectedComputerRevokesItsCachedSession() {
        val memory = Memory()
        val first = gate(memory)
        val remembered = first.pair(first.code, true, "Desk") as TransferGate.Paired.Session
        val reopened = gate(memory)
        assertEquals(remembered.token, reopened.token(cookie(remembered.token)))
        val csrf = reopened.csrf(remembered.token)
        memory.kept.remove("Desk")
        assertNull("A reconnect must not outlive Forget", reopened.authorized(cookie(remembered.token), csrf))
    }

    @Test fun everyResponseCarriesTheBrowserProtections() {
        val out = ByteArrayOutputStream()
        Response.text(403, "Wrong origin").write(out)
        val head = out.toString(Charsets.ISO_8859_1.name()).substringBefore("\r\n\r\n")
        for (rule in listOf("X-Content-Type-Options: nosniff", "Cache-Control: no-store", "X-Frame-Options: DENY",
            "Referrer-Policy: no-referrer", "frame-ancestors 'none'", "default-src 'none'", "form-action 'none'")) {
            assertTrue(rule, rule in head)
        }
        assertTrue(head.startsWith("HTTP/1.1 403 Forbidden"))
    }

    private fun read(text: String) = Request.read(ByteArrayInputStream(text.toByteArray(Charsets.ISO_8859_1)))

    private fun refused(text: String) {
        try { read(text); fail("accepted: ${text.take(40)}") } catch (_: IOException) { }
    }

    @Test fun requestsAreBoundedBeforeTheirBodies() {
        val ok = read("POST /plan?x=1 HTTP/1.1\r\nHost: 10.0.0.2:1\r\nContent-Length: 2\r\n\r\n{}")!!
        assertEquals("/plan", ok.path)
        assertEquals("1", ok.query("x"))
        assertNull("a clean end is no request", read(""))
        refused("GET / HTTP/1.0\r\n\r\n")
        refused("GET /\r\n\r\n")
        refused("GET / HTTP/1.1\r\nHost: a\r\nhost: b\r\n\r\n")
        refused("POST / HTTP/1.1\r\nTransfer-Encoding: chunked\r\n\r\n")
        refused("POST / HTTP/1.1\r\nContent-Length: 9437185\r\n\r\n")
        refused("POST / HTTP/1.1\r\nContent-Length: 10\r\n\r\nshort")
        refused("GET / HTTP/1.1\r\nX: " + "a".repeat(9_000) + "\r\n\r\n")
        refused("GET / HTTP/1.1\r\nno colon here\r\n\r\n")
    }

    /** Audit A-06 (INV-593): an unpaired request's body is bounded before it is read; a paired one keeps its limit. */
    @Test fun anUnpairedRequestsBodyIsBoundedBeforeItIsRead() {
        val big = "POST /pair HTTP/1.1\r\nHost: 10.0.0.2:1\r\nContent-Length: 20000\r\n\r\n" + "x".repeat(20_000)
        try {
            Request.read(ByteArrayInputStream(big.toByteArray(Charsets.ISO_8859_1)), bodyLimit = { 16 * 1024 })
            fail("an unpaired 20000-byte body was accepted")
        } catch (_: IOException) { }
        val paired = Request.read(ByteArrayInputStream(big.toByteArray(Charsets.ISO_8859_1)), bodyLimit = { Request.MAX_BODY })
        assertEquals(20_000, paired!!.body.size)
        var started = 0
        Request.read(ByteArrayInputStream("GET / HTTP/1.1\r\n\r\n".toByteArray()), started = { started++ })
        assertEquals("the head's first byte is heard once", 1, started)
    }

    /** Audit A-06 (INV-593): a slow head is cut off at its deadline however the bytes trickle in. */
    @Test fun aTrickledHeadIsCutOffAtItsDeadline() {
        var now = 0L
        val timeouts = mutableListOf<Int>()
        val slow = object : java.io.InputStream() {
            override fun read(): Int { now += 4_000; return 'G'.code }
        }
        val timed = TimedInput(slow, { now }) { timeouts += it }
        timed.limit(10_000)
        assertEquals('G'.code, timed.read())
        assertEquals('G'.code, timed.read())
        assertEquals('G'.code, timed.read())
        try { timed.read(); fail("read past the deadline") } catch (_: java.net.SocketTimeoutException) { }
        assertEquals("each read waits only for what is left", listOf(10_000, 6_000, 2_000), timeouts)
        timed.unlimited()
        assertEquals('G'.code, timed.read())
    }

    @Test fun aReceivedPathStaysInsideTheFolderOrIsRefused() {
        assertEquals("Games/SNES/Chrono Trigger.sfc", TransferNames.clean("Games/SNES/Chrono Trigger.sfc"))
        assertEquals("ポケモン/Ünïcode.gba", TransferNames.clean("ポケモン/Ünïcode.gba"))
        for (bad in listOf("", "/etc/passwd", "../up.bin", "a/../b", "a/./b", "a\\b", ".hidden", "a//b", "con.txt",
            "NUL", "a/b:c", "a?b", "tab\tname", "x/" + "y".repeat(201), List(17) { "d" }.joinToString("/"))) {
            assertNull(bad.take(30), TransferNames.clean(bad))
        }
    }
}
