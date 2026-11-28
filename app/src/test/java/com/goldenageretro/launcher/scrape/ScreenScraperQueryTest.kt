/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.scrape

import com.goldenageretro.security.http.BodyRole
import com.goldenageretro.security.http.HttpsRequest
import com.goldenageretro.security.http.HttpsTarget
import java.net.URL
import java.net.URLDecoder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * T27 (INV-27, baseline 649): a game is asked for only on its own system, so a same-named title on another platform can
 * never answer, and its checksums go first when known. The person then chooses what to take from the offer; a match is
 * never applied by itself (GameView's offer).
 */
class ScreenScraperQueryTest {
    @Test fun everyQueryNamesTheGamesOwnSystem() {
        val byName = ScreenScraperClient.gameQuery(9, "Tetris (World).gb", 32_768, null)
        assertEquals("9", byName["systemeid"])
        assertEquals("Tetris (World).gb", byName["romnom"])
        assertEquals("32768", byName["romtaille"])
        assertFalse("no checksum is invented", byName.containsKey("crc"))
        assertFalse("the game's part never carries a login", byName.keys.any { it.startsWith("ss") })
    }

    @Test fun checksumsAndTheInnerNameGoWithTheSystemWhenKnown() {
        val print = Fingerprint(65_536, "ABCDEF01", "0".repeat(32), "1".repeat(40), innerName = "inner.gba")
        val query = ScreenScraperClient.gameQuery(12, "Outer Name.zip", 999, print)
        assertEquals("12", query["systemeid"])
        assertEquals("inner.gba", query["romnom"])
        assertEquals("65536", query["romtaille"])
        assertEquals("ABCDEF01", query["crc"])
        assertEquals("1".repeat(40), query["sha1"])
    }

    @Test fun authenticationPairsStaySeparateOnTheWireAndOutOfDiagnostics() {
        val user = mapOf("ssid" to "synthetic account +", "sspassword" to "synthetic & personal")
        val id = "synthetic developer @"
        val password = "synthetic developer ="
        val url = ScreenScraperClient.requestUrl("ssuserInfos.php", id, password, user)
        val parts = URL(url)
        val parameters = parts.query.split('&').associate {
            it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), "UTF-8")
        }
        assertEquals("https", parts.protocol)
        assertEquals(ScreenScraperClient.HOST, parts.host)
        assertEquals("/api2/ssuserInfos.php", parts.path)
        val expected = user + mapOf("devid" to id, "devpassword" to password, "softname" to "GoldenageRetro",
            "output" to "json")
        assertTrue("wire credentials remain in their own fields", expected == parameters)
        val target = checkNotNull(HttpsTarget.parse(url))
        val values = listOf(id, password) + user.values
        val output = listOf(target, HttpsRequest(target, BodyRole.Api, "test"), ScraperResult.Refused(500,
            url)).joinToString()
        assertFalse("diagnostics contain an authentication value", values.any { it in output })
        assertFalse("diagnostics contain a request URL", "https://" in output)
        assertTrue("anonymous requests omit the account pair",
            URL(ScreenScraperClient.requestUrl("ssinfraInfos.php", id, password, emptyMap())).query.split('&').none {
                it.startsWith("ssid=") || it.startsWith("sspassword=")
            })
    }

    @Test fun aRefusalCannotEchoCredentialsOrTheUrl() {
        val values = listOf("synthetic dev id", "synthetic dev password", "synthetic user id",
            "synthetic user password")
        val url = ScreenScraperClient.requestUrl("ssuserInfos.php", values[0], values[1],
            mapOf("ssid" to values[2], "sspassword" to values[3]))
        val unsafe = values + listOf(url, url.replace("https://", "https%3a%2f%2f"),
            "synthetic%20user%20password", "synthetic%20user%20password %malformed",
            "sspassword=unrecognised-value", """{"detail":"private"}""")
        assertTrue("refusal output withheld before truncation", unsafe.all {
            ScreenScraperClient.refusalMessage(" ".repeat(25) + it, values).isEmpty()
        })
        assertEquals("Server busy", ScreenScraperClient.refusalMessage("  Server busy  ", values))
    }

    @Test fun mediaAndSuccessfulResultsDoNotRenderTheirPrivatePayload() {
        val url = "https://api.screenscraper.fr/api2/mediaJeu.php?devid=synthetic-dev&sspassword=synthetic-personal"
        val media = ScrapedFile(url, 42, "mp4")
        val account = ScraperResult.Ok("synthetic account")
        val diagnostics = listOf(media, ScraperResult.Ok(media), account).joinToString()
        assertEquals("ScrapedFile, Ok, Ok", diagnostics)
        assertTrue("the download still receives the same URL", media.url == url)
        assertTrue("the account still receives its own result", account.value == "synthetic account")
    }
}
