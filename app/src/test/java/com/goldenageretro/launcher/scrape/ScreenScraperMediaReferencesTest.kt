/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.scrape

import org.junit.Assert.*
import org.junit.Test

class ScreenScraperMediaReferencesTest {
    private val url = "https://api.screenscraper.fr/media?devid=fixture-dev&devpassword=fixture-secret&ssid=player&sspassword=player-secret"

    @Test fun opaqueRoundTripHasNoCredentialText() {
        val refs = ScreenScraperMediaReferences { 100L }
        val reference = refs.seal(url)
        assertEquals(url, refs.open(reference))
        assertFalse(reference.contains("fixture")); assertFalse(reference.contains("player"))
        assertNotEquals(reference, refs.seal(url))
    }
    @Test fun tamperWrongProcessAndRawUrlAreRefused() {
        val refs = ScreenScraperMediaReferences { 100L }; val sealed = refs.seal(url)
        assertNull(refs.open(url)); assertNull(ScreenScraperMediaReferences { 100L }.open(sealed))
        val changed = sealed.toCharArray(); changed[30] = if (changed[30] == 'A') 'B' else 'A'
        assertNull(refs.open(String(changed))); assertNull(refs.open("ssref1:bad"))
    }
    @Test fun expiryAndSignOutRotationRefuseOldReference() {
        var now = 100L; val refs = ScreenScraperMediaReferences { now }; val sealed = refs.seal(url)
        now += ScreenScraperMediaReferences.LIFETIME_MS
        assertNull(refs.open(sealed))
        val next = refs.seal(url); refs.clear(); assertNull(refs.open(next))
    }
    @Test fun oversizedInputIsRefusedBeforeEncryption() {
        val refs = ScreenScraperMediaReferences { 0L }
        assertThrows(IllegalArgumentException::class.java) { refs.seal("x".repeat(8193)) }
        assertNull(refs.open("ssref1:" + "A".repeat(11000)))
    }
}
