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

/** A Wii U code file can name only its own title directory inside the already selected tree. */
class WiiUTitleDirectoryTest {
    @Test fun codeFilesResolveToTheirOwnTitleRoot() {
        assertEquals("primary:Games/WiiU/First", EmulatorRoutes.titleDirectoryId(
            "primary:Games", "primary:Games/WiiU/First/code/Game.rpx"))
        assertEquals("1234-ABCD:Second", EmulatorRoutes.titleDirectoryId(
            "1234-ABCD:Second", "1234-ABCD:Second/code/Game.elf"))
    }

    @Test fun aNarrowCodeTreeNeverGrantsItsParentOrSibling() {
        for ((tree, document) in listOf(
            "primary:Games/First/code" to "primary:Games/First/code/Game.rpx",
            "primary:Games/First" to "primary:Games/Second/code/Game.rpx",
            "primary:Games" to "primary:Games-other/First/code/Game.rpx",
            "primary:Games" to "1234-ABCD:Games/First/code/Game.rpx",
            "primary:Games" to "primary:Games/../First/code/Game.rpx",
            "primary:Games" to "primary:Games/First/Game.rpx",
            "primary:" to "primary:code/Game.rpx",
            "primary:Games" to "primary:Games/First/code/Game.wua",
        )) assertNull("$tree -> $document", EmulatorRoutes.titleDirectoryId(tree, document))
    }
}
