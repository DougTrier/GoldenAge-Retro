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
import androidx.activity.compose.setContent
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.MainActivity
import com.goldenageretro.launcher.R
import com.goldenageretro.theme.ThemeResolver
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Real scope dialog only: no publisher or shared file writes, no outer-form qualification. */
@RunWith(AndroidJUnit4::class)
class ImageScopeFooter1034Test {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val real get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val input = ImageFormInput1034(ui)
    private val selected = LookScope955(setOf("backdrop.BOTH"))
    private var picked: Set<String>? = null
    private var calls = 0
    private val footer = listOf(R.string.look955_all, R.string.look955_none,
        R.string.look872_cancel, R.string.look955_done)

    @Before fun ownFooter1034() {
        assertEquals("com.goldenageretro.launcher.proof", real.packageName)
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("image-form1034-mode"))
        ui.waitUntil(60_000) { ui.onAllNodesWithText(real.getString(R.string.library))
            .fetchSemanticsNodes().isNotEmpty() }
        val selection = mutableStateOf<LookScope955?>(selected)
        val owner = Look(emptyMap(), emptyMap())
        val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
        ui.activityRule.scenario.onActivity { it.setContent {
            LookScopePicker955(theme, owner, LookParts955.supported, selection.value) {
                selection.value = it; picked = it?.ids; calls++
            }
        } }
        input.anchor = hasText(real.resources.getQuantityString(R.plurals.look955_selected_count, 1, 1))
        input.ready(input.anchor)
    }

    @After fun releaseFooter1034() {
        input.keys.cancelHeld()
        ui.activityRule.scenario.onActivity { it.setContent {} }
        ui.waitForIdle()
    }

    @Test fun downInsidePinnedFooterDoesNotEnterTheOffscreenElementList1034() {
        input.activate(input.anchor)
        window()
        input.activate(hasText(real.getString(R.string.look872_dropdown, real.getString(R.string.look955_categories))))
        window()
        input.activate(text(R.string.look955_elements))
        window()
        input.reach(hasText(real.getString(R.string.look872_dropdown, real.getString(R.string.look955_elements))))
        input.keys.press(KeyEvent.KEYCODE_DPAD_RIGHT)
        requireFooter("Right from header")
        input.reach(text(R.string.look955_all))
        input.keys.press(KeyEvent.KEYCODE_DPAD_DOWN)
        requireFooter("Down from pinned footer")
        input.activate(text(R.string.look955_done))
        input.anchor = hasText(real.resources.getQuantityString(R.plurals.look955_selected_count, 1, 1))
        input.ready(input.anchor)
        ui.runOnIdle { assertEquals(selected.ids, picked); assertEquals(1, calls) }
    }

    private fun requireFooter(step: String) {
        val report = step + "; footer=" + footer.joinToString { input.describe(text(it)) } +
            "; current=" + input.focusSummary()
        val valid = footer.any { input.hasFocus(text(it)) }
        if (!valid) imageFormDiagnostic1034(ui.activity, report, input.currentRoot())
        assertTrue("Image1034 footer direction: " + report, valid)
    }

    private fun text(id: Int) = hasText(real.getString(id))
    private fun window() { input.anchor = text(R.string.look872_cancel); input.ready(input.anchor) }
}
