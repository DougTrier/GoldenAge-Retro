/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.apps

import androidx.compose.runtime.mutableStateOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** INV-869, baseline 258, INV-659: who owns input on the Apps page. */
class AppsPageInputTest {
    private val reopen = mutableStateOf<String?>(null)
    private val input = AppsPageInput(reopen)
    private val tile = FocusReturn.Tile("app/0")

    @Test
    fun aRequestActsOnlyUnderTheListAndEpochItWasRenderedWith() {
        val rendered = input.occurrence
        val epoch = input.pressEpoch
        assertTrue(input.admits(rendered, epoch))
        assertFalse("an older epoch never acts", input.admits(rendered, epoch - 1))
        val replaced = input.listReplaced()
        assertNotSame(rendered, replaced)
        assertFalse("a request rendered for the older list never acts", input.admits(rendered, epoch))
        assertFalse("the new list's occurrence needs the new epoch", input.admits(replaced, epoch))
        assertTrue(input.admits(replaced, input.pressEpoch))
    }

    @Test
    fun aDialogOwnsInputAndEndsChoosing() {
        input.choosing = true
        val rendered = input.occurrence
        val epoch = input.pressEpoch
        val sources = AppsModal.Sources(ObtainiumModal())
        input.take(sources, FocusReturn.Tile("app/0"))
        assertSame(sources, input.modal)
        assertFalse("choosing ends when a dialog opens", input.choosing)
        assertFalse("a press armed before the dialog never acts", input.admits(rendered, epoch))
        assertFalse("nothing acts underneath a dialog", input.admits(rendered, input.pressEpoch))
    }

    @Test
    fun closingReturnsFocusUnderTheCurrentList() {
        val home = AppsModal.Home(HomeModal())
        input.take(home, tile)
        assertTrue(input.close(home, rebuilding = false))
        assertNull(input.modal)
        val token = checkNotNull(input.returnTo)
        assertSame(tile, token.target)
        assertSame(input.occurrence, token.occurrence)
        assertTrue(input.returnLive(token))
        input.listReplaced()
        assertFalse("a list replacement cancels the return", input.returnLive(token))
        assertNull(input.returnTo)
    }

    @Test
    fun onlyTheOpenDialogCloses() {
        val older = AppsModal.Home(HomeModal())
        input.take(older, tile)
        input.close(older, rebuilding = false)
        val newer = AppsModal.Sources(ObtainiumModal())
        input.take(newer, tile)
        assertFalse("an older dialog's close changes nothing", input.close(older, rebuilding = false))
        assertSame(newer, input.modal)
    }

    @Test
    fun theReopenNoteSurvivesOnlyARebuild() {
        val sources = AppsModal.Sources(ObtainiumModal())
        input.take(sources, tile)
        input.remember(AppsReopen.Sources)
        input.close(sources, rebuilding = true)
        assertEquals(AppsReopen.Sources, input.reopenWanted)
        val home = AppsModal.Home(HomeModal())
        input.take(home, tile)
        input.remember(AppsReopen.Home)
        input.close(home, rebuilding = false)
        assertNull("an ordinary close forgets which dialog was open", input.reopenWanted)
    }

    @Test
    fun theReopenNoteNamesItsDialog() {
        input.remember(AppsReopen.Actions("com.example/.Main"))
        assertEquals("actions:com.example/.Main", reopen.value)
        assertEquals(AppsReopen.Actions("com.example/.Main"), input.reopenWanted)
        reopen.value = "home"
        assertEquals(AppsReopen.Home, input.reopenWanted)
        reopen.value = "something else"
        assertNull("an unknown note opens nothing", input.reopenWanted)
        input.forgetReopen()
        assertNull(reopen.value)
    }

    @Test
    fun aStopEndsPressesAndReturnsButKeepsTheDialog() {
        val home = AppsModal.Home(HomeModal())
        input.take(home, tile)
        val epoch = input.pressEpoch
        input.stop()
        assertSame("the dialog stays open, its unsent work stopped", home, input.modal)
        assertEquals(epoch + 1, input.pressEpoch)
    }

    @Test
    fun newInputOrANewerReturnWinsOverAnOlderReturn() {
        val home = AppsModal.Home(HomeModal())
        input.take(home, tile)
        input.close(home, rebuilding = false)
        val first = checkNotNull(input.returnTo)
        input.inputArrived()
        assertNull("a touch or key cancels the return", input.returnTo)
        val sources = AppsModal.Sources(ObtainiumModal())
        input.take(sources, tile)
        input.close(sources, rebuilding = false)
        val second = checkNotNull(input.returnTo)
        input.returned(first)
        assertSame("an older return's end leaves the newer one", second, input.returnTo)
        input.returned(second)
        assertNull(input.returnTo)
    }
}
