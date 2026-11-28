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
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.MainActivity
import com.goldenageretro.launcher.R
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Real Main composition/context through typed private image review; never dispatches Confirm. */
@RunWith(AndroidJUnit4::class)
class ImageMainCancel1037Test {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val real get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val textKeys = ImageText1037 { input.currentRoot() }
    private val input: ImageFormInput1034 = ImageFormInput1034(ui, textKeys::send, activation = { println(it) })
    private lateinit var fixture: ImageMainFixture1037
    private val scene get() = fixture.scene

    @Before fun ownMain1037() {
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("image-main1037-mode"))
        check(real.getSystemService(InputMethodManager::class.java).enabledInputMethodList.isNotEmpty()) {
            "prerequisite: Image1037 an enabled keyboard is required"
        }
        ui.waitUntil(60_000) { ui.onAllNodesWithText(real.getString(R.string.library))
            .fetchSemanticsNodes().isNotEmpty() }
        ui.runOnIdle { fixture = ImageMainFixture1037() }
        input.anchor = text(R.string.library) and hasClickAction(); input.ready(input.anchor)
    }

    @After fun releaseMain1037() {
        try { textKeys.cancelHeld(); input.keys.cancelHeld() }
        finally {
            ui.activityRule.scenario.close()
            if (::fixture.isInitialized) {
                ui.waitUntil(10_000) { fixture.idle() }
                fixture.close()
            }
        }
    }

    @Test fun normalMainTypedOriginalReviewCancelPublishesNothing1037() {
        openShare()
        input.type(real.getString(R.string.look_name_field), scene.token)
        input.type(real.getString(R.string.look_author), "Exporter1030")
        input.type(real.getString(R.string.look_credits), "Notes1030")
        window(R.string.look_title)
        chooseBackdrop()
        activate(R.string.image1014_export)
        window(R.string.image1014_back)
        input.ready(text(R.string.image1014_confirm))
        ui.waitUntil(10_000) { scene.staged(ImageMode1006.Original) }
        val expected = scene.capture(ImageMode1006.Original)
        fixture.assertUnchanged()
        activate(R.string.image1014_back)
        input.anchor = dropdown(R.string.look_share); input.ready(input.anchor)
        input.ready(text(R.string.image1014_export))
        ui.waitUntil(10_000) { fixture.idle() }
        assertEquals(ImageJournalMissing1007, scene.journal.read())
        assertTrue(scene.store.absent(expected.image.name)); assertTrue(scene.store.absent(expected.credits.name))
        assertTrue(scene.store.operationUris(scene.token).isEmpty())
        fixture.assertUnchanged()
    }

    private fun openShare() {
        input.keys.press(KeyEvent.KEYCODE_BUTTON_START)
        window(R.string.quick_title)
        input.activate(text(R.string.settings) and hasClickAction())
        input.anchor = dropdown(R.string.settings882_library); input.ready(input.anchor)
        input.activate(input.anchor)
        window(R.string.look872_cancel)
        input.keys.press(KeyEvent.KEYCODE_DPAD_UP)
        activate(R.string.settings882_look)
        input.anchor = dropdown(R.string.settings882_look); input.ready(input.anchor)
        input.activate(text(R.string.look_title) and hasClickAction())
        input.anchor = dropdown(R.string.theming1052_elements); input.ready(input.anchor)
        activateImageSection1036(input)
        window(R.string.look872_cancel)
        input.keys.press(KeyEvent.KEYCODE_DPAD_UP)
        activate(R.string.look_share)
        input.anchor = dropdown(R.string.look_share); input.ready(input.anchor)
    }

    private fun chooseBackdrop() {
        activate(R.string.look955_whole)
        window(R.string.look872_cancel)
        activate(R.string.look955_none)
        input.activate(dropdown(R.string.look955_categories))
        window(R.string.look872_cancel)
        activate(R.string.look955_elements)
        window(R.string.look872_cancel)
        input.activate(hasText(real.getString(R.string.look955_checked,
            real.getString(R.string.look_scope_both), 0, 1)))
        input.reach(dropdown(R.string.look955_elements))
        input.keys.press(KeyEvent.KEYCODE_DPAD_RIGHT)
        footerFocused()
        input.reach(text(R.string.look955_all))
        input.keys.press(KeyEvent.KEYCODE_DPAD_DOWN)
        footerFocused()
        activate(R.string.look955_done)
        window(R.string.look_title)
    }

    private fun footerFocused() = assertTrue("Image1037 expected pinned footer focus: " + input.focusSummary(),
        listOf(R.string.look955_all, R.string.look955_none, R.string.look872_cancel, R.string.look955_done)
            .any { input.hasFocus(text(it)) })
    private fun text(id: Int) = hasText(real.getString(id))
    private fun dropdown(id: Int) = hasText(real.getString(R.string.look872_dropdown, real.getString(id)))
    private fun activate(id: Int) = input.activate(text(id))
    private fun window(id: Int) { input.anchor = text(id); input.ready(input.anchor) }
}
