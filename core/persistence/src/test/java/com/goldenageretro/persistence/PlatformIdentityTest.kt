/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * T38 (INV-38, baseline 650): a backup names a game by its canonical platform, so every registered platform keeps its
 * own identity across a round trip: each ID is well formed and its own canonical name, an alias is never registered,
 * and the three Game Boys stay three.
 */
class PlatformIdentityTest {
    @Test fun everyRegisteredPlatformIsItsOwnCanonicalName() {
        for (id in PlatformRegistry.PLATFORM_IDS) {
            assertTrue(id, PlatformRegistry.wellFormed(id))
            assertEquals(id, PlatformRegistry.canonical(id))
            assertEquals("canonical is stable", PlatformRegistry.canonical(id), PlatformRegistry.canonical(PlatformRegistry.canonical(id)))
        }
        for ((alias, target) in PlatformRegistry.ALIASES) {
            assertTrue("an alias is never registered: $alias", alias !in PlatformRegistry.PLATFORM_IDS)
            assertTrue("an alias names a registered platform: $target", target in PlatformRegistry.PLATFORM_IDS)
        }
    }

    @Test fun theGameBoysStayDistinctAndGenesisIsTheMegaDrive() {
        val boys = listOf("gameboy", "gameboy-color", "gameboy-advance").map(PlatformRegistry::canonical)
        assertEquals(3, boys.toSet().size)
        assertEquals("mega-drive", PlatformRegistry.canonical("genesis"))
        assertNotEquals(PlatformRegistry.canonical("nes"), PlatformRegistry.canonical("famicom-disk"))
    }
}
