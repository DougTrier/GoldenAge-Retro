/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Verifies ThorDeckSlot suppresses companion-display snapshot churn while keeping callbacks fresh. */
class ThorDeckBusTest {
    @Test fun identicalDataWithNewLambdasDoesNotRewriteSnapshotButUsesFreshCallback() {
        val bus = ThorDeckBus()
        val calls = mutableListOf<String>()

        bus.settings = ThorSettingsDeckState(
            selectedCategory = "LIBRARY",
            activeSection = "",
            onSelectCategory = { calls += "first:$it" },
            onBackToSettings = {},
            onOpenUpdates = null,
        )
        assertEquals(1, bus.settingsSlot.writeCount)

        bus.settings = ThorSettingsDeckState(
            selectedCategory = "LIBRARY",
            activeSection = "",
            onSelectCategory = { calls += "second:$it" },
            onBackToSettings = {},
            onOpenUpdates = null,
        )
        assertEquals("unchanged data must not trigger companion invalidation", 1, bus.settingsSlot.writeCount)

        bus.settingsSlot.act { it.onSelectCategory("DEVICE") }
        assertEquals(listOf("second:DEVICE"), calls)

        bus.settings = ThorSettingsDeckState(
            selectedCategory = "DEVICE",
            activeSection = "emulators",
            onSelectCategory = { calls += "third:$it" },
            onBackToSettings = {},
            onOpenUpdates = null,
        )
        assertEquals("changed data must publish a new snapshot", 2, bus.settingsSlot.writeCount)

        bus.settings = null
        assertNull(bus.settings)
        assertEquals(3, bus.settingsSlot.writeCount)
    }
}
