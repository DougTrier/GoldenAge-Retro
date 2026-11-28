/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence.providers

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

/** INV-535 (baseline 615): emulators are never admitted as Android games, unless the person added one by hand. */
class AndroidInventoryFilterTest {
    private fun group(pkg: String, serial: Long = 0) =
        AndroidGameGroup(pkg, serial, pkg, listOf(AndroidGameLocator(pkg, "$pkg.Main", serial)))

    private val catalog = AndroidGameCatalogResult(
        listOf(group("com.gameloft.android.ANMP.GloftA8HM"), group("org.dolphinemu.dolphinemu"), group("com.dsemu.drastic", 10)), 2)

    @Test fun anEmulatorIsLeftOutAndAGameStays() {
        val left = AndroidGameInventory.Complete(catalog).leavingOut(setOf("org.dolphinemu.dolphinemu", "com.dsemu.drastic"), emptySet())
        assertEquals(listOf("com.gameloft.android.ANMP.GloftA8HM"), (left as AndroidGameInventory.Complete).catalog.groups.map { it.packageName })
        assertEquals("rejected counts are kept", 2, left.catalog.rejected)
    }

    @Test fun anEmulatorAddedByHandStaysForItsOwnProfileOnly() {
        val emulators = setOf("org.dolphinemu.dolphinemu", "com.dsemu.drastic")
        val left = AndroidGameInventory.Complete(catalog).leavingOut(emulators, setOf("com.dsemu.drastic" to 10L, "org.dolphinemu.dolphinemu" to 5L))
        assertEquals(listOf("com.gameloft.android.ANMP.GloftA8HM", "com.dsemu.drastic"),
            (left as AndroidGameInventory.Complete).catalog.groups.map { it.packageName })
    }

    @Test fun aPartialReadStaysPartialAndUnavailableStaysUnavailable() {
        val partial = AndroidGameInventory.Partial(catalog, unreadProfiles = 1, unreadActivities = 0)
            .leavingOut(setOf("org.dolphinemu.dolphinemu"), emptySet()) as AndroidGameInventory.Partial
        assertEquals(1, partial.unreadProfiles)
        assertEquals(2, partial.catalog.groups.size)
        assertSame(AndroidGameInventory.Unavailable, AndroidGameInventory.Unavailable.leavingOut(setOf("x.y"), emptySet()))
    }
}
