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
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Verifies multi-drive ROM and BIOS folder detection across real-world naming conventions. */
class DeviceStorageProbeTest {
    @get:Rule
    val temp = TemporaryFolder()

    @Test fun discoversTwoDrivesAndRealWorldRomAndBiosFolders() {
        val internal = temp.newFolder("internal")
        val sdCard = temp.newFolder("sd")
        File(internal, "Games").mkdirs()
        File(sdCard, "Roms").mkdirs()
        File(sdCard, "Bios Files").mkdirs()
        File(sdCard, "Keys").mkdirs()
        File(sdCard, "ES-DE/downloaded_media").mkdirs()

        val drives = listOf(
            DetectedDrive("primary", "Internal Storage", isPrimary = true, rootDir = internal),
            DetectedDrive("3034-3231", "SD Card", isPrimary = false, rootDir = sdCard),
        )
        val snap = DeviceStorageProbe.discoverFromDrives(drives)
        assertEquals(2, snap.drives.size)
        assertTrue(snap.romCandidates.any { it.documentId == "primary:Games" })
        assertTrue(snap.romCandidates.any { it.documentId == "3034-3231:Roms" })
        assertTrue(snap.biosCandidates.any { it.documentId == "3034-3231:Bios Files" })
        assertTrue(snap.keysCandidates.any { it.documentId == "3034-3231:Keys" })
        assertTrue(snap.launcherArtCandidates.any { it.documentId == "3034-3231:ES-DE/downloaded_media" })
    }

    @Test fun ignoresNonExistentCandidatesToAvoidRootDeadEnd() {
        val emptyInternal = temp.newFolder("empty")
        val snap = DeviceStorageProbe.discoverFromDrives(
            listOf(DetectedDrive("primary", "Internal Storage", isPrimary = true, rootDir = emptyInternal))
        )
        assertTrue(snap.romCandidates.isEmpty())
        assertTrue(snap.biosCandidates.isEmpty())
    }
}
