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
        )) assertNull("$tree -> $doc", EmulatorRoutes.ps3DirectoryId(tree, doc))
    }
}
