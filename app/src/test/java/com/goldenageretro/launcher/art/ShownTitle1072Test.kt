/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.art

import com.goldenageretro.launcher.art.GameIdentify.By
import com.goldenageretro.launcher.art.GameIdentify.Named
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * INV-683 (baseline 1072): the identified release name becomes the shown title only from a sure identification, and
 * only its name part; the region and language brackets stay with the file's own label.
 */
class ShownTitle1072Test {
    private val release = "Animal Crossing - New Leaf (Europe) (En,Fr,De,Es,It)"

    @Test fun aSureIdentificationGivesTheNameWithoutItsBrackets() {
        for (by in listOf(By.HEADER, By.FILE_NAME_CODE, By.CHECKSUM, By.NAME)) {
            assertEquals("$by", "Animal Crossing - New Leaf", GameIdentify.shownTitle(Named(release, by)))
        }
        assertEquals("Super Mario 64", GameIdentify.shownTitle(Named("Super Mario 64 (USA)", By.CHECKSUM)))
        assertEquals("A name with no brackets stays whole", "Tetris", GameIdentify.shownTitle(Named("Tetris", By.HEADER)))
    }

    /** A loosened title match can pick the wrong release, so it never renames a game. */
    @Test fun aLooseTitleMatchOrNothingRenamesNothing() {
        assertNull(GameIdentify.shownTitle(Named(release, By.TITLE)))
        assertNull(GameIdentify.shownTitle(null))
        assertNull("only brackets", GameIdentify.shownTitle(Named("   ", By.HEADER)))
    }
}
