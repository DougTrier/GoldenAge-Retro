/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LibraryEmptyLettersTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    @Test fun lettersBeforeChoosingAFolderKeepSetupReachableAndReturnToSearch() {
        val letters = hasContentDescription(ui.activity.getString(R.string.browser_letters_name)) and hasClickAction()
        val back = hasContentDescription(ui.activity.getString(R.string.browser_back_to_search)) and hasClickAction()
        val setup = ui.activity.getString(R.string.quick_scan_title)
        ui.waitUntil(15_000) { ui.onAllNodes(letters).fetchSemanticsNodes().isNotEmpty() }
        // Never clear an existing library to manufacture a first-run condition.
        assumeTrue("Requires first setup", ui.onAllNodesWithText(setup).fetchSemanticsNodes().isNotEmpty())
        repeat(2) {
            ui.onNode(letters).performClick()
            ui.onNode(back).assertIsDisplayed()
            ui.onNodeWithText(ui.activity.getString(R.string.browser_add_folders)).assertIsDisplayed()
            ui.onNodeWithText("Z").performScrollTo().assertIsDisplayed().assertWidthIsAtLeast(48.dp)
            ui.onNode(back).performClick()
            ui.onNodeWithText(setup).assertIsDisplayed()
        }
        val field = ui.onNode(hasSetTextAction())
        field.performClick().performTextInput("m")
        field.assertIsFocused().performTextInput("ario")
        field.assertIsFocused().assertTextContains("mario")
        field.performTextClearance()
        field.assertIsFocused()
    }
}
