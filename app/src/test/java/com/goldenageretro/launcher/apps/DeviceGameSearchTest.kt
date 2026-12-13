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
    private fun shortcut(label: String) = UnifiedProviderTitle(UUID.nameUUIDFromBytes(label.toByteArray()), label)

    private val games = DeviceGames(listOf(shortcut("Pokémon Unite"), shortcut("Asphalt 8: Airborne"),
        shortcut("Elden Ring"), shortcut("Ring Fit")))

    @Test fun everyWordMustBeInTheTitleIgnoringCaseAndAccents() {
        assertEquals(listOf("Pokémon Unite"), games.matching("pokemon").map { it.title })
        assertEquals(listOf("Asphalt 8: Airborne"), games.matching("  ASPHALT   air ").map { it.title })
        assertEquals(listOf("Elden Ring", "Ring Fit"), games.matching("ring").map { it.title })
        assertEquals(listOf("Elden Ring"), games.matching("ring elden").map { it.title })
    }

    @Test fun blankWordsFindNothingAndTheListIsBounded() {
        assertTrue(games.matching("   ").isEmpty())
        val many = (1..20).map { shortcut("Game $it") }
        assertEquals(DeviceGames.MOST, DeviceGames(many).matching("game").size)
    }

    @Test fun filteringPrecedesTheLimitAndFoldedTiesRetainTheOriginalIdsInOrder() {
        val tied = listOf(shortcut("Pókemon"), shortcut("POKEMON"), shortcut("pokemon"))
        val unrelated = (1..12).map { shortcut("Arcade $it") }
        val otherHits = ('Z' downTo 'A').map { shortcut("Pokémon $it") }
        val showing = DeviceGames(unrelated + otherHits + tied)
        assertEquals(tied + otherHits.takeLast(5).reversed(), showing.matching("PokÉmon"))
        assertEquals(listOf(otherHits.first()), showing.matching("z pokemon"))
    }

    @Test fun aFreshShowingOnlyOffersTitlesFromItsOwnVisibleRead() {
        val visible = mutableListOf(shortcut("Ring Fit"), shortcut("Elden Ring"))
        val first = DeviceGames(visible)
        assertEquals(2, first.matching("ring").size)
        visible.removeAt(0)
        val next = DeviceGames(visible)
        assertEquals(visible, next.matching("ring"))
        assertTrue(next.matching("fit").isEmpty())
    }
}
