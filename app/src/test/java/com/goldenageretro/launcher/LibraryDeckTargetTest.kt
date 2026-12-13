/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LibraryDeckTargetTest {
    @Test fun secondCardOnTheSmallScreenWinsEvenIfOldFocusIsOffscreen() {
        // The RG DS viewport spans y=144..435. Only the second row is on screen.
        for (focus in listOf(null, "first")) {
            val target = LibraryDeckTarget(144, 435, focus)
            target.consider(0, "first", "first", -147, 291)
            target.consider(1, "second", "second", 144, 291)
            target.consider(2, "third", "third", 435, 291)
            assertEquals(1, target.index)
        }
    }

    @Test fun touchScrollUsesTheLargestVisiblePartWhileActualVisibleFocusWins() {
        fun picked(focus: String?): Int? {
            val target = LibraryDeckTarget(174, 435, focus)
            target.consider(0, "first", "first", -2, 251)
            target.consider(1, "second", "second", 260, 251)
            return target.index
        }
        assertEquals(1, picked(null))
        assertEquals(0, picked("first"))
        assertEquals(1, picked("second"))
    }

    @Test fun staleKeysFromPreviousSortAndNonGameHeadersCannotLaunch() {
        val target = LibraryDeckTarget(0, 500, "old")
        target.consider(-1, "header", null, 0, 64)
        target.consider(0, "old", "current", 64, 436)
        assertNull(target.index)
        target.consider(0, "current", "current", 64, 436)
        assertEquals(0, target.index)
    }

    @Test fun rtlOrMultiColumnTiesFollowRenderedOrderAndTallCardsCanStillBeChosen() {
        val target = LibraryDeckTarget(-12, 200, null)
        target.consider(7, "later", "later", -16, 600)
        target.consider(6, "earlier", "earlier", -16, 600)
        assertEquals(6, target.index)
    }
}
