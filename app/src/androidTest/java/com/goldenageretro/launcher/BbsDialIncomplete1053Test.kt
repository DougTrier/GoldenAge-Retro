/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.ui.test.filter
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.bbs.android.R as BbsR
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Baseline 1053 (INV-638), found by the surface run on 2026-10-28: Dial with an empty or short number did nothing at
 * all. Now it says what a BBS number is, and the note goes as soon as the person types again. Forced red: before the
 * fix the note never appears.
 */
@RunWith(AndroidJUnit4::class)
class BbsDialIncomplete1053Test {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val note get() = context.getString(BbsR.string.bbs_dial_incomplete)

    private fun press(text: String) {
        val node = ui.onAllNodesWithText(text).filter(hasClickAction()).onFirst()
        runCatching { node.performScrollTo() }
        node.performClick()
        ui.waitForIdle()
    }

    private fun shown(text: String) = ui.onAllNodesWithText(text).fetchSemanticsNodes().size

    @Test fun anEmptyOrShortNumberIsAnsweredAndTheNoteGoesOnTyping() {
        val tab = context.getString(R.string.bbs_tab)
        ui.waitUntil(30_000) { ui.onAllNodesWithText(tab).filter(hasClickAction()).fetchSemanticsNodes().isNotEmpty() }
        press(tab)
        ui.waitUntil(10_000) { shown(context.getString(BbsR.string.bbs_connect)) > 0 }
        press(context.getString(BbsR.string.bbs_connect))
        val dial = context.getString(BbsR.string.bbs_dial)
        ui.waitUntil(10_000) { shown(dial) > 0 }
        assertEquals("no note before Dial", 0, shown(note))
        press(dial)
        ui.waitUntil(5_000) { shown(note) == 1 }
        val field = ui.onAllNodes(hasSetTextAction() and hasContentDescription(context.getString(BbsR.string.bbs_dial_label))).onFirst()
        field.performTextReplacement("12345")
        ui.waitUntil(5_000) { shown(note) == 0 }
        press(dial)
        ui.waitUntil(5_000) { shown(note) == 1 }
    }
}
