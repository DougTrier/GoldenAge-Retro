/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import com.goldenageretro.persistence.LibraryBrowseScope
import com.goldenageretro.persistence.LibraryPlatformFilter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure JVM state-transition tests for [ShellRouterState] (navigation, handback, overlays, and stale-turn guards). */
class ShellRouterStateTest {

    @Test fun selectTabClearsEphemeralNavigationAndResetsArtFirst() {
        val router = ShellRouterState(initialPageName = Page.SETTINGS.name, initialSection = "scraper")
        router.artFirst = true
        router.highlight = "artwork"
        router.manualRequest = ManualTopicRequest("topic-1")
        router.handedBack = LocalReturn(Page.LIBRARY.name, "", "mario", false, LocalSearchScope.ALL)
        val priorTurn = router.navigationTurn

        router.selectTab(Page.LIBRARY)

        assertEquals(Page.LIBRARY, router.page)
        assertEquals("", router.section)
        assertEquals(priorTurn + 1, router.navigationTurn)
        assertFalse("artFirst clears when leaving Settings", router.artFirst)
        assertNull(router.highlight)
        assertNull(router.manualRequest)
        assertNull(router.handedBack)
        assertNull(router.returnTo)
    }

    @Test fun openPlatformRejectsStaleTurnOrPausedLibrary() {
        val router = ShellRouterState(initialPageName = Page.SETTINGS.name, initialSection = "voice")
        val view = PlatformLibraryView(LibraryBrowseScope.LIBRARY_VISIBLE, LibraryPlatformFilter("snes"))
        val turn = router.navigationTurn

        assertFalse(
            "paused library rejects platform navigation",
            router.openPlatform(
                view, "zelda", false, LocalSearchScope.ALL, null, false, turn, Page.SETTINGS.name, "voice",
            ),
        )
        assertFalse(
            "stale turn rejects platform navigation",
            router.openPlatform(
                view, "zelda", false, LocalSearchScope.ALL, null, true, turn - 1, Page.SETTINGS.name, "voice",
            ),
        )
        assertTrue(
            "fresh turn opens platform and records return origin",
            router.openPlatform(
                view, "zelda", false, LocalSearchScope.ALL, null, true, turn, Page.SETTINGS.name, "voice",
            ),
        )
        assertEquals(Page.LIBRARY, router.page)
        assertEquals("", router.section)
        assertEquals(view, router.platformRequest?.view)
        assertNotNull(router.returnTo)
    }

    @Test fun handleLocalBackRestoresOriginAndAdvancesTurn() {
        val router = ShellRouterState(initialPageName = Page.SETTINGS.name, initialSection = "voice")
        val view = PlatformLibraryView(LibraryBrowseScope.LIBRARY_VISIBLE, LibraryPlatformFilter("nes"))
        assertTrue(
            router.openPlatform(
                view, "metroid", true, LocalSearchScope.GAMES, null, true,
                router.navigationTurn, Page.SETTINGS.name, "voice",
            ),
        )
        val turnBeforeBack = router.navigationTurn

        assertTrue(router.handleLocalBack())
        assertEquals(Page.SETTINGS, router.page)
        assertEquals("voice", router.section)
        assertEquals(turnBeforeBack + 1, router.navigationTurn)
        assertEquals("metroid", router.handedBack?.query)
        assertTrue(router.handedBack?.heard == true)
        assertNull(router.returnTo)
        assertFalse("second back is a no-op", router.handleLocalBack())
    }

    @Test fun reconcileLandingClearsOrphanedLandingState() {
        val router = ShellRouterState(initialPageName = Page.MANUAL.name)
        router.manualRequest = ManualTopicRequest("intro")
        router.highlight = "artwork"
        val gba = PlatformLibraryView(LibraryBrowseScope.LIBRARY_VISIBLE, LibraryPlatformFilter("gba"))
        router.platformRequest = PlatformLibraryRequest(gba)

        router.reconcileLanding()
        assertNotNull("manualRequest stays on Manual", router.manualRequest)
        assertNull("highlight clears off Settings root", router.highlight)
        assertNull("platformRequest clears off Library", router.platformRequest)
    }

    @Test fun reconcileLandingClearsArtFirstWhenLeavingSettings() {
        val router = ShellRouterState(initialPageName = Page.SETTINGS.name)
        router.lookUpDetails()
        assertTrue(router.artFirst)

        router.pageName = Page.LIBRARY.name
        router.reconcileLanding()
        assertFalse("artFirst must clear when navigating away from Settings", router.artFirst)
    }

    @Test fun dismissOverlaysClosesEveryModalFlag() {
        val router = ShellRouterState()
        router.quickOpen = true
        router.randomOpen = true
        router.androidOpen = true
        router.nativePortsOpen = true
        router.collectionsOpen = true
        router.discoverOpen = true
        router.shortcutsOpen = true
        router.hopOpen = true
        assertTrue(router.overlayFlags().all { it })

        router.dismissOverlays()
        assertTrue(router.overlayFlags().none { it })
    }

    @Test fun lookUpDetailsClearsStaleSettingsGroupAndReturnsToSettingsRoot() {
        val router = ShellRouterState(initialPageName = Page.SETTINGS.name)
        router.settingsGroup = SettingsCategory882.DEVICE.name
        router.section = "voice"

        router.lookUpDetails()
        assertTrue(router.artFirst)
        assertEquals("", router.section)
        assertNull("stale settingsGroup must not override Artwork category", router.settingsGroup)
        assertEquals(SettingsCategory882.ONLINE.name, router.liveSettingsCategory)
    }

    @Test fun liveSettingsCategoryMatchesSettingsTilesPriorityAcrossAllOverrides() {
        val router = ShellRouterState(initialPageName = Page.SETTINGS.name)
        assertEquals(SettingsCategory882.LIBRARY.name, router.liveSettingsCategory)

        router.settingsGroup = SettingsCategory882.TOOLS.name
        assertEquals(SettingsCategory882.TOOLS.name, router.liveSettingsCategory)

        router.settingsTile = SettingsTileKey.VOICE.key
        assertEquals(SettingsCategory882.DEVICE.name, router.liveSettingsCategory)

        router.artFirst = true
        assertEquals(SettingsCategory882.ONLINE.name, router.liveSettingsCategory)

        router.highlight = SettingsTileKey.STORAGE.key
        assertEquals(SettingsCategory882.MAINTENANCE.name, router.liveSettingsCategory)
    }

    @Test fun selectSettingsCategoryFromDeckIncrementsNonceAndClearsOverrides() {
        val router = ShellRouterState(initialPageName = Page.SETTINGS.name)
        router.artFirst = true
        router.highlight = SettingsTileKey.SCRAPER.key
        router.settingsTile = SettingsTileKey.VOICE.key
        router.settingsGroup = SettingsCategory882.DEVICE.name

        val before = router.settingsGroupNonce
        val section1 = router.selectSettingsCategoryFromDeck(SettingsCategory882.DEVICE.name)
        assertEquals("", section1)
        assertEquals(before + 1, router.settingsGroupNonce)
        assertFalse(router.artFirst)
        assertNull(router.highlight)
        assertNull(router.settingsTile)
        assertEquals(SettingsCategory882.DEVICE.name, router.liveSettingsCategory)

        val sectionShare = router.selectSettingsCategoryFromDeck(SettingsCategory882.SHARE.name)
        assertEquals("share", sectionShare)
        assertEquals(before + 2, router.settingsGroupNonce)
        assertEquals("share", router.section)
    }

    @Test fun selectSettingsGroupClearsReturnTileAndArtFirst() {
        val router = ShellRouterState(initialPageName = Page.SETTINGS.name)
        router.artFirst = true
        router.settingsTile = SettingsTileKey.VOICE.key

        router.selectSettingsGroup(SettingsCategory882.LOOK.name)
        assertEquals(SettingsCategory882.LOOK.name, router.settingsGroup)
        assertFalse(router.artFirst)
        assertNull(router.settingsTile)
        assertEquals(SettingsCategory882.LOOK.name, router.liveSettingsCategory)
    }
}
