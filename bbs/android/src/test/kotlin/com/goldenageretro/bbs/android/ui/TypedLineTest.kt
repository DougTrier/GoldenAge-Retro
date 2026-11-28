/*
 * Goldenage Private BBS
 * A Trier OS Technology
 *
 * Copyright © 2026 Doug Trier
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */

package com.goldenageretro.bbs.android.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** INV-869: a line typed into one of the BBS's fields. */
class TypedLineTest {
    private val line = TypedLine()

    @Test
    fun aLineIsTakenTrimmedAndTheFieldClears() {
        line.edit("  Racing games  ")
        assertEquals("Racing games", line.take())
        assertEquals("the field clears once taken", "", line.text)
    }

    @Test
    fun spacesAloneAreNeverTakenAndStayTyped() {
        assertNull(line.take())
        line.edit("   ")
        assertNull(line.take())
        assertEquals("nothing taken, nothing cleared", "   ", line.text)
    }

    @Test
    fun aLineIsTakenOnce() {
        line.edit("Saves")
        line.take()
        assertNull(line.take())
    }
}
