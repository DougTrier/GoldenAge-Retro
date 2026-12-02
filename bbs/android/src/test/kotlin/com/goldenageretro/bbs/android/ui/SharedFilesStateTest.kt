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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** INV-869, INV-304, INV-315: the SYSOP's shared files screen. */
class SharedFilesStateTest {
    private val files = SharedFilesState()

    @Test fun backLeavesAnEditorBeforeLeavingTheSharedAreaList() {
        files.create()
        files.name.edit("Draft")
        assertTrue(files.back())
        assertEquals(SharedFilesPanel.LIST, files.panel)
        assertEquals("", files.name.text)
        assertFalse(files.back())
        files.open("homebrew")
        files.rename("Homebrew")
        assertEquals("Homebrew", files.name.text)
        assertTrue(files.back())
        assertEquals("homebrew", files.area)
        assertEquals(SharedFilesPanel.AREA, files.panel)
        assertTrue(files.back())
        assertEquals(SharedFilesPanel.LIST, files.panel)
    }

    @Test fun removingTheViewedAreaDoesNotRetargetAnAlreadyOpenPicker() {
        files.open("old")
        files.addTo("old")
        files.reconcile(setOf("new"))
        assertNull(files.area)
        assertEquals(SharedFilesPanel.LIST, files.panel)
        files.open("new")
        assertEquals("old", files.picked(1))
        assertEquals("new", files.area)
    }

    @Test fun aLateWriteDoesNotReplaceANewerTaskEvenIfItHasTheSamePanel() {
        files.create()
        val done = files.ifStillHere(files::created)
        files.back()
        files.create()
        files.name.edit("New draft")
        done()
        assertEquals(SharedFilesPanel.CREATE, files.panel)
        assertEquals("New draft", files.name.text)
        files.open("second")
        files.rename("Second")
        val renamed = files.ifStillHere(files::renamed)
        files.back(); files.back(); files.open("third")
        renamed()
        assertEquals("third", files.area)
    }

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
