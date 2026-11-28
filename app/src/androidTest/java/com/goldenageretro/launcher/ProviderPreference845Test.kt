/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.persistence.providers.AndroidGameLocator
import com.goldenageretro.persistence.providers.GameNativeSteamLocator
import com.goldenageretro.persistence.providers.GameProviderInstance
import com.goldenageretro.persistence.providers.GameProviderLocator
import com.goldenageretro.persistence.providers.GameProviderTarget
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/** Value-only INV-148/501 regressions: no installed apps, accounts, files or device settings are used. */
@RunWith(AndroidJUnit4::class)
class ProviderPreference845Test {
    private val game = UUID.randomUUID()

    private fun target(locator: GameProviderLocator) = GameProviderTarget(
        UUID.randomUUID(), game, GameProviderInstance(UUID.randomUUID(), locator.kind, "fixture"), "item", locator,
    )

    private fun android(profile: Long, name: String = "com.example.fixture") =
        target(AndroidGameLocator(name, "$name.Main", profile))

    @Test fun missingPreferenceDoesNotSelectTheRemainingApp() {
        assertEquals(ProviderPlayChoice.Elsewhere,
            ProviderPlayChoices.choose(listOf(android(0)), UUID.randomUUID(), 0))
    }

    @Test fun anotherProfilePreferenceDoesNotSelectTheCurrentProfilesApp() {
        val remembered = android(10)
        assertEquals(ProviderPlayChoice.Elsewhere,
            ProviderPlayChoices.choose(listOf(remembered, android(0)), remembered.targetId, 0))
    }

    @Test fun unsupportedPreferenceDoesNotSelectAnAndroidAlternative() {
        val remembered = target(GameNativeSteamLocator(570, 0))
        assertEquals(ProviderPlayChoice.Elsewhere,
            ProviderPlayChoices.choose(listOf(remembered, android(0)), remembered.targetId, 0))
    }

    @Test fun exactPreferenceAndUnchosenControlsPreserveTheirMeaning() {
        val first = android(0)
        val chosen = android(0, "com.example.chosen")
        assertEquals(ProviderPlayChoice.Android(chosen.locator as AndroidGameLocator),
            ProviderPlayChoices.choose(listOf(first, chosen), chosen.targetId, 0))
        assertEquals(ProviderPlayChoice.Android(first.locator as AndroidGameLocator),
            ProviderPlayChoices.choose(listOf(first), null, 0))
        assertEquals(ProviderPlayChoice.Elsewhere,
            ProviderPlayChoices.choose(listOf(first, chosen), null, 0))
        assertEquals(ProviderPlayChoice.Elsewhere,
            ProviderPlayChoices.choose(listOf(first), null, null))
        assertEquals(ProviderPlayChoice.NoProvider, ProviderPlayChoices.choose(emptyList(), null, 0))
    }
}
