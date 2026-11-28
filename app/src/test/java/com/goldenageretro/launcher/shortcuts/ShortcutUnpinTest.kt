/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.shortcuts

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * A removed game shortcut is unpinned from Android too (INV-746). Found on the Thor, 2026-11-03: Remove took Moonlight's
 * Desktop shortcut out of Goldenage's list, but Android still held it pinned to Goldenage. `LauncherApps.pinShortcuts`
 * replaces an app's whole pinned set for the calling launcher, so the set kept is every other pinned ID of that app
 * and profile, never another app's.
 */
class ShortcutUnpinTest {
    private val desktop = GameShortcut("com.limelight", "desk", 0, "Desktop")
    private val steam = GameShortcut("com.limelight", "steam", 0, "Steam Big Picture")
    private val doa = GameShortcut("emu.x360mobile.com", "doa4", 0, "DEAD OR ALIVE 4")
    private val otherProfile = GameShortcut("com.limelight", "desk-work", 10, "Desktop (work)")

    @Test fun removingOneLeavesTheAppsOtherPinsAndNoOtherApps() {
        assertEquals(listOf("steam"), GameShortcuts.pinsAfterRemoving(listOf("desk", "steam"), desktop))
    }

    @Test fun removingTheLastPinLeavesNone() {
        assertEquals(emptyList<String>(), GameShortcuts.pinsAfterRemoving(listOf("desk"), desktop))
    }

    @Test fun anIdNotPinnedChangesNothing() {
        assertEquals(listOf("steam"), GameShortcuts.pinsAfterRemoving(listOf("steam"), desktop))
    }

    @Test fun theUnpinIsForTheRemovedShortcutsOwnAppAndProfile() {
        assertEquals("com.limelight", desktop.packageName)
        assertEquals(listOf("doa4"), GameShortcuts.pinsAfterRemoving(listOf("doa4"), steam.copy(packageName = doa.packageName, shortcutId = "x")))
        assertEquals(10L, otherProfile.userSerial)
    }
}
