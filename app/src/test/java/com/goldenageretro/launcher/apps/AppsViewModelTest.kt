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

/** Pure JVM unit tests for [AppsViewModel] state transitions, category filtering, focus highlight, and scroll index. */
class AppsViewModelTest {
    private data class FakeApp(val pkg: String, val label: String) {
        val key: String get() = "$pkg/$label"
    }

    @Test fun classifyAppCategoryDistinguishesEmulatorsGamesAndTools() {
        assertEquals(AppCategory.EMULATORS, classifyAppCategory("com.retroarch.aarch64", "RetroArch"))
        assertEquals(AppCategory.EMULATORS, classifyAppCategory("org.dolphinemu.dolphinemu", "Dolphin"))
        assertEquals(AppCategory.EMULATORS, classifyAppCategory("com.github.stenzek.duckstation", "DuckStation"))
        assertEquals(AppCategory.GAMES, classifyAppCategory("com.valvesoftware.android.steam.community", "Steam"))
        assertEquals(AppCategory.GAMES, classifyAppCategory("com.limelight", "Moonlight Game Streaming"))
        assertEquals(AppCategory.TOOLS, classifyAppCategory("com.android.settings", "Settings"))
        assertEquals(AppCategory.TOOLS, classifyAppCategory("dev.imranr.obtainium", "Obtainium"))
    }

    @Test fun stateTransitionsUpdateRefreshLiveCategoryViewAndReset() {
        val vm = AppsViewModel.factory.create(AppsViewModel::class.java)
        assertEquals(0, vm.current.refreshes)
        assertEquals(AppCategory.ALL, vm.current.activeCategory)
        assertNull(vm.current.filteredApps)
        assertNull(vm.current.highlightedApp)

        vm.applyView(AppsView(emptyList(), AppsStatus.Complete))
        assertEquals(emptyList<AppEntry>(), vm.current.filteredApps)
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

        vm.resetForExit()
        assertEquals(0, vm.current.refreshes)
        assertEquals(AppCategory.ALL, vm.current.activeCategory)
        assertNull(vm.current.focusTileKey)
        assertNull(vm.current.filteredApps)
    }

    @Test fun filterHighlightAndVisibleTileIndexTrackActiveCategory() {
        val retroArch = FakeApp("com.retroarch", "RetroArch")
        val steam = FakeApp("com.valvesoftware.android.steam.community", "Steam")
        val settings = FakeApp("com.android.settings", "Settings")
        val all = listOf(retroArch, steam, settings)
        val classify: (FakeApp) -> AppCategory = { classifyAppCategory(it.pkg, it.label) }

        assertNull(filterAppsForCategory<FakeApp>(null, AppCategory.ALL, classify))
        assertNull(selectHighlightedApp<FakeApp>(null, null))

        val allVisible = filterAppsForCategory(all, AppCategory.ALL, classify)
        assertEquals(all, allVisible)
        assertEquals(retroArch, selectHighlightedApp(allVisible, null))
        assertEquals(steam, selectHighlightedApp(allVisible, steam))

        // Filtering to EMULATORS drops Steam and falls back highlight to RetroArch;
        // tile index is relative to the filtered list.
        val emulators = filterAppsForCategory(all, AppCategory.EMULATORS, classify)
        assertEquals(listOf(retroArch), emulators)
        assertEquals(retroArch, selectHighlightedApp(emulators, steam))
        assertEquals(0, findVisibleTileIndex(emulators, retroArch.key, FakeApp::key))
        assertEquals(-1, findVisibleTileIndex(emulators, settings.key, FakeApp::key))

        // Filtering to TOOLS places Settings at index 0 (NOT unfiltered index 2).
        val tools = filterAppsForCategory(all, AppCategory.TOOLS, classify)
        assertEquals(listOf(settings), tools)
        assertEquals(0, findVisibleTileIndex(tools, settings.key, FakeApp::key))
    }
}
