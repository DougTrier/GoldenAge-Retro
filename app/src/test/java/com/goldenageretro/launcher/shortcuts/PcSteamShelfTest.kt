/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.shortcuts

import com.goldenageretro.launcher.R
import com.goldenageretro.launcher.storage.ListEdit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PcSteamShelfTest {
    private val desktop = GameShortcut("com.limelight", "desktop:0", 0, "Desktop")

    @Test fun retroidMoonlightIsALauncherWithoutHostHandoff() {
        val packageName = "com.limelight.unofficialA"
        org.junit.Assert.assertTrue(packageName in PcSteamCatalog.LAUNCHER_PACKAGES)
        org.junit.Assert.assertFalse(packageName in MoonlightStarts.PACKAGES)
    }

    @Test fun cardAndManageDialogKeysDistinguishProfilesAndSurviveRenaming() {
        val work = desktop.copy(userSerial = 10)
        val kept = GameShortcuts.withKept(listOf(desktop), work)
        assertEquals(2, kept.size)
        val keys = kept.map { PcSteamCardItem.Shortcut(it).key }
        assertNotEquals(keys.first(), keys.last())
        assertEquals(keys.first(), PcSteamCardItem.Shortcut(desktop.copy(label = "Renamed")).key)
        assertEquals(work, kept.single { PcSteamCardItem.Shortcut(it).key == keys.last() })
    }

    @Test fun duplicateSavedRowsDoNotCreateDuplicateGridKeys() {
        val rows = listOf(desktop, desktop, desktop.copy(userSerial = 10))
        assertEquals(2, PcSteamCatalog.shortcutCards(rows).size)
    }

    @Test fun onlyConfirmedShortcutRemovalReportsSuccess() {
        val failed = R.string.shortcuts_not_removed
        assertNull(shortcutEditFailure(ListEdit.SAVED, failed))
        assertEquals(failed, shortcutEditFailure(ListEdit.REFUSED, failed))
        assertEquals(failed, shortcutEditFailure(ListEdit.NOT_SAVED, failed))
        assertEquals(R.string.shortcuts_unreadable, shortcutEditFailure(ListEdit.UNREADABLE, failed))
        assertEquals(R.string.shortcuts_unconfirmed, shortcutEditFailure(ListEdit.UNCONFIRMED, failed))
    }
}
