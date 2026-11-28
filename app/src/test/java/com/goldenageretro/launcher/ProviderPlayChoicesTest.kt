/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import com.goldenageretro.persistence.providers.AndroidGameLocator
import com.goldenageretro.persistence.providers.AppShortcutLocator
import com.goldenageretro.persistence.providers.GameNativeSteamLocator
import com.goldenageretro.persistence.providers.GameProviderInstance
import com.goldenageretro.persistence.providers.GameProviderKind
import com.goldenageretro.persistence.providers.GameProviderLocator
import com.goldenageretro.persistence.providers.GameProviderTarget
import com.goldenageretro.persistence.providers.SteamLibraryLocator
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Step 4 of docs/plans/UNIFIED-LIBRARY-UI.md: which target Play on a provider-only card starts (INV-501). */
class ProviderPlayChoicesTest {
    private val game = UUID.randomUUID()
    private val here = 0L
    private val work = 10L

    private fun target(locator: GameProviderLocator, kind: GameProviderKind = locator.kind) = GameProviderTarget(
        UUID.randomUUID(), game, GameProviderInstance(UUID.randomUUID(), kind, "provider"), "item-${UUID.randomUUID()}", locator)

    private fun android(serial: Long, name: String = "com.example.game") =
        target(AndroidGameLocator(name, "$name.Main", serial))

    @Test fun noTargetIsALocalGameWithNoSystemYet() {
        assertEquals(ProviderPlayChoice.NoProvider, ProviderPlayChoices.choose(emptyList(), null, here))
    }

    @Test fun theOneCopyInThisProfileStarts() {
        val copy = android(here)
        assertEquals(ProviderPlayChoice.Android(copy.locator as AndroidGameLocator),
            ProviderPlayChoices.choose(listOf(copy, android(work)), null, here))
    }

    @Test fun anotherProfilesCopyIsNeverTriedInItsPlace() {
        assertEquals(ProviderPlayChoice.Elsewhere, ProviderPlayChoices.choose(listOf(android(work)), null, here))
        assertEquals("an unknown profile starts nothing", ProviderPlayChoice.Elsewhere,
            ProviderPlayChoices.choose(listOf(android(here)), null, null))
    }

    @Test fun withSeveralCopiesHereTheRememberedChoiceWinsAndNothingIsGuessed() {
        val first = android(here, "com.example.one")
        val second = android(here, "com.example.two")
        assertEquals(ProviderPlayChoice.Elsewhere, ProviderPlayChoices.choose(listOf(first, second), null, here))
        assertEquals(ProviderPlayChoice.Android(second.locator as AndroidGameLocator),
            ProviderPlayChoices.choose(listOf(first, second), second.targetId, here))
    }

    @Test fun aRememberedChoiceInAnotherProfileNeverSubstitutesThisProfilesCopy() {
        val elsewhere = android(work)
        val mine = android(here)
        assertEquals(ProviderPlayChoice.Elsewhere,
            ProviderPlayChoices.choose(listOf(elsewhere, mine), elsewhere.targetId, here))
    }

    @Test fun aKeptShortcutInThisProfileStartsAndAnotherProfilesNever() {
        val mine = target(AppShortcutLocator("com.limelight", "game-1", here))
        val theirs = target(AppShortcutLocator("com.limelight", "game-1", work))
        assertEquals(ProviderPlayChoice.Shortcut(mine.locator as AppShortcutLocator),
            ProviderPlayChoices.choose(listOf(theirs, mine), null, here))
        assertEquals(ProviderPlayChoice.Elsewhere, ProviderPlayChoices.choose(listOf(theirs), theirs.targetId, here))
        assertEquals("a shortcut and an Android copy here: nothing is guessed", ProviderPlayChoice.Elsewhere,
            ProviderPlayChoices.choose(listOf(mine, android(here)), null, here))
        assertEquals(ProviderPlayChoice.Shortcut(mine.locator as AppShortcutLocator),
            ProviderPlayChoices.choose(listOf(mine, android(here)), mine.targetId, here))
    }

    @Test fun anOwnedSteamGameInThisProfileStartsAndAnotherProfilesNever() {
        val mine = target(SteamLibraryLocator(570, here))
        assertEquals(ProviderPlayChoice.Steam(mine.locator as SteamLibraryLocator),
            ProviderPlayChoices.choose(listOf(mine), null, here))
        assertEquals(ProviderPlayChoice.Elsewhere,
            ProviderPlayChoices.choose(listOf(target(SteamLibraryLocator(570, work))), null, here))
    }

    /** Step 6: the Library and its search strip say the same thing after Play; a handoff says nothing (INV-18). */
    @Test fun eachOutcomeIsSaidOneWayEverywhere() {
        assertNull(UnifiedProviderStart.Sent.text())
        assertNull(UnifiedProviderStart.NotInFront.text())
        assertEquals(R.string.launch_needs_system, UnifiedProviderStart.NoProvider.text())
        assertEquals(R.string.unified_play_elsewhere, UnifiedProviderStart.Elsewhere.text())
        assertEquals(R.string.steam_opened_link, UnifiedProviderStart.Said(R.string.steam_opened_link).text())
    }

    @Test fun anotherProvidersGameStartsFromItsOwnApp() {
        assertEquals(ProviderPlayChoice.Elsewhere,
            ProviderPlayChoices.choose(listOf(target(GameNativeSteamLocator(570, here))), null, here))
    }
    @Test fun aMissingRememberedTargetNeverSubstitutesTheOnlyRemainingCopy() {
        assertEquals(ProviderPlayChoice.Elsewhere,
            ProviderPlayChoices.choose(listOf(android(here)), UUID.randomUUID(), here))
    }

    @Test fun aRememberedUnsupportedTargetNeverSubstitutesAnAndroidCopy() {
        val preferred = target(GameNativeSteamLocator(570, here))
        assertEquals(ProviderPlayChoice.Elsewhere,
            ProviderPlayChoices.choose(listOf(preferred, android(here)), preferred.targetId, here))
    }

}
