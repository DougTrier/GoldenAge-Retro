/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.appearance.Appearance
import com.goldenageretro.theme.LibraryView
import org.junit.Assert.assertTrue

/** Ordinary details/edit and platform-view controls only; Play, provider and device-setting routes are excluded. */
internal class LibraryVisualRoutes(
    private val ui: AndroidComposeTestRule<ActivityScenarioRule<MainActivity>, MainActivity>,
) {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val button = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)
    private val otherOverrides = Appearance.shown.value.overrides.filterKeys { it != "view.default" }

    fun card(fixture: LibraryVisualFixture): SemanticsNodeInteraction {
        val matcher = button and hasClickAction() and SemanticsMatcher("owned source's Open card") { node ->
            node.config.getOrElse(SemanticsProperties.ContentDescription) { emptyList() }
                .any { it.startsWith("Open ") && it.contains(fixture.stem) }
        }
        val grid = ui.onNodeWithTag(BROWSER_GRID)
        reveal(grid)
        val index = LibraryVisualFixture.all.indexOf(fixture)
        assertTrue("exact admitted three-source index", index in 0..2)
        android.util.Log.i("LVIS1180", "${fixture.source}: index begin")
        grid.performScrollToIndex(index)
        ui.waitForIdle()
        android.util.Log.i("LVIS1180", "${fixture.source}: index complete")
        val target = ui.onNode(matcher, useUnmergedTree = true)
        LibraryVisualFixture.wholeNode(target.fetchSemanticsNode())
        android.util.Log.i("LVIS1180", "${fixture.source}: whole complete")
        return target.assertIsDisplayed()
    }

    fun click(id: Int) {
        val base = hasText(context.getString(id)) and button and hasClickAction()
        // Both open dialogs say Close; only the editor's ancestor contains its Title field.
        val editor = hasAnyAncestor(hasAnyDescendant(hasContentDescription(context.getString(R.string.edit1073_title))))
        val matcher = if (id == R.string.edit1073_close) base and editor else base
        ui.waitUntil(10_000L) { ui.onAllNodes(matcher).fetchSemanticsNodes().size == 1 }
        reveal(ui.onNode(matcher)).assertIsDisplayed().assertIsEnabled().performClick()
        ui.waitForIdle()
    }

    fun titleField(): SemanticsNodeInteraction =
        reveal(ui.onNode(hasContentDescription(context.getString(R.string.edit1073_title))))
            .assertIsDisplayed().assertIsEnabled()

    fun chooseView(view: LibraryView) {
        val platformRow = hasText("All platforms") and button and hasClickAction()
        if (ui.onAllNodes(platformRow).fetchSemanticsNodes().isEmpty()) {
            val dropdown = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.DropdownList) and
                hasText("▾  All platforms") and hasClickAction()
            reveal(ui.onNode(dropdown)).assertIsDisplayed().assertIsEnabled().performClick()
            ui.waitUntil(10_000L) { ui.onAllNodes(platformRow).fetchSemanticsNodes().size == 1 }
        }
        val row = ui.onNode(platformRow)
        reveal(row).performSemanticsAction(SemanticsActions.OnLongClick) { assertTrue(it()) }
        val id = when (view) {
            LibraryView.LIST -> R.string.views1075_list
            LibraryView.GRID -> R.string.views1075_grid
            LibraryView.CAROUSEL -> R.string.views1075_carousel
        }
        val label = context.getString(id)
        val choice = button and hasClickAction() and (hasText(label) or hasText("✓ $label"))
        ui.waitUntil(10_000L) { ui.onAllNodes(choice).fetchSemanticsNodes().size == 1 }
        reveal(ui.onNode(choice)).assertIsDisplayed().assertIsEnabled().performClick()
        ui.waitUntil(10_000L) { Appearance.shown.value.overrides["view.default"] == view.key }
        org.junit.Assert.assertEquals("view changes preserve every other override", otherOverrides,
            Appearance.shown.value.overrides.filterKeys { it != "view.default" })
        ui.waitForIdle()
    }

    /** Same qualified outer-to-inner reveal as the preparation fixture, followed by the actual target's scroll. */
    private fun reveal(target: SemanticsNodeInteraction): SemanticsNodeInteraction {
        val ancestors = generateSequence(target.fetchSemanticsNode().parent) { it.parent }
            .filter { it.config.contains(SemanticsActions.ScrollBy) }.toList()
        assertTrue("bounded visual scrolling", ancestors.size <= 8)
        for (ancestor in ancestors.dropLast(1).asReversed()) {
            ui.onNode(SemanticsMatcher("visual scrolling viewport") { it.id == ancestor.id },
                useUnmergedTree = true).performScrollTo()
            ui.waitForIdle()
        }
        if (ancestors.isNotEmpty()) target.performScrollTo()
        ui.waitForIdle()
        LibraryVisualFixture.wholeNode(target.fetchSemanticsNode())
        return target
    }
}
