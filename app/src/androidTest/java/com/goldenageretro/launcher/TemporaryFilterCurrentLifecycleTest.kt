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
import android.view.WindowManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Closure425 qualifies the owner397 interface on the shipped MainActivity. Original302
 * chip tests remain historical and unchanged. These cases do not scan, write game state,
 * replace content, launch an emulator or change device settings. The controller case proves
 * focused activation through Android input, not traversal or a person's physical controller.
 */
@RunWith(AndroidJUnit4::class)
class TemporaryFilterCurrentLifecycleTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val chrome = LibraryChromeHarness(ui)
    private val field = hasContentDescription(LibraryChromeHarness.FIELD)
    private val clear = hasText("Clear") and hasClickAction()
    private val words = "zzclosure425missing"

    @After fun releaseActivityInput() {
        ui.activityRule.scenario.onActivity {
            it.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        chrome.restoreTouchMode()
    }

    private fun composed(read: () -> Boolean): Boolean = try { read() }
    catch (missing: IllegalStateException) {
        if (missing.message?.startsWith("No compose hierarchies found in the app") == true) false
        else throw missing
    }

    private fun ready() {
        ui.activityRule.scenario.onActivity {
            it.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        chrome.await("the actual Library field", millis = 90_000) {
            composed { ui.onAllNodes(field, useUnmergedTree = true).fetchSemanticsNodes().size == 1 }
        }
    }

    private fun text(): String = ui.onNode(field, useUnmergedTree = true).fetchSemanticsNode()
        .config.getOrNull(SemanticsProperties.EditableText)?.text.orEmpty()

    private fun filtered() {
        ready()
        assertEquals("a new activity has no saved search session", "", text())
        chrome.typeWords(words)
        chrome.await("current words and their Clear action are visible") {
            text() == words && ui.onAllNodes(clear).fetchSemanticsNodes().size == 1
        }
        chrome.key(KeyEvent.KEYCODE_BACK)
    }

    private fun kept() {
        ready()
        assertEquals("the exact current words remain", words, text())
        assertEquals("one current Clear action", 1, ui.onAllNodes(clear).fetchSemanticsNodes().size)
        assertEquals("owner397 removed the extra Show all control", 0,
            ui.onAllNodes(hasContentDescription("Show all games")).fetchSemanticsNodes().size)
    }

    private fun tab(id: Int) = hasText(chrome.context.getString(id)) and
        SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)

    private fun identity(): Pair<Int, Int> {
        var value: Pair<Int, Int>? = null
        ui.activityRule.scenario.onActivity { value = System.identityHashCode(it) to it.taskId }
        return checkNotNull(value)
    }

    private fun visitAndReturn(id: Int, destination: SemanticsMatcher) {
        filtered()
        val before = identity()
        ui.onNode(tab(id)).performClick()
        chrome.await("the destination is positively shown and Library has left composition") {
            ui.onAllNodes(destination, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() &&
                ui.onAllNodes(field, useUnmergedTree = true).fetchSemanticsNodes().isEmpty()
        }
        ui.onNode(tab(R.string.library)).performClick()
        kept()
        assertEquals("the original activity and task return", before, identity())
        assertTrue("the returned activity is resumed", chrome.resumed())
    }

    @Test fun coldActivityStartsWithNoSavedWords() {
        ready()
        assertEquals("", text())
        assertEquals("no unnecessary Clear action on an empty field", 0,
            ui.onAllNodes(clear).fetchSemanticsNodes().size)
    }

    @Test fun androidRecreationRetainsVisibleWordsAndClear() {
        filtered()
        ui.activityRule.scenario.recreate()
        kept()
    }

    @Test fun stoppedActivityResumesWithTheSameWords() {
        filtered()
        ui.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        ui.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        kept()
    }

    @Test fun settingsTabAndLibraryReturnRetainTheSameSession() {
        visitAndReturn(R.string.settings, hasText(chrome.context.getString(R.string.folders_tile)))
    }

    @Test fun manualTabAndLibraryReturnRetainTheSameSession() {
        visitAndReturn(R.string.manual,
            hasContentDescription(chrome.context.getString(R.string.manual_search_name)))
    }

    @Test fun currentClearAcceptsFocusedAndroidControllerActivationAndStaysCleared() {
        filtered()
        chrome.keyboardMode()
        ui.onNode(clear).performSemanticsAction(SemanticsActions.RequestFocus) { request ->
            assertTrue("Clear grants focus", request())
        }
        ui.waitForIdle()
        assertTrue("Clear owns the next controller activation",
            ui.onNode(clear).fetchSemanticsNode().config.getOrNull(SemanticsProperties.Focused) == true)
        chrome.key(KeyEvent.KEYCODE_DPAD_CENTER)
        chrome.await("controller activation clears the words") { text().isEmpty() }
        ui.activityRule.scenario.recreate()
        ready()
        assertEquals("cleared words cannot revive after recreation", "", text())
        assertEquals(0, ui.onAllNodes(clear).fetchSemanticsNodes().size)
    }
}
