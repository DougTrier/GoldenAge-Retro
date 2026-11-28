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
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.persistence.LibraryGamePreview
import com.goldenageretro.persistence.LibraryTitleSource
import com.goldenageretro.persistence.SearchLibrary
import com.goldenageretro.persistence.providers.GameProviderKind
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/** Only source presentation and existing local refusal; no discovery, files, launch, account or settings action. */
@RunWith(AndroidJUnit4::class)
class LibrarySource848Test {
    private val resources848 = InstrumentationRegistry.getInstrumentation().targetContext.resources
    private val local848 = LibraryGamePreview(UUID.randomUUID(), null, "Source boundary", LibraryTitleSource.UNKNOWN,
        false, false, false, 0, 0, 0, false)
    private fun label848(game: LibraryGamePreview) = libraryGameSourceLabel(resources848, game)
    private fun word848(id: Int) = resources848.getString(id)

    @Test fun unresolvedLocalAndMixedSourcesStillNeedTheirSystemAndNeverGainLaunchAuthority() {
        val missing = word848(R.string.browser_no_system)
        assertEquals(missing, label848(local848))
        assertEquals(missing, label848(local848.copy(editable = true)))
        assertEquals(missing, label848(local848.copy(providerKinds = listOf(GameProviderKind.ANDROID))))
        assertEquals(SearchLibrary.systemName("nes"), label848(local848.copy(platformId = "nes")))
        assertEquals(SearchLibrary.systemName("nes"), label848(local848.copy(platformId = "nes",
            hasCurrentLocalSource = false, providerKinds = listOf(GameProviderKind.STEAM))))
        assertEquals(R.string.launch_needs_system, PlayBlock.reason(local848.platformId))
    }

    @Test fun providerKindsAndUnknownMembershipHaveTruthfulLabelsWithoutPretendingTheyCanLaunch() {
        val provider = local848.copy(hasCurrentLocalSource = false)
        val cases = listOf(GameProviderKind.ANDROID to R.string.unified_provider_android,
            GameProviderKind.MOONLIGHT to R.string.unified_provider_moonlight,
            GameProviderKind.STEAM to R.string.unified_provider_steam,
            GameProviderKind.APP_SHORTCUT to R.string.shortcuts_title,
            GameProviderKind("future-source") to R.string.source848_other_app)
        cases.forEach { (kind, expected) ->
            assertEquals(word848(expected), label848(provider.copy(providerKinds = listOf(kind))))
        }
        assertEquals(word848(R.string.source848_unavailable), label848(provider))
        assertEquals(word848(R.string.source848_unavailable),
            label848(provider.copy(providerKinds = listOf(GameProviderKind.LOCAL))))
        assertEquals(word848(R.string.unified_provider_android) + " · " + word848(R.string.unified_provider_steam),
            label848(provider.copy(providerKinds = listOf(GameProviderKind.ANDROID, GameProviderKind.STEAM,
                GameProviderKind.ANDROID))))
    }
}
