/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.launcher.apps.AppsActionsDropdown
import com.goldenageretro.launcher.apps.AppsMenuItem
import com.goldenageretro.theme.ThemeResolver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * INV-837 (the Thor, 2026-11-05: "a bunch hidden off the screen to the right that I have to scroll to"): the Apps page's
 * actions sit in one dropdown. Closed, none of them is on screen; opened, every one is, and a choice acts once and closes
 * the list. Refresh stays a button of its own (the page's warnings say "Choose Refresh").
 */
@RunWith(AndroidJUnit4::class)
class AppsMenu1148Test {
    @get:Rule val ui = createComposeRule()
    private val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
    private val labels = listOf("App actions", "App sources", "Open Android home screen", "Change default launcher")

    @Test fun theActionsOpenFromOneDropdownAndAChoiceActsOnce() {
        val picked = mutableListOf<String>()
        ui.setContent { AppsActionsDropdown(theme, labels.map { label -> AppsMenuItem(label) { picked += label } }) }
        for (label in labels) assertTrue("$label hidden while closed", ui.onAllNodes(hasText(label)).fetchSemanticsNodes().isEmpty())
        ui.onNode(hasText("Actions ▾") and hasClickAction()).performClick()
        ui.waitForIdle()
        for (label in labels) assertEquals("$label shown once opened", 1, ui.onAllNodes(hasText(label)).fetchSemanticsNodes().size)
        ui.onNode(hasText("App sources") and hasClickAction()).performClick()
        ui.waitForIdle()
        assertEquals(listOf("App sources"), picked)
        assertTrue("the list closed", ui.onAllNodes(hasText("App sources")).fetchSemanticsNodes().isEmpty())
    }
}
