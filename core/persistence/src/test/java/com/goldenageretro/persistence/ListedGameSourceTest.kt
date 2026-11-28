/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import com.goldenageretro.persistence.providers.AndroidGameLocator
import com.goldenageretro.persistence.providers.AppShortcutLocator
import com.goldenageretro.persistence.providers.MoonlightApplication
import com.goldenageretro.persistence.providers.MoonlightGameLocator
import java.util.UUID
import com.goldenageretro.persistence.providers.SteamLibraryLocator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Step 5 (baselines 640-641): each kept list's keys are exact, profile-bound, and only for its own locators. */
class ListedGameSourceTest {
    private val shortcut = AppShortcutLocator("com.limelight", "app:1", 0)
    private val steam = SteamLibraryLocator(570, 0)

    @Test fun keysAreExactLiteralsWithLengthPrefixes() {
        assertEquals("shortcut-group-v1:0:13:com.limelight:5:app:1", ListedGameSource.SHORTCUTS.group(shortcut))
        assertEquals("shortcut-target-v1:0:13:com.limelight:5:app:1", ListedGameSource.SHORTCUTS.target(shortcut))
        assertEquals("steam-owned-group-v1:0:570", ListedGameSource.STEAM.group(steam))
        assertEquals("steam-owned-target-v1:0:570", ListedGameSource.STEAM.target(steam))
    }

    @Test fun aDelimiterInAFieldNeverMakesTwoShortcutsOne() {
        val a = AppShortcutLocator("a.b", "c:d", 0)
        val b = AppShortcutLocator("a.b:c", "d", 0)
        assertNotEquals(ListedGameSource.SHORTCUTS.group(a), ListedGameSource.SHORTCUTS.group(b))
    }

    @Test fun theProfileIsPartOfTheKey() {
        assertNotEquals(ListedGameSource.STEAM.group(steam), ListedGameSource.STEAM.group(steam.copy(userSerial = 10)))
        assertNotEquals(ListedGameSource.SHORTCUTS.group(shortcut),
            ListedGameSource.SHORTCUTS.group(shortcut.copy(userSerial = 10)))
    }

    /** Baseline 646: a Sunshine host's title is keyed by host and numeric ID; a name-only locator is not this list's. */
    @Test fun aSunshineTitleIsKeyedByItsHostAndNumericId() {
        val host = UUID(1, 2)
        val title = MoonlightGameLocator(host, MoonlightApplication.VerifiedId(7))
        assertEquals("gamestream-group-v1:$host:7", ListedGameSource.SUNSHINE.group(title))
        assertNotEquals(ListedGameSource.SUNSHINE.group(title),
            ListedGameSource.SUNSHINE.group(MoonlightGameLocator(UUID(3, 4), MoonlightApplication.VerifiedId(7))))
        assertNull(ListedGameSource.SUNSHINE.group(MoonlightGameLocator(host, MoonlightApplication.ExactName("Desktop"))))
        assertNull(ListedGameSource.SUNSHINE.group(steam))
        assertNull(ListedGameSource.STEAM.group(title))
    }

    @Test fun aSourceTakesOnlyItsOwnLocators() {
        assertNull(ListedGameSource.STEAM.group(shortcut))
        assertNull(ListedGameSource.SHORTCUTS.target(steam))
        assertNull(ListedGameSource.SHORTCUTS.group(AndroidGameLocator("com.limelight", "com.limelight.Main", 0)))
    }
}
