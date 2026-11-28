/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security.http

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Strict target parsing (baseline 492; INV-48, INV-49): the URL-parser confusions Claroty and Snyk catalogued
 * (userinfo, backslash, fragment and encoded tricks) must either be refused or leave the checked host the one used.
 */
class HttpsTargetTest {
    @Test fun anOrdinaryUrlKeepsItsPathAndQuery() {
        val target = HttpsTarget.parse("https://API.Example.com/api2/jeuInfos.php?devid=a%2Bb&romnom=Mario+Golf&media=box-2D(us)")!!
        assertEquals("https://api.example.com", target.origin.canonical)
        assertEquals("api.example.com", target.host)
        assertEquals(443, target.port)
        assertEquals("/api2/jeuInfos.php?devid=a%2Bb&romnom=Mario+Golf&media=box-2D(us)", target.requestTarget)
        assertEquals("/", HttpsTarget.parse("https://example.com")!!.requestTarget)
        assertEquals("/?q=1", HttpsTarget.parse("https://example.com?q=1")!!.requestTarget)
    }

    @Test fun portsAndAddressLiteralsAreKeptExactly() {
        val v6 = HttpsTarget.parse("https://[2606:4700::1111]:8443/x")!!
        assertEquals("[2606:4700::1111]", v6.host)
        assertEquals("2606:4700::1111", v6.bareHost)
        assertEquals(8443, v6.port)
        assertTrue(v6.literalAddress)
        assertEquals("[2606:4700::1111]:8443", v6.authority)
        val v4 = HttpsTarget.parse("https://1.1.1.1:443/")!!
        assertEquals("https://1.1.1.1", v4.origin.canonical)
        assertTrue(v4.literalAddress)
        assertFalse(HttpsTarget.parse("https://example.com/")!!.literalAddress)
    }

    @Test fun unsafePrintablesAreEncodedNotSentRaw() {
        assertEquals("/a%20b%7Cc%22%3C%3E%5E%60%7B%7D", HttpsTarget.parse("https://example.com/a b|c\"<>^`{}")!!.requestTarget)
    }

    @Test fun ambiguousOrHostileUrlsAreRefused() {
        val hostile = listOf(
            "http://example.com/", "ftp://example.com/", "//example.com/", "https:/example.com/", "https:example.com",
            "https://user@example.com/", "https://good.example@evil.example/", "https://user:pw@example.com/",
            "https://evil.example\\@good.example/", "https://evil.example\\.good.example/",
            "https://example.com/a\\b", "https://example.com/#frag", "https://example.com/x#@evil.example",
            "https://example.com/a\r\nX-Injected: 1", "https://example.com/a\nb", "https://example.com/a\tb",
            "https://example.com/%zz", "https://example.com/%2", "https://example.com/café",
            "https://exämple.com/", "https://example.com:0/", "https://example.com:65536/", "https://example.com:/",
            "https://example.com:8a/", "https://example.com./", "https://exa_mple.com/", "https://%65xample.com/",
            "https://[fe80::1%25eth0]/", "https://0x7f.0.0.1/", "https://0177.0.0.1/", "https://2130706433/",
            "https://", "https:///path", "",
            "https://example.com/" + "a".repeat(HttpsTarget.MAX_CHARS),
        )
        for (url in hostile) assertNull(url, HttpsTarget.parse(url))
    }

    @Test fun aNameEndingInANumberIsNotADnsName() {
        for (host in listOf("0x7f.0.0.1", "example.123", "a.b.0x1F", "localhost.0", "2130706433")) {
            assertTrue(host, HttpsTarget.numericName(host))
        }
        for (host in listOf("example.com", "api.screenscraper.fr", "x.0x", "a.b1", "123.example", "0x7f.example")) {
            assertFalse(host, HttpsTarget.numericName(host))
        }
    }

    @Test fun encodedSeparatorsStayInsideThePath() {
        // %2F and %40 are kept as escapes: they reach the server as data and never move the host.
        val target = HttpsTarget.parse("https://good.example/a%2F..%2F%40evil.example")!!
        assertEquals("good.example", target.host)
        assertEquals("/a%2F..%2F%40evil.example", target.requestTarget)
    }

    @Test fun nothingOfTheUrlIsRendered() {
        val target = HttpsTarget.parse("https://api.example.com/x?devpassword=CANARY-0123")!!
        assertEquals("HttpsTarget", target.toString())
        assertFalse(target.origin.toString().contains("example"))
    }
}
