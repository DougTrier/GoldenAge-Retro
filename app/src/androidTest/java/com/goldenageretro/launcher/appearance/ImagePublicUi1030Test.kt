/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import android.graphics.BitmapFactory
import androidx.activity.compose.setContent
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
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

/** Actual Appearance Share selection, explicit confirmation, independently verified Downloads and reopen. */
@RunWith(AndroidJUnit4::class)
class ImagePublicUi1030Test {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val real get() = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var scene: ImagePublicScene1030
    private lateinit var before: ByteArray
    private var dismissKeyboard: () -> Unit = {}

    @Before fun ownPublic1030() {
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("image-public1030-mode"))
        ui.waitUntil(60_000) { ui.onAllNodesWithText(real.getString(R.string.library))
            .fetchSemanticsNodes().isNotEmpty() }
        scene = ImagePublicScene1030()
        Appearance.load(scene.context)
        assertTrue(Appearance.commit(scene.privateScene.look))
        before = File(scene.context.filesDir, "appearance.json").readBytes()
    }

    @After fun releasePublic1030() {
        try {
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

    @Test fun originalConfirmationWritesExactPairAndReopensWithoutAnotherInsert1030() =
        publish(ImageMode1006.Original)

    @Test fun pngConfirmationWritesExactPairAndReopensWithoutAnotherInsert1030() =
        publish(ImageMode1006.PngCopy)

    private fun publish(mode: ImageMode1006) {
        mountShare()
        selectBackdrop()
        click(R.string.image1014_export)
        ready(R.string.image1014_original)
        if (mode == ImageMode1006.PngCopy) click(R.string.image1014_png)
        ui.waitUntil(10_000) { scene.staged(mode) }
        ready(R.string.image1014_confirm)
        val frozen = scene.capture(mode)
        if (mode == ImageMode1006.Original) assertArrayEquals(scene.privateScene.source, frozen.pixels)
        val bitmap = checkNotNull(BitmapFactory.decodeByteArray(frozen.pixels, 0, frozen.pixels.size))
        val original = checkNotNull(BitmapFactory.decodeByteArray(scene.privateScene.source,
            0, scene.privateScene.source.size))
        try {
            assertEquals(8, bitmap.width); assertEquals(4, bitmap.height)
            assertTrue(bitmap.sameAs(original))
        } finally { bitmap.recycle(); original.recycle() }
        pinned(R.string.image1014_confirm)
        ready(R.string.image1014_saved)
        val record = scene.completed(mode)
        pinned(R.string.image1014_back)
        click(R.string.image1014_history)
        ready(R.string.image1015_completed_record)
        ui.onNodeWithText(real.getString(R.string.image1015_historical_detail)).assertIsDisplayed()
        assertTrue(ui.onAllNodesWithText(real.getString(R.string.image1014_saved)).fetchSemanticsNodes().isEmpty())
        assertEquals(record, scene.completed(mode))
        assertArrayEquals(before, File(scene.context.filesDir, "appearance.json").readBytes())
    }

    private fun mountShare() {
        val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
        ui.activityRule.scenario.onActivity { activity -> activity.setContent {
            val focus = LocalFocusManager.current; val keyboard = LocalSoftwareKeyboardController.current
            SideEffect { dismissKeyboard = { focus.clearFocus(force = true); keyboard?.hide() } }
            CompositionLocalProvider(LocalContext provides scene.context,
                LocalActivityResultRegistryOwner provides activity) { AppearancePage(theme) }
        } }
        ui.onNodeWithText(real.getString(R.string.look872_dropdown, real.getString(R.string.theming1052_elements)))
            .performClick()
        click(R.string.look_share)
        val fields = ui.onAllNodes(hasSetTextAction())
        assertEquals(3, fields.fetchSemanticsNodes().size)
        fields[0].performTextReplacement(scene.token)
        fields[1].performTextReplacement("Exporter1030")
        fields[2].performTextReplacement("Notes1030")
        ui.runOnIdle { dismissKeyboard() }; ui.waitForIdle()
    }

    private fun selectBackdrop() {
        click(R.string.look955_whole); ready(R.string.look955_none); pinned(R.string.look955_none)
        ui.onNodeWithText(real.getString(R.string.look872_dropdown, real.getString(R.string.look955_categories)))
            .performClick()
        ready(R.string.look955_elements); pinned(R.string.look955_elements)
        ui.onNodeWithText(real.getString(R.string.look955_checked,
            real.getString(R.string.look_scope_both), 0, 1)).performScrollTo().performClick()
        pinned(R.string.look955_done)
        ui.waitUntil(5_000) { ui.onAllNodesWithText(real.getString(R.string.look955_choose))
            .fetchSemanticsNodes().isEmpty() }
    }

    private fun click(id: Int) = ui.onNodeWithText(real.getString(id))
        .performScrollTo().assertIsDisplayed().performClick()

    private fun pinned(id: Int) = ui.onNodeWithText(real.getString(id)).assertIsDisplayed().performClick()

    private fun ready(id: Int) {
        ui.waitUntil(60_000) {
            val node = ui.onAllNodesWithText(real.getString(id)).fetchSemanticsNodes().singleOrNull()
            val view = (node?.root as? ViewRootForTest)?.view
            view != null && ui.runOnIdle { view.isAttachedToWindow && view.hasWindowFocus() }
        }
    }
}
