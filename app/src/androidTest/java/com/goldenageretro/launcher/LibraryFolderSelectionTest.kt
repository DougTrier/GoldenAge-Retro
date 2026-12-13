/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LibraryFolderSelectionTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    @Test fun libraryOffersAnExplicitFolderChoiceWithoutLaunchingItAutomatically() {
        // The heading is fixed on wide screens. On every layout both the heading and
        // the first local folder action must be visible without an introductory scroll.
        openGameFolders(ui)
        ui.waitUntil(5_000) { ui.onAllNodesWithText("Add your games folder").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("Add your games folder").assertIsDisplayed()
        ui.onNodeWithText("Add folder").assertIsDisplayed().assertHasClickAction()
        ui.onNodeWithText("Scan games").assertDoesNotExist()
    }
}
