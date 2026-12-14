/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import com.goldenageretro.launcher.launch.RouteChoiceReason
import com.goldenageretro.launcher.launch.RouteChoices
import com.goldenageretro.persistence.LaunchChoiceSnapshot
import com.goldenageretro.persistence.LaunchPreference
import com.goldenageretro.persistence.LibraryGamePreview
import com.goldenageretro.persistence.LibraryTitleSource
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Behavioral regression tests for Slot Machine modal/pool guards and ShellRouter navigation
 * (ASTRA-IN-01, DEEPSEEK-033/113/114).
 */
class SlotAndShellRemediationRegressionTest {

    private fun preview(id: Long, title: String, platform: String, unavailable: Boolean = false) =
        LibraryGamePreview(
            gameId = UUID(0L, id),
            platformId = platform,
            title = title,
            titleSource = LibraryTitleSource.SOURCE_LABEL,
            unavailable = unavailable,
            favorite = false,
            hidden = false,
            favoriteRevision = 0L,
            hiddenRevision = 0L,
            identityLinkRevision = 1L,
            editable = true,
        )

    @Test fun playWithChooserBlocksSpinAndSpinBegunRetiresChooser() {
        val g1Id = UUID(0L, 1L)
        val g1 = ReelGame(g1Id.toString(), "Super Mario Bros.", "nes", 1L, preview(1L, "Super Mario Bros.", "nes"))
        val census = LibraryCensus(listOf(g1), mapOf("nes" to SystemCount(1, 0)), unsorted = 0)
        val state = RandomGamePanelState()
        state.ready(census, SlotMachine(listOf(g1), genreOf = { null }))

        assertTrue(state.spinGate(switchesRead = true) is SpinGate.Go)
        val absent = LaunchPreference(null, null, null, 0L)
        val snapshot = LaunchChoiceSnapshot(UUID(1, 1), 1, g1.id, "nes", UUID(2, 2), 1, absent, absent)
        val emptyChoices = RouteChoices(snapshot, emptyList(), RouteChoiceReason.Unchosen)
        val sheet = SlotPlayWith(g1, emptyChoices, originSpins = state.spins)
        state.showPlayWith(sheet)
        assertEquals(
            "Lower-deck or primary spin must be blocked while Play-with chooser is open (ASTRA-IN-01)",
            SpinGate.Bounce,
            state.spinGate(switchesRead = true),
        )

        // Defense-in-depth: spinBegun() must also close any open chooser
        state.spinBegun()
        assertNull(state.playWith)
        assertEquals(1, state.spins)
        assertTrue(state.spins != sheet.originSpins)
    }

    @Test fun libraryCensusTracksAwaySeparatelyWhilePreservingInv584Pool() {
        val census = LibraryCensus.of(
            listOf(
                preview(1L, "Online Game", "nes", unavailable = false),
                preview(2L, "Offline SD Game", "nes", unavailable = true),
            ),
        )
        assertEquals(2, census.pool.size)
        assertEquals(1, census.systems["nes"]?.reachable)
        assertEquals(1, census.systems["nes"]?.away)
    }

    @Test fun shellRouterOpenLibraryRootDismissesOverlaysAndSettingsBackPreservesWizard() {
        val router = ShellRouterState()
        router.discoverOpen = true
        router.quickOpen = true
        router.openLibraryRoot()
        assertFalse(router.discoverOpen)
        assertFalse(router.quickOpen)
        assertEquals(Page.LIBRARY, router.page)

        router.openFromDeviceSetup("emulators")
        assertTrue(router.returnToDeviceSetup)
        router.handleSettingsSectionBack()
        assertEquals("device-setup", router.section)
        assertFalse(router.returnToDeviceSetup)
    }
}
