/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.apps

import com.goldenageretro.persistence.UnifiedProviderTitle
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** IMP-30.05 (baselines 612, 648): which of the Library's provider games its words find. */
class DeviceGameSearchTest {
    private fun shortcut(label: String) = DeviceGame(UnifiedProviderTitle(UUID.nameUUIDFromBytes(label.toByteArray()), label))

    private val games = listOf(shortcut("Pokémon Unite"), shortcut("Asphalt 8: Airborne"), shortcut("Elden Ring"),
        shortcut("Ring Fit"))

    @Test fun everyWordMustBeInTheTitleIgnoringCaseAndAccents() {
        assertEquals(listOf("Pokémon Unite"), DeviceGames.matching(games, "pokemon").map { it.title })
        assertEquals(listOf("Asphalt 8: Airborne"), DeviceGames.matching(games, "  ASPHALT   air ").map { it.title })
        assertEquals(listOf("Elden Ring", "Ring Fit"), DeviceGames.matching(games, "ring").map { it.title })
        assertEquals(listOf("Elden Ring"), DeviceGames.matching(games, "ring elden").map { it.title })
    }

    @Test fun blankWordsFindNothingAndTheListIsBounded() {
        assertTrue(DeviceGames.matching(games, "   ").isEmpty())
        val many = (1..20).map { shortcut("Game $it") }
        assertEquals(DeviceGames.MOST, DeviceGames.matching(many, "game").size)
    }
}
