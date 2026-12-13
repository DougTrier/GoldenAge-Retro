/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.content.res.Configuration
import android.graphics.Rect
import android.view.KeyEvent
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/** Opt in with -e imeProfile P360 on a portrait touch phone. No test scrolling or focus requests. */
@RunWith(AndroidJUnit4::class)
class ManualWorkspaceImeTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val manual = ManualSearchHarness(ui)
    private val input = RealInput(ui, ImeTimeline())
    private val ime = ImeLifecycle(ManualImeSurface(manual), input)

    @After fun dispose() {
        input.retire()
        manual.dispose()
    }

    private fun navigation(visible: Boolean) {
        for (id in listOf(R.string.workspace_switch_pane, R.string.manual_chapters_button, R.string.settings_pane,
            R.string.help_instructions, R.string.help_resources)) {
            val item = ui.onNodeWithText(manual.context.getString(id), useUnmergedTree = true)
            if (visible) item.assertIsDisplayed() else item.assertDoesNotExist()
        }
    }

    private fun assertTyping(fieldId: Int) {
        assertTrue("keyboard still visible", input.keyboardUp())
        assertEquals("one continuous field", fieldId, manual.field().id)
        assertTrue("the editing field holds focus", input.focused(manual.field()))
        manual.assertInView(manual.field(), "search field")
        navigation(visible = false)
    }

    private fun assertFirstResultVisible() {
        val count = ManualSearchHarness.found(ManualSearchHarness.SCREEN.size)
        val title = manual.context.getString(R.string.manual_unavailable_title)
        manual.assertInView(manual.label(count), "match count")
        manual.assertInView(manual.label(title), "first title")
        val row = manual.row(title)
        manual.assertInView(row, "first result")
        val visible = Rect()
        ui.runOnUiThread { ui.activity.window.decorView.getWindowVisibleDisplayFrame(visible) }
        assertTrue("whole result above the keyboard, row=${row.positionOnScreen}/${row.size} window=$visible",
            row.positionOnScreen.y + row.size.height <= visible.bottom)
    }

    @Test fun phoneSearchKeepsResultsVisibleThroughClearAndRestoresNavigationOnBack() {
        assumeTrue("requires -e imeProfile P360",
            InstrumentationRegistry.getArguments().getString("imeProfile") == "P360")
        val config = ui.activity.resources.configuration
        assumeTrue("requires portrait touch input", config.orientation == Configuration.ORIENTATION_PORTRAIT &&
            config.touchscreen == Configuration.TOUCHSCREEN_FINGER && config.keyboard == Configuration.KEYBOARD_NOKEYS)
        assumeTrue("ordinary text on the phone profile", config.fontScale < 1.5f)
        input.attach()
        val slot = UUID.randomUUID()
        manual.show(keeper = manual.keeper(slot), workspace = slot)
        val root = ui.onMainRoot().fetchSemanticsNode().size
        assertTrue("requires portrait phone", root.height > root.width && root.width / ui.density.density < 600f)
        assertFalse("passive arrival", input.keyboardUp())
        navigation(visible = true)
        val fieldId = manual.field().id
        manual.assertInView(manual.fieldBox(), "field before touch")
        val start = input.touch(manual.fieldBox(), "Manual search")
        input.assertOpensOnce("touch on the search field", start)
        ime.typeRaw("screen")
        input.assertWithin("the expected result count is shown", 10_000) {
            manual.drawn(ManualSearchHarness.found(ManualSearchHarness.SCREEN.size))
        }
        assertTyping(fieldId)
        assertFirstResultVisible()

        val clear = manual.label(manual.context.getString(R.string.browser_clear))
        manual.assertInView(clear, "Clear")
        input.touch(clear, "Clear")
        input.assertWithin("Clear emptied the field", 5_000) { manual.query().isEmpty() }
        assertTyping(fieldId)
        ime.typeRaw("screen")
        assertTyping(fieldId)
        val back = input.press(KeyEvent.KEYCODE_BACK, "end typing")
        input.assertCloses("Back")
        ime.assertClosedKeepingWords("Back", "screen", 1, back)
        assertEquals("field survives restoration", fieldId, manual.field().id)
        navigation(visible = true)
        manual.assertInView(manual.fieldBox(), "restored controller target")
    }
}
