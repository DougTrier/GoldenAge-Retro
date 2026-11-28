/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.view.KeyEvent
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Baseline302: the shipped MainActivity tree, store and theme. Each scenario starts a new
 * activity without saved state; no replacement composition or guessed saved bundle is used.
 * Search text is a presentation filter only. These cases never scan, modify games or launch
 * an emulator. Controller activation below uses a real Android centre key after an explicit
 * focus request; it proves activation, not navigation traversal or physical-controller proof.
 */
@RunWith(AndroidJUnit4::class)
class LibraryFilterLifecycleTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val chrome = LibraryChromeHarness(ui)
    private val field = hasContentDescription(LibraryChromeHarness.FIELD)
    private val showAll = hasContentDescription("Show all games")
    private val words = "zzclosure302missing"

    @After fun restoreInputMode() {
        ui.activityRule.scenario.onActivity { it.window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
        chrome.restoreTouchMode()
    }

    private fun ready() {
        // Keep only this test activity awake; no persistent device setting or personal data changes.
        ui.activityRule.scenario.onActivity { it.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
        chrome.await("actual MainActivity Library field", millis = 90_000) {
            try {
                ui.onAllNodes(field, useUnmergedTree = true).fetchSemanticsNodes().size == 1
            } catch (error: IllegalStateException) {
                // Android can resume the activity before Compose registers its first
                // semantics owner. Only that transient prerequisite is retried.
                if (error.message?.startsWith("No compose hierarchies found in the app") == true) false
                else throw error
            }
        }
    }

    private fun text(): String = ui.onNode(field, useUnmergedTree = true).fetchSemanticsNode()
        .config.getOrNull(SemanticsProperties.EditableText)?.text.orEmpty()

    private fun filtered() {
        ready()
        assertEquals("cold activity starts with no typed presentation filter", "", text())
        chrome.typeWords(words)
        chrome.await("active search filter offers Show all") {
            ui.onAllNodes(showAll).fetchSemanticsNodes().size == 1
        }
        assertEquals(words, text())
    }

    private fun assertKept() {
        ready()
        assertEquals("same filter remains, not a later broad browse", words, text())
        assertEquals("one reachable Show all remains", 1, ui.onAllNodes(showAll).fetchSemanticsNodes().size)
    }

    @Test fun coldActivityHasNoPresentationFilter() {
        ready()
        assertEquals("", text())
        assertEquals(0, ui.onAllNodes(showAll).fetchSemanticsNodes().size)
    }

    @Test fun activityRecreationRetainsTypedFilterAndChip() {
        filtered()
        ui.activityRule.scenario.recreate()
        assertKept()
    }

    @Test fun stoppedActivityResumesWithSameFilter() {
        filtered()
        ui.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        ui.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        assertKept()
    }

    @Test fun leavingLibraryForSettingsAndReturningRetainsFilter() {
        filtered()
        chrome.key(KeyEvent.KEYCODE_BACK)
        ui.onNode(hasText("Settings") and SemanticsMatcher.expectValue(
            SemanticsProperties.Role, androidx.compose.ui.semantics.Role.Tab)).performClick()
        ui.waitForIdle()
        assertEquals("Library composition left the page", 0,
            ui.onAllNodes(field, useUnmergedTree = true).fetchSemanticsNodes().size)
        ui.onNode(hasText("Library") and SemanticsMatcher.expectValue(
            SemanticsProperties.Role, androidx.compose.ui.semantics.Role.Tab)).performClick()
        assertKept()
    }

    @Test fun showAllClearsSearchAndRemovesActiveChip() {
        filtered()
        chrome.key(KeyEvent.KEYCODE_BACK)
        ui.onNode(showAll).performClick()
        chrome.await("Show all clears typed filter") { text().isEmpty() }
        assertEquals(0, ui.onAllNodes(showAll).fetchSemanticsNodes().size)
    }

    @Test fun focusedShowAllAcceptsRealControllerCentre() {
        filtered()
        chrome.key(KeyEvent.KEYCODE_BACK)
        chrome.keyboardMode()
        ui.onNode(showAll).performSemanticsAction(SemanticsActions.RequestFocus) { request ->
            assertTrue("Show all grants focus", request())
        }
        ui.waitForIdle()
        assertTrue(ui.onNode(showAll).fetchSemanticsNode().config.getOrNull(SemanticsProperties.Focused) == true)
        chrome.key(KeyEvent.KEYCODE_DPAD_CENTER)
        chrome.await("real controller activation clears the filter") { text().isEmpty() }
        assertFalse("filter action retires", ui.onAllNodes(showAll).fetchSemanticsNodes().isNotEmpty())
    }
}
