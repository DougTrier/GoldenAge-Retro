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

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** INV-869, INV-879: one BBS action that works for a moment and shows itself busy meanwhile. */
class BusyActionTest {
    private val action = BusyAction()

    @Test
    fun aSecondPressBeforeTheFirstHasEndedIsRefused() {
        assertTrue(action.start())
        assertTrue(action.busy)
        assertFalse("a second press, before the first has ended", action.start())
        action.end()
        assertFalse(action.busy)
        assertTrue("once ended, a press runs again", action.start())
    }

    @Test
    fun aFailureIsKeptUntilTheNextRun() {
        action.start()
        action.fail()
        action.end()
        assertTrue(action.failed)
        action.start()
        assertFalse("a new run clears the older failure", action.failed)
    }

    @Test
    fun aRefusedPressKeepsTheRunningFailureLine() {
        action.start()
        action.fail()
        assertFalse(action.start())
        assertTrue("a refused press changes nothing", action.failed)
    }
}
