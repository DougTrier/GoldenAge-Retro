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

import com.goldenageretro.bbs.android.AndroidBbs.Reason
import com.goldenageretro.bbs.android.AndroidBbs.ShareResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** INV-869, INV-304, INV-315: the SYSOP's shared files screen. */
class SharedFilesStateTest {
    private val files = SharedFilesState()

    @Test
    fun picksAreSharedInTheAreaChosenBeforeThePickerOpened() {
        files.addTo("roms")
        assertEquals("roms", files.picked(count = 3))
        assertEquals(ShareStatus.Adding(3), files.status)
        assertNull("the choice is spent", files.addingTo)
    }

    @Test
    fun aPickerClosedWithNothingOrNotOpenedHereSharesNothing() {
        files.addTo("roms")
        assertNull(files.picked(count = 0))
        assertNull("the choice is spent even so", files.addingTo)
        assertNull("nothing is said", files.status)
        assertNull("a result nobody asked for is ignored", files.picked(count = 2))
        assertNull(files.status)
    }

    @Test
    fun theResultCountsWhatWasSharedAndSaysEachRefusalWithItsReason() {
        val full = ShareResult.NotShared("big.iso", Reason.FULL)
        val bad = ShareResult.NotShared("con.txt", Reason.BAD_NAME)
        files.shared(listOf(ShareResult.Shared("a.zip"), full, ShareResult.Shared("b.zip"), bad))
        assertEquals(ShareStatus.Added(2, listOf(full, bad)), files.status)
    }

    @Test
    fun uploadsWithoutAFolderSaySo() {
        files.needsFolder()
        assertEquals(ShareStatus.NeedsFolder, files.status)
    }
}
