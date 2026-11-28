/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.goldenageretro.launcher

import android.content.Intent
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import androidx.activity.compose.setContent
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.assertIsFocused
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.persistence.StorageBrowserFolder
import com.goldenageretro.persistence.StorageBrowserPage
import com.goldenageretro.persistence.StorageFolderBrowser
import com.goldenageretro.theme.ThemeResolver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** Remote keys, never touch clicks. Fake storage keeps device games/settings untouched. */
class StorageFolderSheetTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
    private val root = StorageBrowserFolder("fixture", "games", "Controller fixture", true)
    private var chosen = 0
    private var cancelled = 0
    private val browser = object : StorageFolderBrowser {
        override suspend fun locations() = listOf(root)
        override suspend fun children(folder: StorageBrowserFolder, offset: Int) = StorageBrowserPage(emptyList(), null)
        override suspend fun selection(folder: StorageBrowserFolder): Intent? = null
    }
    private fun show() {
        ui.activityRule.scenario.onActivity { it.setContent {
            StorageFolderSheet(theme, browser, FolderPickerRoute.Unavailable, choose = { chosen++; true }, cancel = { cancelled++ })
        } }
        ui.waitUntil(10_000) { ui.onAllNodesWithText(root.name).fetchSemanticsNodes().isNotEmpty() }
        ui.waitForIdle()
        ui.onNodeWithText("Cancel").assertIsFocused()
    }
    private fun key(code: Int) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val time = SystemClock.uptimeMillis()
        for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
            val event = KeyEvent(time, time, action, code, 0, 0, -1, 0, 0, InputDevice.SOURCE_DPAD)
            assertTrue(instrumentation.uiAutomation.injectInputEvent(event, true))
        }
        ui.waitForIdle()
    }
    @Test fun dpadOpensAndConfirmsAnExactFolderWithoutTouch() {
        show()
        key(KeyEvent.KEYCODE_DPAD_DOWN); key(KeyEvent.KEYCODE_DPAD_CENTER)
        ui.waitUntil(10_000) { ui.onAllNodesWithText("Use this folder").fetchSemanticsNodes().isNotEmpty() }
        ui.waitForIdle()
        key(KeyEvent.KEYCODE_DPAD_RIGHT); key(KeyEvent.KEYCODE_DPAD_RIGHT); key(KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals(1, chosen); assertEquals(0, cancelled)
    }
    @Test fun cancelDoesNotAdmitAFolder() {
        show(); key(KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals(0, chosen); assertEquals(1, cancelled)
    }
    @Test fun backDoesNotAdmitAFolder() {
        show(); key(KeyEvent.KEYCODE_BACK)
        assertEquals(0, chosen); assertEquals(1, cancelled)
    }
}
