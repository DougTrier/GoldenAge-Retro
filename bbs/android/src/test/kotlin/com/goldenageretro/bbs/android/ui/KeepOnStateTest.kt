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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** INV-869, INV-45: Keep my BBS on (baseline 653). */
class KeepOnStateTest {
    private val keepOn = KeepOnState()

    @Test
    fun nothingIsShownUntilTheChoiceHasBeenRead() {
        assertNull(keepOn.kept)
        assertFalse(keepOn.warnsNoNotices)
        keepOn.loaded(keptOn = false, allowed = true)
        assertEquals(false, keepOn.kept)
    }

    @Test
    fun aChoiceShowsOnlyOnceItIsKept() {
        keepOn.loaded(keptOn = false, allowed = true)
        keepOn.chose(on = true, saved = false)
        assertEquals("not kept, so not shown", false, keepOn.kept)
        keepOn.chose(on = true, saved = true)
        assertEquals(true, keepOn.kept)
    }

    @Test
    fun turningItOnAsksForNoticesOnlyWhenTheyAreOffAndAndroidCanAsk() {
        assertTrue(keepOn.asksForNotices(on = true, allowed = false, canAsk = true))
        assertFalse("already allowed", keepOn.asksForNotices(on = true, allowed = true, canAsk = true))
        assertFalse("before Android 13 nothing is asked",
            keepOn.asksForNotices(on = true, allowed = false, canAsk = false))
        assertFalse("turning it off never asks", keepOn.asksForNotices(on = false, allowed = false, canAsk = true))
    }

    @Test
    fun theWarningShowsOnlyWhileKeptOnWithNoticesOff() {
        keepOn.loaded(keptOn = true, allowed = false)
        assertTrue(keepOn.warnsNoNotices)
        keepOn.noticesChecked(allowed = true)
        assertFalse("allowed after asking", keepOn.warnsNoNotices)
        keepOn.noticesChecked(allowed = false)
        keepOn.chose(on = false, saved = true)
        assertFalse("off, nothing to warn of", keepOn.warnsNoNotices)
    }
}
