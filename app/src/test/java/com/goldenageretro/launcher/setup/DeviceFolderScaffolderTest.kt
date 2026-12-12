/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.setup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Verifies Design Rule #1 additive folder scaffolding never duplicates or renames existing user folders. */
class DeviceFolderScaffolderTest {

    @Test
    fun planSkipsExistingFoldersRegardlessOfCasing() {
        val existing = listOf("SNES", "GameCube", "PS2", "N64", "gba", "Custom Arcade")
        val missing = DeviceFolderScaffolder.planMissingFolders(existing)
        assertFalse("Existing SNES must stay untouched", "snes" in missing)
        assertFalse("Existing PS2 must stay untouched", "ps2" in missing)
        assertFalse("Existing N64 must stay untouched", "n64" in missing)
        assertFalse("Existing gba must stay untouched", "gba" in missing)
        assertTrue("Missing dreamcast should be planned", "dreamcast" in missing)
        assertTrue("Missing psp should be planned", "psp" in missing)
    }

    @Test
    fun planReturnsEmptyWhenAllDefaultFoldersExist() {
        val existing = DeviceFolderScaffolder.DEFAULT_PLATFORM_FOLDERS.map { it.uppercase() }
        val missing = DeviceFolderScaffolder.planMissingFolders(existing)
        assertEquals(emptyList<String>(), missing)
    }
}
