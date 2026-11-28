/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.os.Build
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.persistence.GameLaunches
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Current cold process must visibly start at All, without clearing any durable user state. */
@RunWith(AndroidJUnit4::class)
class TemporaryFilterCurrentColdAllTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val chrome = LibraryChromeHarness(ui)

    @Test fun aFreshProcessVisiblyStartsAtAllPlatformsWithNoWordsOrDispatch() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        assertEquals("Root disposable cold-start authority", "closure429-api37",
            InstrumentationRegistry.getArguments().getString("cold_process"))
        assertEquals("owned emulator only", "ranchu", Build.HARDWARE)
        assertEquals("reviewed API", 37, Build.VERSION.SDK_INT)
        val field = hasContentDescription(LibraryChromeHarness.FIELD)
        chrome.await("current Library field") {
            ui.onAllNodes(field, useUnmergedTree = true).fetchSemanticsNodes().size == 1
        }
        val context = instrumentation.targetContext
        val launches = runBlocking { GameLaunches.open(context) }
        val before = runBlocking { launches.latest() }
        assertEquals("no saved search words", "", ui.onNode(field, useUnmergedTree = true).fetchSemanticsNode()
            .config.getOrNull(SemanticsProperties.EditableText)?.text)
        assertEquals("no Clear on the empty field", 0,
            ui.onAllNodes(hasText("Clear") and hasClickAction()).fetchSemanticsNodes().size)
        val name = context.getString(R.string.browser_all_platforms)
        if (chrome.dropdowns() == 1) {
            val dropdown = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.DropdownList)
            assertEquals("the actual compact selector names All platforms", 1,
                ui.onAllNodes(dropdown and hasText("▾  " + name)).fetchSemanticsNodes().size)
        } else {
            val all = hasText(name) and hasClickAction()
            val holder = SemanticsMatcher.keyIsDefined(SemanticsActions.ScrollToIndex) and hasAnyDescendant(all)
            assertEquals("one current platform list", 1, ui.onAllNodes(holder).fetchSemanticsNodes().size)
            val list = chrome.byId(ui.onNode(holder).fetchSemanticsNode().id)
            val row = all and hasAnyAncestor(list)
            val rowId = ui.onNode(row).fetchSemanticsNode().id
            val label = ui.onNode(hasText(name) and hasAnyAncestor(chrome.byId(rowId)), useUnmergedTree = true).fetchSemanticsNode()
            val layouts = mutableListOf<TextLayoutResult>()
            ui.runOnIdle { assertTrue("actual All text layout", label.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(layouts) == true) }
            assertEquals("one All label layout", 1, layouts.size)
            assertEquals("All is actually selected", 600, checkNotNull(layouts.single().layoutInput.style.fontWeight).weight)
        }
        assertEquals("no automatic dispatch", before, runBlocking { launches.latest() })
        val dir = File(context.cacheDir, "closure429-cold");assertTrue(dir.mkdirs() || dir.isDirectory)
        val image = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
        try { File(dir, "cold.png").outputStream().use {
            assertTrue(image.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
        } } finally { image.recycle() }
    }
}
