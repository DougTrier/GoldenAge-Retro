/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import com.goldenageretro.persistence.providers.GameProviderInstance
import com.goldenageretro.persistence.providers.GameProviderKind
import com.goldenageretro.persistence.providers.GameProviderTarget
import com.goldenageretro.persistence.providers.MoonlightApplication
import com.goldenageretro.persistence.providers.MoonlightGameLocator
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.UUID

/**
 * INV-836 (the Thor, 2026-11-05): Desktop and Steam Big Picture, found on Doug's Sunshine PC, said "Open this game from
 * its provider's page" on Play. A paired host's title with its verified numeric ID is Moonlight's to start; a title
 * known only by name is never sent.
 */
class MoonlightChoice1147Test {
    private val game = UUID.randomUUID()
    private fun target(app: MoonlightApplication) = GameProviderTarget(UUID.randomUUID(), game,
        GameProviderInstance(UUID.randomUUID(), GameProviderKind.MOONLIGHT, "Sunshine"), "item-${UUID.randomUUID()}",
        MoonlightGameLocator(UUID.randomUUID(), app))

    @Test fun aVerifiedSunshineTitleStartsThroughMoonlight() {
        val title = target(MoonlightApplication.VerifiedId(881448767))
        assertEquals(ProviderPlayChoice.Moonlight(title.locator as MoonlightGameLocator),
            ProviderPlayChoices.choose(listOf(title), null, 0L))
    }

    @Test fun aTitleKnownOnlyByNameIsNeverSent() {
        assertEquals(ProviderPlayChoice.Elsewhere,
            ProviderPlayChoices.choose(listOf(target(MoonlightApplication.ExactName("Desktop"))), null, 0L))
    }
}
