/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.apps

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

/** Pure JVM unit tests for [AppsViewModel] state transitions and category classification. */
class AppsViewModelTest {
    @Test fun classifyAppCategoryDistinguishesEmulatorsGamesAndTools() {
        assertEquals(AppCategory.EMULATORS, classifyAppCategory("com.retroarch.aarch64", "RetroArch"))
        assertEquals(AppCategory.EMULATORS, classifyAppCategory("org.dolphinemu.dolphinemu", "Dolphin"))
        assertEquals(AppCategory.EMULATORS, classifyAppCategory("com.github.stenzek.duckstation", "DuckStation"))
        assertEquals(AppCategory.GAMES, classifyAppCategory("com.valvesoftware.android.steam.community", "Steam"))
        assertEquals(AppCategory.GAMES, classifyAppCategory("com.limelight", "Moonlight Game Streaming"))
        assertEquals(AppCategory.TOOLS, classifyAppCategory("com.android.settings", "Settings"))
        assertEquals(AppCategory.TOOLS, classifyAppCategory("dev.imranr.obtainium", "Obtainium"))
    }

    @Test fun stateTransitionsUpdateRefreshLiveCategoryAndMessage() {
        val vm = AppsViewModel()
        assertEquals(0, vm.current.refreshes)
        assertEquals(AppCategory.ALL, vm.current.activeCategory)
        assertNull(vm.current.filteredApps)
        assertNull(vm.current.highlightedApp)

        vm.bumpRefresh()
        vm.bumpRefresh()
        assertEquals(2, vm.current.refreshes)

        vm.setLive(false)
        assertFalse(vm.current.live)

        vm.selectCategory(AppCategory.EMULATORS)
        assertEquals(AppCategory.EMULATORS, vm.current.activeCategory)

        vm.setMessage("Could not open app")
        assertEquals("Could not open app", vm.current.message)
        vm.setMessage(null)
        assertNull(vm.current.message)

        vm.setFocusTileKey("pkg/act#0")
        assertEquals("pkg/act#0", vm.current.focusTileKey)
    }
}
