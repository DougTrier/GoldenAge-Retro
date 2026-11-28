/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import android.view.KeyEvent
import android.view.inputmethod.InputMethodManager
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.MainActivity
import com.goldenageretro.launcher.R
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** A synthetic hidden witness cannot turn an active editor into its host; real Back must return all three hosts. */
@RunWith(AndroidJUnit4::class)
class ImageHostReturn1038Test {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val real get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val input = ImageFormInput1034(ui)

    @Before fun ownHost1038() {
        assertEquals("com.goldenageretro.launcher.proof", real.packageName)
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("image-host1038-mode"))
        check(real.getSystemService(InputMethodManager::class.java).enabledInputMethodList.isNotEmpty()) {
            "prerequisite: Image1038 an enabled keyboard is required"
        }
        ui.waitUntil(60_000) { ui.onAllNodesWithText(real.getString(R.string.library))
            .fetchSemanticsNodes().isNotEmpty() }
        absentAppearance()
        input.anchor = text(R.string.library) and hasClickAction(); input.ready(input.anchor)
    }

    @After fun releaseHost1038() {
        try { input.keys.cancelHeld() }
        finally { ui.activityRule.scenario.close(); absentAppearance() }
    }

    @Test fun focusedEditorCannotMasqueradeAsReturnedHostAndBackRestoresThreeFields1038() {
        openShare()
        for (label in listOf(R.string.look_name_field, R.string.look_author, R.string.look_credits)) {
            val field = hasContentDescription(real.getString(label))
            input.anchor = field; input.reach(field)
            assertFalse("Focus alone must not show IME", keyboard())
            assertTrue("A ready field must be its inactive editor's focused host",
                imageHostReturned1038(input, field, hidden = true))
            input.keys.press(KeyEvent.KEYCODE_BUTTON_A)
            waitFor(field, "activate") { editorFocused(field) && keyboard() }
            assertFalse(imageHostReturned1038(input, field, hidden = false))
            assertFalse("Focused editor must not pass a synthetic hidden-keyboard witness",
                imageHostReturned1038(input, field, hidden = true))
            input.keys.press(KeyEvent.KEYCODE_BACK)
            waitFor(field, "Back") { imageHostReturned1038(input, field, hidden = !keyboard()) }
            assertFalse(editorFocused(field))
            assertTrue(input.hasFocus(field))
        }
    }

    private fun waitFor(field: SemanticsMatcher, phase: String, condition: () -> Boolean) {
        try { ui.waitUntil(15_000) { condition() } }
        catch (failure: ComposeTimeoutException) {
            val report = "phase=" + phase + "; editor=" + editorFocused(field) + "; ime=" + keyboard() +
                "; focus=" + input.focusSummary()
            try { imageFormDiagnostic1034(ui.activity, report) }
            catch (capture: Exception) { failure.addSuppressed(capture) }
            throw AssertionError("Image1038 readiness timeout: " + report, failure)
        }
    }

    private fun openShare() {
        input.keys.press(KeyEvent.KEYCODE_BUTTON_START)
        window(R.string.quick_title)
        input.activate(text(R.string.settings) and hasClickAction())
        input.anchor = dropdown(R.string.settings882_library); input.ready(input.anchor)
        input.activate(input.anchor)
        window(R.string.look872_cancel); input.keys.press(KeyEvent.KEYCODE_DPAD_UP)
        input.activate(text(R.string.settings882_look))
        input.anchor = dropdown(R.string.settings882_look); input.ready(input.anchor)
        input.activate(text(R.string.look_title) and hasClickAction())
        input.anchor = dropdown(R.string.theming1052_elements); input.ready(input.anchor)
        activateImageSection1036(input)
        window(R.string.look872_cancel); input.keys.press(KeyEvent.KEYCODE_DPAD_UP)
        input.activate(text(R.string.look_share))
        input.anchor = dropdown(R.string.look_share); input.ready(input.anchor)
    }

    private fun absentAppearance() {
        for (name in listOf("appearance.json", "appearance.json.bak", "appearance.json.new")) {
            assertFalse("prerequisite: proof appearance remains absent", File(real.filesDir, name).exists())
        }
    }
    private fun editorFocused(field: SemanticsMatcher) =
        input.target(field).config.getOrNull(SemanticsProperties.Focused) == true
    private fun keyboard() = ui.runOnIdle {
        ViewCompat.getRootWindowInsets(ui.activity.window.decorView)?.isVisible(WindowInsetsCompat.Type.ime()) == true
    }
    private fun text(id: Int) = hasText(real.getString(id))
    private fun dropdown(id: Int) = hasText(real.getString(R.string.look872_dropdown, real.getString(id)))
    private fun window(id: Int) { input.anchor = text(id); input.ready(input.anchor) }
}
