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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** INV-869: which page of a game's manual is asked for, and whether it could be read. */
class ManualPageCursorTest {
    @Test
    fun theReaderOpensAtThePageItWasGiven() {
        assertEquals(0, ManualPageCursor().index)
        assertEquals(4, ManualPageCursor(start = 4).index)
    }

    @Test
    fun pagesTurnFromThePageShownNeverPastEitherEnd() {
        val pages = ManualPageCursor()
        pages.back(shown = 0)
        assertEquals("never before the first", 0, pages.index)
        pages.next(shown = 0, count = 3)
        assertEquals(1, pages.index)
        pages.next(shown = 2, count = 3)
        assertEquals("never past the last; nothing changes", 1, pages.index)
        pages.back(shown = 2)
        assertEquals("back from the page shown", 1, pages.index)
    }

    @Test
    fun theReaderTurnsWithinTheCountAndNotBeforeItIsKnown() {
        val reader = ManualPageCursor(start = 1)
        reader.turn(by = 1, count = null)
        assertEquals("no count yet: nothing turns", 1, reader.index)
        reader.turn(by = 1, count = 3)
        assertEquals(2, reader.index)
        reader.turn(by = 1, count = 3)
        assertEquals("never past the last", 2, reader.index)
        reader.turn(by = -5, count = 3)
        assertEquals("never before the first", 0, reader.index)
    }

    @Test
    fun anUnreadablePageIsSaidUntilAPageIsRead() {
        val pages = ManualPageCursor()
        assertFalse(pages.failed)
        pages.read(found = false)
        assertTrue(pages.failed)
        pages.read(found = true)
        assertFalse(pages.failed)
    }
}
