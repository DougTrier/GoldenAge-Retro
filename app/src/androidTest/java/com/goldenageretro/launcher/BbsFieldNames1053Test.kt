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
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.bbs.android.R as BbsR
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Baseline 1053 (INV-637), found by the surface run on 2026-10-28: the BBS's text fields had no name, so a screen
 * reader said only "edit box". On the real BBS page every field now says what it is for. Forced red: without the
 * field's name, no text field carries "Dial a BBS number", "BBS name" or "Welcome message".
 */
@RunWith(AndroidJUnit4::class)
class BbsFieldNames1053Test {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    private fun press(text: String) {
        val node = ui.onAllNodesWithText(text).filter(hasClickAction()).onFirst()
        runCatching { node.performScrollTo() }
        node.performClick()
        ui.waitForIdle()
    }

    private fun fieldsNamed(name: String): Int =
        ui.onAllNodes(hasSetTextAction() and hasContentDescription(name)).fetchSemanticsNodes().size

    private fun open(page: String) {
        val tab = context.getString(R.string.bbs_tab)
        ui.waitUntil(30_000) { ui.onAllNodesWithText(tab).filter(hasClickAction()).fetchSemanticsNodes().isNotEmpty() }
        press(tab)
        ui.waitUntil(10_000) { ui.onAllNodesWithText(context.getString(BbsR.string.bbs_manage)).fetchSemanticsNodes().isNotEmpty() }
        press(page)
    }

    @Test fun theDialFieldSaysWhatItIsFor() {
        open(context.getString(BbsR.string.bbs_connect))
        val name = context.getString(BbsR.string.bbs_dial_label)
        ui.waitUntil(10_000) { fieldsNamed(name) > 0 }
        assertEquals(1, fieldsNamed(name))
    }

    @Test fun theManageFieldsSayWhatTheyAreFor() {
        open(context.getString(BbsR.string.bbs_manage))
        ui.onAllNodesWithText(context.getString(BbsR.string.bbs_settings_identity)).onFirst().performClick()
        val bbsName = context.getString(BbsR.string.bbs_name_label)
        ui.waitUntil(10_000) { fieldsNamed(bbsName) > 0 }
        assertEquals(1, fieldsNamed(bbsName))
        assertEquals(1, fieldsNamed(context.getString(BbsR.string.bbs_welcome_label)))
    }
}
