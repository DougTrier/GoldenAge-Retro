/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.runtime.mutableStateOf
import com.goldenageretro.persistence.LibraryGamePreview
import com.goldenageretro.persistence.LibraryTitleSource
import java.util.UUID
import kotlinx.coroutines.Job
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** INV-869, baseline 260, INV-659: the Library's one Play with sheet, its reopen note and the cores hand-over. */
class LibraryPlayWithSlotTest {
    private val reopen = mutableStateOf<String?>(null)
    private val slot = LibraryPlayWithSlot<String>(reopen)
    private val game = LibraryGamePreview(UUID(0x3000L, 1), "gbc", "Game 1", LibraryTitleSource.entries.first(),
        unavailable = false, favorite = false, hidden = false, favoriteRevision = 1, hiddenRevision = 1,
        identityLinkRevision = 1, editable = true)
    private val authority = PlayWithAuthority(Any(), "", false, LocalSearchScope.GAMES, null, 0, null, 0L)

    private fun sheet(origin: PlayWithOrigin = PlayWithOrigin.DETAILS) =
        LibraryPlayWithSheet(game, "gbc", authority, origin).also { it.job = Job() }

    @Test
    fun oneSheetAtATimeAndNothingWhileHandingOver() {
        assertTrue(slot.canOpen(selecting = false, started = true))
        assertFalse("nothing opens on a stopped page", slot.canOpen(selecting = false, started = false))
        assertFalse("nothing opens while selecting", slot.canOpen(selecting = true, started = true))
        val first = sheet()
        slot.open(first)
        assertFalse("a second sheet never opens over the first", slot.canOpen(selecting = false, started = true))
        slot.handToCoreAccess(first, "cores")
        assertNull(slot.sheet)
        assertFalse("the hand-over owns the page", slot.canOpen(selecting = false, started = true))
    }

    @Test
    fun onlyASheetFromTheDetailsIsReopened() {
        val fromDetails = sheet(PlayWithOrigin.DETAILS)
        slot.open(fromDetails)
        assertEquals(game.gameId.toString(), reopen.value)
        assertFalse("not while the sheet is still open", slot.reopensFor(game.gameId.toString()))
        slot.stop(keepCoreAccess = false, rebuilding = true) { true }
        assertTrue("a view rebuilt by Android opens it again", slot.reopensFor(game.gameId.toString()))
        slot.open(sheet(PlayWithOrigin.OPTIONS))
        assertNull("a sheet from the options dialog is not reopened", reopen.value)
    }

    @Test
    fun aStopRetiresTheSheetAndForgetsItUnlessRebuilding() {
        val open = sheet()
        slot.open(open)
        slot.stop(keepCoreAccess = false, rebuilding = false) { true }
        assertNull(slot.sheet)
        assertTrue(open.retired)
        assertTrue("its unsent work is cancelled", open.job!!.isCancelled)
        assertFalse(slot.owns(open))
        assertNull("an ordinary stop forgets the reopen note", reopen.value)
    }

    @Test
    fun anAcceptedLaunchKeepsFinishingThroughAStopOrClose() {
        val stopped = sheet()
        slot.open(stopped)
        slot.stop(keepCoreAccess = false, rebuilding = false) { false }
        assertTrue(stopped.retired)
        assertFalse("an accepted handoff keeps finishing", stopped.job!!.isCancelled)
        val closed = sheet()
        slot.open(closed)
        assertTrue(slot.close(closed) { false })
        assertFalse(closed.job!!.isCancelled)
    }

    @Test
    fun theDispatchCheckIsAskedOnlyWithASheetOpen() {
        var asked = 0
        slot.stop(keepCoreAccess = false, rebuilding = false) { asked++; true }
        assertEquals("no sheet, no question", 0, asked)
        val open = sheet()
        assertFalse("closing a sheet that is not open asks nothing", slot.close(open) { asked++; true })
        assertEquals(0, asked)
        slot.open(open)
        slot.stop(keepCoreAccess = false, rebuilding = false) { asked++; true }
        assertEquals(1, asked)
    }

    @Test
    fun onlyTheOpenSheetCloses() {
        val older = sheet()
        slot.open(older)
        slot.stop(keepCoreAccess = false, rebuilding = false) { true }
        val newer = sheet()
        slot.open(newer)
        assertFalse("an older sheet's close changes nothing", slot.close(older) { true })
        assertSame(newer, slot.sheet)
        assertTrue(slot.close(newer) { true })
        assertNull(slot.sheet)
        assertNull(reopen.value)
    }

    @Test
    fun theHandOverSurvivesOnlyAStopThatKeepsIt() {
        val open = sheet()
        slot.open(open)
        slot.handToCoreAccess(open, "cores")
        assertTrue(open.retired)
        assertTrue(open.job!!.isCancelled)
        slot.stop(keepCoreAccess = true, rebuilding = false) { true }
        assertEquals("a page stop keeps the picker's request", "cores", slot.coreAccess)
        slot.stop(keepCoreAccess = false, rebuilding = false) { true }
        assertNull(slot.coreAccess)
    }

    @Test
    fun onlyTheCurrentHandOverEnds() {
        slot.handToCoreAccess(sheet(), "first")
        slot.handToCoreAccess(sheet(), "second")
        assertFalse("an older request's result changes nothing", slot.endCoreAccess("first"))
        assertEquals("second", slot.coreAccess)
        assertTrue(slot.endCoreAccess("second"))
        assertNull(slot.coreAccess)
    }
}
