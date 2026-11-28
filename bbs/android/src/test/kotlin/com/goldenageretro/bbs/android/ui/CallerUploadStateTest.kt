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

import com.goldenageretro.bbs.android.ui.CallerUploadState.Companion.CALL_CHANGED
import com.goldenageretro.bbs.android.ui.CallerUploadState.Companion.PREPARATION_BUSY
import kotlinx.coroutines.Job
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** INV-869, INV-311, INV-312: the caller's files on one call. */
class CallerUploadStateTest {
    /** A call, as the screen's `BbsDialer` is: only its identity matters here. */
    private class Call

    private val call = Call()
    private val upload = CallerUploadState(call)

    @Test
    fun anActionOnACallThatChangedIsRefusedAndChangesNothing() {
        assertFalse(upload.openArea("games", live = Call()))
        assertNull("no area opens on another call", upload.area)
        assertEquals(CALL_CHANGED, upload.refusal)
        assertFalse(upload.choose("games", live = null))
        assertNull("no file is picked for an ended call", upload.choosing)
        assertFalse(upload.admits(Call()))
        assertTrue(upload.admits(call))
    }

    @Test
    fun anAreaOpensAndClosesOnTheLiveCall() {
        assertTrue(upload.openArea("games", live = call))
        assertEquals("games", upload.area)
        upload.closeArea()
        assertNull(upload.area)
    }

    @Test
    fun sendFileIsBoundBeforeThePickerOpensAndClearsAnOlderRefusal() {
        upload.admits(null)
        assertTrue(upload.choose("games", live = call))
        assertEquals(PickedFile(call, "games"), upload.choosing)
        assertNull("an older refusal is gone", upload.refusal)
        assertFalse("no second picker while one is open", upload.canSend)
        upload.pickerClosed()
        assertNull(upload.choosing)
        assertTrue(upload.canSend)
    }

    @Test
    fun aPickedFileIsPreparedForTheCallItWasChosenOn() {
        upload.choose("games", live = call)
        val sending = upload.picked(live = call)
        assertEquals(PickedFile(call, "games"), sending)
        assertNull("the pick is spent", upload.choosing)
        assertTrue(upload.preparing)
        assertFalse(upload.canSend)
    }

    @Test
    fun aPickReturningAfterTheCallChangedOrWithNothingChosenIsRefused() {
        upload.choose("games", live = call)
        assertNull(upload.picked(live = Call()))
        assertEquals(CALL_CHANGED, upload.refusal)
        assertFalse(upload.preparing)
        assertNull("a pick nobody asked for is refused", upload.picked(live = call))
        assertEquals(CALL_CHANGED, upload.refusal)
    }

    @Test
    fun onlyOnePickedFileIsPreparedAtATime() {
        upload.choose("games", live = call)
        upload.picked(live = call)
        upload.choose("saves", live = call)
        assertNull(upload.picked(live = call))
        assertEquals(PREPARATION_BUSY, upload.refusal)
        assertTrue("the first preparation still runs", upload.preparing)
    }

    @Test
    fun aPreparationEndsWithTheBbsAnswerOrTheCallChanging() {
        upload.choose("games", live = call)
        val sending = checkNotNull(upload.picked(live = call))
        upload.prepared(sending, live = call, refused = "unknown-size")
        assertEquals("unknown-size", upload.refusal)
        upload.prepared(sending, live = call, refused = null)
        assertNull("a submission is said by the call, never here", upload.refusal)
        upload.prepared(sending, live = Call(), refused = null)
        assertEquals(CALL_CHANGED, upload.refusal)
        upload.preparationEnded()
        assertFalse(upload.preparing)
        assertTrue(upload.canSend)
    }

    @Test
    fun theScreenGoingStopsAPreparationStillRunning() {
        val running = Job()
        upload.preparingIn(running)
        upload.dispose()
        assertTrue(running.isCancelled)
        val ended = Job()
        upload.preparingIn(ended)
        upload.preparationEnded()
        upload.dispose()
        assertFalse("an ended preparation is not cancelled again", ended.isCancelled)
    }
}
