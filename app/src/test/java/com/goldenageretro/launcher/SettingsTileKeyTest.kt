/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import com.goldenageretro.hardware.NavigationKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

/**
 * Every Settings tile can be found, or says why not (baseline 521, INV-435): the Settings page names its tiles only by
 * [SettingsTileKey], each key names the destination that finds it, the only keys without one are the two recorded
 * exceptions, and a tile whose press leaves the app or reaches the network is only highlighted, never opened.
 */
class SettingsTileKeyTest {
    private val settings = LocalNavigationDestination.entries.filter { it.kind == NavigationKind.SETTING }

    @Test fun everySettingDestinationFindsExactlyOneTileAndEveryTileIsFoundOrARecordedException() {
        for (destination in settings) {
            assertEquals("$destination", 1, SettingsTileKey.entries.count { it.destination == destination })
            assertSame(destination, SettingsTileKey.of(destination)?.destination)
        }
        // Updates alone (shown only in a release-source build); Android Home is found since baseline 524 (Doug, 2026-10-11).
        assertEquals(setOf(SettingsTileKey.UPDATES), SettingsTileKey.entries.filter { it.destination == null }.toSet())
    }

    @Test fun noPageIsATile() {
        for (page in LocalNavigationDestination.entries.filter { it.kind == NavigationKind.PAGE }) assertNull("$page", SettingsTileKey.of(page))
    }

    @Test fun onlyAndroidHomeArtworkAndRetroAchievementsAreOnlyHighlightedAndNothingElseIsPressed() {
        assertEquals(setOf(SettingsTileKey.HOME, SettingsTileKey.SCRAPER, SettingsTileKey.RETRO_ACHIEVEMENTS),
            SettingsTileKey.entries.filter { it.highlightOnly }.toSet())
        for (key in SettingsTileKey.entries) {
            if (key.highlightOnly) {
                assertEquals("$key opens no section", "", key.landingSection)
                assertEquals("$key is highlighted", key.key, key.landingHighlight)
            } else {
                assertEquals("$key opens its own section", key.key, key.landingSection)
                assertNull("$key is not merely highlighted", key.landingHighlight)
            }
        }
    }

    @Test fun playHistoryIsFoundAndOpensItsOwnSection() {
        val history = SettingsTileKey.of(LocalNavigationDestination.HISTORY_TILE)
        assertSame(SettingsTileKey.HISTORY, history)
        assertEquals("history", history?.landingSection)
    }

    @Test fun androidHomeIsFoundAndOnlyHighlighted() {
        val home = SettingsTileKey.of(LocalNavigationDestination.HOME_TILE)
        assertSame(SettingsTileKey.HOME, home)
        assertEquals("finding Android Home opens no section", "", home?.landingSection)
        assertEquals("its tile is highlighted", "home", home?.landingHighlight)
    }

    @Test fun eachKeyIsTheSectionItsTileOpens() {
        assertEquals(listOf("folders", "arrange", "voice", "review", "ignored", "home", "scraper", "cover-style", "updates",
            "history", "graphics", "panels", "retroachievements", "steam", "storage", "custom-source", "appearance",
            "backup", "recordings", "transfer", "advanced", "bios", "share", "device-setup", "keyboard"),
            SettingsTileKey.entries.map { it.key })
    }
}
