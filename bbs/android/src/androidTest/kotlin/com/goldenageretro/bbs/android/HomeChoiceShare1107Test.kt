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

package com.goldenageretro.bbs.android

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.bbs.android.ui.twoLineShare
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The BBS Home choices share one row by what each label needs on two lines (INV-759). Found on the Thor, 2026-11-03:
 * with equal shares "Connect to a friend" was squeezed onto three lines (Doug: "has very little space"). The row itself
 * is seen on the Thor; a disposable emulator's screen is too narrow for the one-row layout.
 */
@RunWith(AndroidJUnit4::class)
class HomeChoiceShare1107Test {
    @Test fun theLongestLabelGetsTheLargestShare() {
        val labels = listOf("BBS chat", "Voice mail", "Message boards", "Shared files", "Connect to a friend",
            "Trusted devices", "Manage my BBS")
        assertEquals("Connect to a friend", labels.maxBy(::twoLineShare))
        assertTrue(twoLineShare("Connect to a friend") > twoLineShare("BBS chat"))
    }

    @Test fun aShareCoversTheLongerOfTwoLines() {
        // "Connect to" / "a friend": 10 characters, plus the padding margin.
        assertEquals(12f, twoLineShare("Connect to a friend"))
        // One word cannot be split: its whole length.
        assertEquals(10f, twoLineShare("Settings"))
    }
}
