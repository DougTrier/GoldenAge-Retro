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

import androidx.compose.runtime.mutableStateOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** INV-869, INV-638, INV-324: the caller's Connect screen. */
class CallScreenStateTest {
    // The screen's saved state, as rememberSaveable hands it over; read back to see what a rebuild would keep.
    private val typed = mutableStateOf("")
    private val line = mutableStateOf("")
    private val tab = mutableStateOf(CallTab.CHAT)
    private val hotline = mutableStateOf(false)
    private val screen = CallScreenState(typed, line, tab, hotline)

    @Test
    fun anIncompleteNumberIsSaidOnDialAndGoesOnceThePersonTypes() {
        screen.editNumber("555 12")
        assertNull(screen.dialTyped())
        assertTrue(screen.incomplete)
        screen.editNumber("555 123 4567")
        assertFalse("typing again clears the note", screen.incomplete)
        assertEquals("555-123-4567", screen.dialTyped())
        assertEquals("the number is the saved state", "555 123 4567", typed.value)
    }

    @Test
    fun theHotlineOpensInPlaceOfACallAndClosesBack() {
        screen.editNumber("1")
        screen.dialTyped()
        assertFalse("no call is placed for the hotline", screen.dial(isHotline = true))
        assertTrue(screen.onHotline)
        assertTrue("the hotline is saved state", hotline.value)
        assertFalse("the screen moved on, so the note went", screen.incomplete)
        screen.hotlineEnded()
        assertFalse(screen.onHotline)
    }

    @Test
    fun anOrdinaryNumberIsPlacedAndAnAcceptedDialMovesOn() {
        screen.dialTyped()
        assertTrue(screen.dial(isHotline = false))
        assertTrue("still on this screen until the BBS answers", screen.incomplete)
        assertTrue(screen.dialed(accepted = true))
        assertFalse(screen.noIdentity)
        assertFalse("the call took the screen", screen.incomplete)
    }

    @Test
    fun aDialRefusedForWantOfAnIdentitySaysSoAndLeavesTheScreenAsItWas() {
        screen.dialTyped()
        assertFalse(screen.dialed(accepted = false))
        assertTrue(screen.noIdentity)
        assertTrue("the screen stayed, so its note stays", screen.incomplete)
        screen.dialed(accepted = true)
        assertFalse("a later dial that goes ahead clears it", screen.noIdentity)
    }

    @Test
    fun oneOfTheCallsScreensIsOpenAtATimeAndItIsSaved() {
        assertEquals(CallTab.CHAT, screen.shown)
        screen.show(CallTab.BOARDS)
        assertEquals(CallTab.BOARDS, screen.shown)
        screen.show(CallTab.FILES)
        assertEquals(CallTab.FILES, tab.value)
        screen.show(CallTab.CHAT)
        assertEquals(CallTab.CHAT, screen.shown)
    }

    @Test
    fun theChatLineIsSentTrimmedOnceAndSpacesAloneAreNot() {
        screen.editLine("   ")
        assertNull(screen.takeLine())
        assertEquals("   ", screen.chatLine)
        screen.editLine("  hello sysop ")
        assertEquals("hello sysop", screen.takeLine())
        assertEquals("the saved line clears once sent", "", line.value)
        assertNull(screen.takeLine())
    }
}
