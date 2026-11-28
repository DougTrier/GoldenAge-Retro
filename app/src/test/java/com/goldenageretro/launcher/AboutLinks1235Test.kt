/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import java.net.URI
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Baseline 1235: the About card's addresses are fixed HTTPS pages on their expected hosts (INV-388). */
class AboutLinks1235Test {
    @Test fun everyAddressIsAPlainHttpsPageOnItsExpectedHost() {
        val hosts = (AboutLinks1235.support + AboutLinks1235.project).map { link ->
            val uri = URI(link.url)
            assertEquals(link.url, "https", uri.scheme)
            assertNull(link.url, uri.rawUserInfo)
            assertEquals(link.url, -1, uri.port)
            assertNull(link.url, uri.rawQuery)
            assertNull(link.url, uri.rawFragment)
            uri.host
        }
        assertEquals(listOf("github.com", "opencollective.com", "www.buymeacoffee.com", "dougtrier.github.io",
            "github.com", "dougtrier.com"), hosts)
    }

    @Test fun theShownAddressDropsOnlyTheSchemeAndTrailingSlash() {
        assertEquals(listOf("github.com/sponsors/dougtrier", "opencollective.com/trier-os", "www.buymeacoffee.com/dougtrier"),
            AboutLinks1235.support.map { it.shown })
        assertEquals(listOf("dougtrier.github.io/GoldenAge-Retro-Website", "github.com/DougTrier/GoldenAge-Retro", "dougtrier.com"),
            AboutLinks1235.project.map { it.shown })
        assertTrue(AboutLinks1235.project.first().url.endsWith("/"))
    }

    /** The project's email (Doug, 2026-11-25): one fixed address, nothing added to it, shown without its scheme. */
    @Test fun theEmailIsOneFixedAddressWithNothingAdded() {
        // Written from its halves, as the card does, so the whole address is not in the public source.
        val address = "goldenageretro99" + "@" + "gmail.com"
        val uri = URI(AboutLinks1235.contact.url)
        assertEquals("mailto", uri.scheme)
        assertEquals(address, uri.schemeSpecificPart)
        assertNull("no subject, body or other fields", uri.rawQuery)
        assertEquals(address, AboutLinks1235.contact.shown)
        assertTrue(AboutLinks1235.isEmail(AboutLinks1235.contact.url))
        assertTrue("no page is taken for an email", (AboutLinks1235.support + AboutLinks1235.project)
            .none { AboutLinks1235.isEmail(it.url) })
    }
}
