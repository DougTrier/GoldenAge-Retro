/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.share

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * INV-674 (baseline 1069): a report link from a web page is untrusted. Only a private IPv4 literal, a port and a
 * session token of the nearby page's exact shape are accepted; nothing else in the link is ever used.
 */
class ShareReportTest {
    private val session = "Abc-_0123456789abcdefgh".take(22)

    private fun parse(to: String?, s: String? = session, scheme: String? = "goldenage-share", host: String? = "report") =
        ShareReport.parse(scheme, host, to, s)

    @Test fun aNearbyPageLinkIsAccepted() {
        for (to in listOf("192.168.1.20:38727", "10.0.2.16:1024", "172.16.0.1:65535", "172.31.255.254:40000")) {
            val target = parse(to)
            assertNotNull(to, target)
            assertEquals(to, "${target!!.host}:${target.port}")
            assertEquals(session, target.session)
        }
    }

    /** No address outside a private network, no name to look up, nothing but an IPv4 literal (TikTok, 2022). */
    @Test fun anythingButAPrivateIpv4LiteralIsRefused() {
        for (to in listOf("8.8.8.8:38727", "172.32.0.1:38727", "172.15.0.1:38727", "192.169.1.1:38727", "127.0.0.1:38727",
            "169.254.1.1:38727", "0.0.0.0:38727", "255.255.255.255:38727", "attacker.example:38727", "localhost:38727",
            "[fe80::1]:38727", "192.168.1.020:38727", "0x0a.0.0.1:38727", "10.0.0.1.5:38727", "10.0.0:38727",
            "+10.0.0.1:38727", "10.0.0.1:80", "10.0.0.1:65536", "10.0.0.1:0038727", "10.0.0.1:", "10.0.0.1",
            "10.0.0.1:38727/evil", "10.0.0.1:38727?x", "10.0.0.1 :38727", "")) {
            assertNull(to, parse(to))
        }
        assertNull(parse(null))
    }

    @Test fun onlyTheReportLinkOfThisAppIsRead() {
        assertNull(parse("10.0.0.1:38727", scheme = "http"))
        assertNull(parse("10.0.0.1:38727", scheme = "intent"))
        assertNull(parse("10.0.0.1:38727", host = "update"))
        assertNull(parse("10.0.0.1:38727", host = null))
        for (s in listOf(null, "", "short", session + "x", session.dropLast(1) + "/", session.dropLast(1) + "%",
            session.dropLast(1) + "é", "../" + session.drop(3))) {
            assertNull("$s", parse("10.0.0.1:38727", s = s))
        }
    }

    /** The one request carries only the checked address, port and session, and the SHA-256; it asks for nothing else. */
    @Test fun theRequestIsTheOneFixedShape() {
        val target = parse("192.168.1.20:38727")!!
        val sha = "a".repeat(64)
        assertEquals("GET /s/$session/installed/$sha HTTP/1.1\r\nHost: 192.168.1.20:38727\r\nConnection: close\r\n\r\n",
            ShareReport.request(target, sha))
    }

    /** The page's link opens this app only (Chrome's package=), and falls back to the page, never to a store. */
    @Test fun theLinkNamesThisAppAndFallsBackToThePage() {
        val link = ShareReport.link("192.168.1.20:38727", session, "com.goldenageretro.launcher.debug",
            "http://192.168.1.20:38727/s/$session/")
        assertTrue(link, link.startsWith("intent://report?to=192.168.1.20:38727&s=$session#Intent;"))
        assertTrue(link, ";scheme=goldenage-share;package=com.goldenageretro.launcher.debug;" in link)
        assertTrue(link, "S.browser_fallback_url=http%3A%2F%2F192.168.1.20%3A38727%2Fs%2F$session%2F;end" in link)
    }

    @Test fun onlyTheStatusIsRead() {
        assertEquals(ReportResult.Confirmed, ShareReport.result("HTTP/1.1 200 OK"))
        assertEquals(ReportResult.Different, ShareReport.result("HTTP/1.1 409 Conflict"))
        assertEquals(ReportResult.Refused, ShareReport.result("HTTP/1.1 401 Unauthorized"))
        assertEquals(ReportResult.Refused, ShareReport.result("garbage"))
        assertEquals(ReportResult.NoAnswer, ShareReport.result(null))
    }
}
