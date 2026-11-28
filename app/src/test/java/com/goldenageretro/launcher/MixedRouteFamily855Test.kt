/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import com.goldenageretro.persistence.LaunchChoiceSnapshot
import com.goldenageretro.persistence.LaunchPreference
import com.goldenageretro.persistence.ProviderReadStamp
import com.goldenageretro.persistence.ProviderTargetView
import com.goldenageretro.persistence.providers.AndroidGameLocator
import com.goldenageretro.persistence.providers.GameProviderInstance
import com.goldenageretro.persistence.providers.GameProviderLocator
import com.goldenageretro.persistence.providers.GameProviderTarget
import com.goldenageretro.persistence.providers.LocalGameLocator
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Test

/** Existing canonical choice and typed content identity, independent of installation availability or revision order. */
class MixedRouteFamily855Test {
    private val game = UUID.randomUUID()
    private val generation = UUID.randomUUID()
    private val absent = LaunchPreference(null, null, null, 0)
    private val local = LaunchChoiceSnapshot(generation, 1, game.toString(), "psp", UUID.randomUUID(), 1, absent, absent)
    private val provider = option(AndroidGameLocator("com.example.fixture", "com.example.fixture.Main", 0))
    private val ownLocal = option(LocalGameLocator(game))

    private fun option(locator: GameProviderLocator): ProviderPlayOption {
        val target = GameProviderTarget(UUID.randomUUID(), game,
            GameProviderInstance(UUID.randomUUID(), locator.kind, "Fixture"), "owned", locator)
        return ProviderPlayOption(ProviderTargetView(target, "Fixture", 1, 1), "Fixture", null, false)
    }

    private fun options(preferred: UUID? = null, snapshot: LaunchChoiceSnapshot? = local,
        targets: List<ProviderPlayOption> = listOf(provider, ownLocal), ask: Boolean = false,
        outdated: Boolean = false, identity: Long? = 1) = ProviderPlayOptions(
        ProviderReadStamp(generation, 1, 1), game, identity, targets, preferred, 1, ask, outdated, snapshot)

    @Test fun canonicalProviderWinsOverLegacyLocalEvenWhenUnavailable() {
        val oldLocal = local.copy(game = LaunchPreference("ppsspp.view", "old-installation", false, 9))
        for (available in listOf(false, true)) {
            val target = provider.copy(available = available)
            assertEquals("availability cannot substitute the legacy emulator", MixedRouteFamily.Provider,
                mixedRouteFamily(options(target.view.target.targetId, oldLocal, listOf(target, ownLocal))))
        }
    }

    @Test fun missingOrUnsettledPolicyNeverGuessesAProviderOrAReplacement() {
        assertEquals(MixedRouteFamily.Unavailable, mixedRouteFamily(options(snapshot = null)))
        assertEquals(MixedRouteFamily.Choose, mixedRouteFamily(options(identity = null)))
        assertEquals(MixedRouteFamily.Choose, mixedRouteFamily(options(outdated = true)))
        assertEquals(MixedRouteFamily.Choose, mixedRouteFamily(options(ask = true)))
        assertEquals(MixedRouteFamily.Choose, mixedRouteFamily(options(preferred = UUID.randomUUID())))
        assertEquals(MixedRouteFamily.Choose, mixedRouteFamily(options()))
        val system = local.copy(system = LaunchPreference("ppsspp.view", "system-installation", false, 1))
        assertEquals("a system default does not choose between canonical sources", MixedRouteFamily.Choose,
            mixedRouteFamily(options(snapshot = system)))
        assertEquals(MixedRouteFamily.Local, mixedRouteFamily(options(targets = listOf(ownLocal))))
    }

    @Test fun onlyTheMatchingTypedLocalIdentitySelectsTheLocalFamily() {
        assertEquals(MixedRouteFamily.Local,
            mixedRouteFamily(options(preferred = ownLocal.view.target.targetId)))
        val other = option(LocalGameLocator(UUID.randomUUID()))
        assertEquals(MixedRouteFamily.Choose,
            mixedRouteFamily(options(preferred = other.view.target.targetId, targets = listOf(provider, other))))
        val legacy = local.copy(game = LaunchPreference("ppsspp.view", "owned-installation", false, 1))
        assertEquals(MixedRouteFamily.Local, mixedRouteFamily(options(snapshot = legacy)))
        assertEquals(MixedRouteFamily.Choose,
            mixedRouteFamily(options(snapshot = legacy.copy(game = legacy.game.copy(askEveryTime = true)))))
    }
}
