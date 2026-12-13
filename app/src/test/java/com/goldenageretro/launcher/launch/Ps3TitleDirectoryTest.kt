/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.launch

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** A public unpacked-title handoff stays inside the already chosen game source. */
class Ps3TitleDirectoryTest {
    @Test fun discAndPsnBootFilesResolveToTheirOwnCompleteTitle() {
        assertEquals("primary:Games/First", EmulatorRoutes.ps3DirectoryId("primary:Games",
            "primary:Games/First/PS3_GAME/USRDIR/EBOOT.BIN"))
        assertEquals("primary:Games/Second", EmulatorRoutes.ps3DirectoryId("primary:Games/Second",
            "primary:Games/Second/USRDIR/EBOOT.BIN"))
        assertEquals(
            "primary:Games/ps3/Dead or Alive 5 (USA)",
            EmulatorRoutes.ps3DirectoryId("primary:Games/ps3", "primary:Games/ps3/Dead or Alive 5 (USA).ps3folder"),
        )
    }

    @Test fun ps3FolderStubResolvesDiscAndPsnEbootInsideSiblingTitleDir() {
        val root = java.nio.file.Files.createTempDirectory("ps3-eboot-test").toFile()
        try {
            val discTitle = java.io.File(root, "Dead or Alive 5 (USA)")
            val discEboot = java.io.File(discTitle, "PS3_GAME/USRDIR/EBOOT.BIN").apply {
                parentFile?.mkdirs()
                writeBytes(byteArrayOf(0x7f, 0x45, 0x4c, 0x46))
            }
            assertEquals(discEboot.canonicalPath, EmulatorRoutes.resolvePs3EbootInTitleDir(discTitle))

            val psnTitle = java.io.File(root, "After Burner Climax (USA)")
            val psnEboot = java.io.File(psnTitle, "USRDIR/EBOOT.BIN").apply {
                parentFile?.mkdirs()
                writeBytes(byteArrayOf(0x7f, 0x45, 0x4c, 0x46))
            }
            assertEquals(psnEboot.canonicalPath, EmulatorRoutes.resolvePs3EbootInTitleDir(psnTitle))

            val lowercaseTitle = java.io.File(root, "LowercaseTitle")
            val lowerEboot = java.io.File(lowercaseTitle, "ps3_game/usrdir/eboot.bin").apply {
                parentFile?.mkdirs()
                writeBytes(byteArrayOf(0x7f, 0x45, 0x4c, 0x46))
            }
            assertEquals(lowerEboot.canonicalPath, EmulatorRoutes.resolvePs3EbootInTitleDir(lowercaseTitle))

            val emptyTitle = java.io.File(root, "EmptyTitle").apply { mkdirs() }
            assertNull(EmulatorRoutes.resolvePs3EbootInTitleDir(emptyTitle))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun aBootFileNeverNamesAnUngrantedParentOrUnrelatedGame() {
        for ((tree, doc) in listOf(
            "primary:Games/First/PS3_GAME" to "primary:Games/First/PS3_GAME/USRDIR/EBOOT.BIN",
            "primary:Games/First" to "primary:Games/Second/USRDIR/EBOOT.BIN",
            "primary:Games" to "1234-ABCD:Games/First/USRDIR/EBOOT.BIN",
            "primary:Games" to "primary:Games-other/First/USRDIR/EBOOT.BIN",
            "primary:Games" to "primary:Games/../First/USRDIR/EBOOT.BIN",
            "primary:Games" to "primary:Games/First/USRDIR/Other.bin",
            "primary:Games" to "primary:Games/First/EBOOT.BIN",
            "primary:" to "primary:USRDIR/EBOOT.BIN",
            "primary:Games/ps3" to "primary:Games/ps3/...ps3folder",
            "primary:Games/ps3" to "primary:Games/ps3/..ps3folder",
            "primary:Games/ps3" to "primary:Games/ps3/.ps3folder",
        )) assertNull("$tree -> $doc", EmulatorRoutes.ps3DirectoryId(tree, doc))
    }
}
