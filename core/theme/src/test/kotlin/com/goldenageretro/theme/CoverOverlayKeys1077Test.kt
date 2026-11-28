/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.theme

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** INV-695 (baseline 1077): a platform's cover overlay is a look value naming a managed picture by its SHA-256. */
class CoverOverlayKeys1077Test {
    private val resolver = ThemeResolver.bundled()
    private val hash = "a".repeat(64)

    @Test fun aPlatformOverlayNamesAPictureByItsHash() {
        val theme = resolver.resolve(mapOf("overlay.gamecube" to hash)).theme
        assertEquals(hash, theme.overlay("gamecube"))
        assertNull(theme.overlay("nintendo-3ds"))
        assertNull(theme.overlay(null))
        assertEquals("overlay.gamecube", ThemeResolver.overlayKey("gamecube"))
        assertEquals(setOf("overlay.gamecube"), ThemeResolver.overlayKeys(listOf("gamecube", "Bad Id")))
    }

    @Test fun aMalformedOverlayIsRefusedAloneAndTheirNumberIsBounded() {
        val result = resolver.resolve(mapOf("overlay.gamecube" to "not-a-hash", "overlay.nes" to hash.uppercase(),
            "overlay.snes" to hash, "color.text" to "#FFFFFF"))
        assertEquals(setOf("overlay.gamecube", "overlay.nes"), result.rejectedKeys)
        assertEquals(hash, result.theme.overlay("snes"))
        assertEquals(0xffffffffL, result.theme.color(ColorRole.TEXT))
        val full = resolver.resolve((1..200).associate { "overlay.platform-$it" to hash } + (1..200).associate { "view.platform-$it" to "grid" })
        assertTrue("overlays and views each keep their own budget", full.rejectedKeys.isEmpty())
        assertEquals(setOf("package-size"), resolver.resolve((1..201).associate { "overlay.platform-$it" to hash }).rejectedKeys)
    }
}
