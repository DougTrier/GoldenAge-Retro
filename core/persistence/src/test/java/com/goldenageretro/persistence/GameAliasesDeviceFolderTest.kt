/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * INV-829, Codex release re-audit 7: a game's recorded folder is on this device's own storage through Android's storage
 * provider or through Goldenage's own folders provider serving a device volume (`shared-`), in every build of the app;
 * never a network share it serves (`smb-`) or another app's provider.
 */
class GameAliasesDeviceFolderTest {
    @Test fun directDeviceVolumesAreThisDevicesStorage() {
        assertTrue(GameAliases.deviceFolder("com.android.externalstorage.documents", "primary:Games"))
        assertTrue(GameAliases.deviceFolder("com.android.externalstorage.documents", "ABCD-1234:Games"))
        for (build in listOf("", ".debug", ".proof")) {
            val own = "com.goldenageretro.launcher$build.ownedfolders"
            assertTrue("$own internal", GameAliases.deviceFolder(own, "shared-primary"))
            assertTrue("$own SD card", GameAliases.deviceFolder(own, "shared-ABCD-1234"))
            assertTrue("$own own game folder", GameAliases.deviceFolder(own, "internal"))
            assertTrue("$own own folder on a card", GameAliases.deviceFolder(own, "ABCD-1234"))
            assertFalse("$own network share", GameAliases.deviceFolder(own, "smb-0000abcd"))
        }
        assertFalse("another app's provider", GameAliases.deviceFolder("com.other.provider", "shared-primary"))
        assertFalse("a lookalike",
            GameAliases.deviceFolder("com.goldenageretro.launcher.ownedfolders.x", "shared-primary"))
        assertFalse("nothing recorded", GameAliases.deviceFolder("", ""))
    }
}
