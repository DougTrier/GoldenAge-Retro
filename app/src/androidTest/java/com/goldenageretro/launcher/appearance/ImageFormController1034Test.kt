/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import android.view.inputmethod.InputMethodManager
import android.view.KeyEvent
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.MainActivity
import com.goldenageretro.launcher.R
import com.goldenageretro.theme.ThemeResolver
import java.io.File
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Full Appearance form using D-pad activation and actual Android text key events, never semantic actions. */
@RunWith(AndroidJUnit4::class)
class ImageFormController1034Test {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val real get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val input = ImageFormInput1034(ui)
    private lateinit var scene: ImagePublicScene1030
    private lateinit var before: ByteArray

    @Before fun ownForm1034() {
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("image-form1034-mode"))
        check(real.getSystemService(InputMethodManager::class.java).enabledInputMethodList.isNotEmpty()) {
            "prerequisite: Image1034 an enabled keyboard is required"
        }
        ui.waitUntil(60_000) { ui.onAllNodesWithText(real.getString(R.string.library))
            .fetchSemanticsNodes().isNotEmpty() }
        scene = ImagePublicScene1030()
        Appearance.load(scene.context)
        assertTrue(Appearance.commit(scene.privateScene.look))
        before = File(scene.context.filesDir, "appearance.json").readBytes()
        val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
        ui.activityRule.scenario.onActivity { activity -> activity.setContent {
            CompositionLocalProvider(LocalContext provides scene.context,
                LocalActivity provides activity, LocalActivityResultRegistryOwner provides activity) {
                check(LocalActivity.current === activity)
                AppearancePage(theme)
            }
        } }
        window(R.string.look_title)
    }

    @After fun releaseForm1034() {
        try {
            input.keys.cancelHeld()
            ui.activityRule.scenario.onActivity { it.setContent {} }
            ui.waitForIdle()
            if (::scene.isInitialized) {
                ui.waitUntil(10_000) {
                    ImagePublicationLane1008.run(scene.journal) { ImageInspected1015 } == ImageInspected1015
                }
                if (::before.isInitialized) assertArrayEquals(before,
                    File(scene.context.filesDir, "appearance.json").readBytes())
                scene.release()
            }
        } finally { AppearancePictures.testRoot = null; Appearance.load(real) }
    }

    @Test fun controllerTraversesRealShareFormAndReopensOneConfirmedOriginal1034() {
        input.activate(hasText(real.getString(R.string.look872_dropdown, real.getString(R.string.theming1052_elements))))
        window(R.string.look872_cancel)
        input.keys.press(KeyEvent.KEYCODE_DPAD_UP)
        activate(R.string.look_share)
        window(R.string.look_title)
        input.type(real.getString(R.string.look_name_field), scene.token)
        input.type(real.getString(R.string.look_author), "Exporter1030")
        input.type(real.getString(R.string.look_credits), "Notes1030")
        window(R.string.look_title)
        chooseBackdrop()
        activate(R.string.image1014_export)
        window(R.string.image1014_back)
        input.ready(text(R.string.image1014_confirm))
        ui.waitUntil(10_000) { scene.staged(ImageMode1006.Original) }
        scene.capture(ImageMode1006.Original)
        activate(R.string.image1014_confirm)
        input.ready(text(R.string.image1014_saved))
        val record = scene.completed(ImageMode1006.Original)
        activate(R.string.image1014_back)
        window(R.string.look_title)
        activate(R.string.image1014_history)
        window(R.string.image1014_back)
        input.ready(text(R.string.image1015_completed_record))
        input.ready(text(R.string.image1015_historical_detail))
        assertTrue(input.nodes(text(R.string.image1014_saved)).isEmpty())
        assertEquals(record, scene.completed(ImageMode1006.Original))
        assertArrayEquals(before, File(scene.context.filesDir, "appearance.json").readBytes())
    }

    private fun chooseBackdrop() {
        activate(R.string.look955_whole)
        window(R.string.look872_cancel)
        activate(R.string.look955_none)
        input.activate(hasText(real.getString(R.string.look872_dropdown, real.getString(R.string.look955_categories))))
        window(R.string.look872_cancel)
        activate(R.string.look955_elements)
        window(R.string.look872_cancel)
        input.activate(hasText(real.getString(R.string.look955_checked,
            real.getString(R.string.look_scope_both), 0, 1)))
        input.reach(hasText(real.getString(R.string.look872_dropdown, real.getString(R.string.look955_elements))))
        input.keys.press(KeyEvent.KEYCODE_DPAD_RIGHT)
        footerFocused()
        input.reach(text(R.string.look955_all))
        input.keys.press(KeyEvent.KEYCODE_DPAD_DOWN)
        footerFocused()
        activate(R.string.look955_done)
        window(R.string.look_title)
    }

    private fun text(id: Int) = hasText(real.getString(id))
    private fun footerFocused() = assertTrue("Image1034 expected pinned footer focus: " + input.focusSummary(),
        listOf(R.string.look955_all, R.string.look955_none, R.string.look872_cancel, R.string.look955_done)
            .any { input.hasFocus(text(it)) })
    private fun activate(id: Int) = input.activate(text(id))
    private fun window(id: Int) { input.anchor = text(id); input.ready(text(id)) }
}
