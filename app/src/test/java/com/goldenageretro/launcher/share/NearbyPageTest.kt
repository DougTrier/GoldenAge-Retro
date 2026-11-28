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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** INV-665 (baseline 1063): the nearby page's ranges and HTML. */
class NearbyPageTest {
    @Test fun oneRangeOrTheWholeFile() {
        assertEquals(0L..99L, Ranges.single("bytes=0-99", 1000))
        assertEquals(500L..999L, Ranges.single("bytes=500-", 1000))
        assertEquals(900L..999L, Ranges.single("bytes=-100", 1000))
        assertEquals(990L..999L, Ranges.single("bytes=990-5000", 1000))
        assertEquals(0L..999L, Ranges.single("bytes=-5000", 1000))
        // CVE-2011-3192: several (overlapping) ranges are never served as parts; the whole file is sent instead.
        assertNull(Ranges.single("bytes=0-1,0-2,0-3", 1000))
        for (bad in listOf(null, "", "bytes=", "bytes=-", "bytes=5-1", "bytes=1000-", "bytes=-0", "items=0-1",
            "bytes=a-b", "bytes=99999999999999999999-")) assertNull(bad, Ranges.single(bad, 1000))
    }

    @Test fun everyShownValueIsEscaped() {
        assertEquals("&lt;script&gt;&amp;&quot;&#39;", NearbyPage.escape("<script>&\"'"))
        val facts = AppPackageFacts(File("x"), 59_061_680, "1.0<b>", 1, false, listOf("ab\"cd"))
        val page = NearbyPage.download("Mozilla/5.0 (Linux; Android 11)", facts, "00ff", "Goldenage-Retro-1.0b.apk")
        assertFalse(page, "<b>" in page)
        assertTrue(page, "1.0&lt;b&gt;" in page)
        assertFalse("no script on any page", listOf(page, NearbyPage.codeForm(true), NearbyPage.closed()).any { "<script" in it })
    }

    /** The plan: not offered to a browser that says iPhone or PC; an Android browser gets the link and both fingerprints. */
    @Test fun onlyAnAndroidBrowserIsOfferedTheFile() {
        val facts = AppPackageFacts(File("x"), 1_000_000, "1.0.0", 1, false, listOf("bc796207"))
        val name = "Goldenage-Retro-1.0.0.apk"
        for (other in listOf(null, "Mozilla/5.0 (iPhone; CPU iPhone OS 17_0 like Mac OS X)",
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64)")) {
            assertFalse("$other", "href=\"$name\"" in NearbyPage.download(other, facts, "aaaa", name))
        }
        val android = NearbyPage.download("Mozilla/5.0 (Linux; Android 13; AYN Thor)", facts, "aaaabbbb", name)
        assertTrue("href=\"$name\"" in android)
        assertTrue("aaaa bbbb" in android)
        assertTrue("bc79 6207" in android)
        // Chrome on the Odin said "File can't be downloaded securely" (baseline 1064): the page names it and says Keep.
        assertTrue(android, "can&#39;t be downloaded securely, choose Keep" in android || "can't be downloaded securely, choose Keep" in android)
    }
}
